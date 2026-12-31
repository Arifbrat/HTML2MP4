package com.nova.html2mp4

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.os.StatFs
import android.util.Log
import android.provider.MediaStore
import android.view.Surface
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val AUDIO_DURATION_PROBE_TIMEOUT_MS = 180_000L
private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040
private const val EGL_RECORDABLE_ANDROID = 0x3142
internal const val MAX_MUX_SAMPLE_BYTES = 64L * 1024L * 1024L

internal fun rebaseMuxVideoPtsToOrigin(ptsUs: Long, firstVideoPtsUs: Long): Long =
    (ptsUs - firstVideoPtsUs).coerceAtLeast(0L)

internal fun isMuxSampleSizeSafe(sampleSize: Long): Boolean =
    sampleSize in 0L..MAX_MUX_SAMPLE_BYTES

internal fun audioDurationToleranceSec(durationSec: Double): Double {
    val relativeTolerance = durationSec.takeIf { it.isFinite() }
        ?.coerceAtLeast(0.0)?.times(0.001) ?: 0.0
    return max(0.12, min(0.5, relativeTolerance))
}

internal fun shouldReconcileDecodedAudioDuration(
    explicitClipDurationSec: Double,
    timelineTrackDurationSec: Double,
    decodedTrackDurationSec: Double
): Boolean {
    if (explicitClipDurationSec.isFinite() && explicitClipDurationSec > 0.0) return false
    if (!timelineTrackDurationSec.isFinite() || timelineTrackDurationSec <= 0.0) return false
    if (!decodedTrackDurationSec.isFinite() || decodedTrackDurationSec <= 0.0) return false
    return abs(decodedTrackDurationSec - timelineTrackDurationSec) >
        audioDurationToleranceSec(max(timelineTrackDurationSec, decodedTrackDurationSec))
}

internal fun validateCfrFrameTimestampSteps(
    pts: LongArray,
    expectedFrames: Int,
    fps: Int = ExactTimeline.FPS,
    toleranceUs: Long = 1_500L
): Boolean {
    if (pts.size != expectedFrames || pts.isEmpty() || fps <= 0 || toleranceUs < 0L) return false
    val targetStepUs = 1_000_000.0 / fps
    for (index in 1 until pts.size) {
        val step = pts[index] - pts[index - 1]
        if (step <= 0L || kotlin.math.abs(step.toDouble() - targetStepUs) > toleranceUs) return false
    }
    return true
}

data class ExportReport(
    val uri: Uri,
    val frames: Int,
    val targetFrames: Int,
    val measuredFps: Double,
    val width: Int,
    val height: Int,
    val durationSec: Double,
    val encoderName: String,
    val encoderProfile: String,
    val bitrate: Int,
    val fileSizeBytes: Long,
    val elapsedMs: Long,
    ) {
    fun toDisplayText(): String {
        return buildString {
            append(width).append("×").append(height).append(" · ")
            append(String.format(Locale.US, "%.2f FPS", measuredFps))
            append("\nKadr: ").append(frames).append(" / ").append(targetFrames)
            append("\nMüddət: ").append(String.format(Locale.US, "%.2f", durationSec)).append(" s")
            append("\nEncoder: ").append(encoderName)
            append("\nProfil: ").append(encoderProfile).append(" · ")
            append(String.format(Locale.US, "%.1f", bitrate / 1_000_000.0)).append(" Mbps")
            append("\nFayl: ").append(fileSizeBytes / 1024).append(" KB")
            append("\nİxrac: ").append(String.format(Locale.US, "%.1f", elapsedMs / 1000.0)).append(" san")
        }
    }
}

class OfflineExportEngine(
    private val context: Context,
    private val cancelled: () -> Boolean,
    private val onProgress: (Int, Int, String) -> Unit
) {
    private data class EncoderChoice(val codec: MediaCodec, val inputSurface: Surface, val profile: String, val bitrate: Int)
    private data class VideoStats(
        val codecName: String,
        val profile: String,
        val bitrate: Int,
        val encodedFrames: Int,
        val ptsUs: LongArray
    )

    private class EglOutput(inputSurface: Surface) : AutoCloseable {
        private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var closed = false

        init {
            check(display != EGL14.EGL_NO_DISPLAY) { "EGL display əldə edilmədi." }
            var initialized = false
            try {
                val versions = IntArray(2)
                check(EGL14.eglInitialize(display, versions, 0, versions, 1)) { "EGL initialize alınmadı." }
                initialized = true
                val attrs = intArrayOf(
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
                    EGL_RECORDABLE_ANDROID, 1,
                    EGL14.EGL_NONE
                )
                val configs = arrayOfNulls<EGLConfig>(1)
                val count = IntArray(1)
                check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                    "EGL_RECORDABLE ES3 konfiqurasiyası tapılmadı."
                }
                val contextAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
                eglContext = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, contextAttrs, 0)
                check(eglContext != EGL14.EGL_NO_CONTEXT) { "OpenGL ES 3.0 context yaradıla bilmədi." }
                eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], inputSurface, intArrayOf(EGL14.EGL_NONE), 0)
                check(eglSurface != EGL14.EGL_NO_SURFACE) { "Encoder EGL surface yaradıla bilmədi." }
                check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)) {
                    "EGL context aktivləşdirilmədi."
                }
            } catch (error: Throwable) {
                if (eglSurface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(display, eglSurface) }
                if (eglContext != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(display, eglContext) }
                if (initialized) {
                    runCatching { EGL14.eglReleaseThread() }
                    runCatching { EGL14.eglTerminate(display) }
                }
                throw error
            }
        }

        fun present(ns: Long) {
            check(!closed) { "EGL output artıq bağlanıb." }
            check(EGLExt.eglPresentationTimeANDROID(display, eglSurface, ns)) {
                "EGL presentation timestamp alınmadı."
            }
            check(EGL14.eglSwapBuffers(display, eglSurface)) { "EGL swap alınmadı." }
        }

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            runCatching {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            if (eglSurface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(display, eglSurface) }
            if (eglContext != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(display, eglContext) }
            runCatching { EGL14.eglReleaseThread() }
            runCatching { EGL14.eglTerminate(display) }
            eglSurface = EGL14.EGL_NO_SURFACE
            eglContext = EGL14.EGL_NO_CONTEXT
        }
    }

    fun export(input: ExportConfig): ExportReport {
        val startMs = SystemClock.elapsedRealtime()
        val config = input.validated(context.filesDir)
        cleanupStalePending()
        val trackDuration = config.audioUri?.let { durationOf(it, config.clipDurationSec <= 0.0) } ?: 0.0
        var timeline = ExactTimeline(config, trackDuration)
        require(timeline.sequenceDurationSec > 0.0) {
            "Musiqi müddəti müəyyən edilmədi. Video müddətini saniyə ilə daxil edin."
        }

        val expectedVideoBitrate = if (config.outputWidth >= 1080) 16_000_000.0 else 8_000_000.0
        val expectedAudioBitrate = 192_000.0
        val estimatedTempBytes = (
            timeline.sequenceDurationSec * (expectedVideoBitrate * 2.0 + expectedAudioBitrate * 2.0) / 8.0 * 1.15
        ).toLong().coerceAtLeast(0L)
        val reserveBytes = 64L * 1024L * 1024L
        val mediaStoreRequiredSpace = estimatedTempBytes + reserveBytes
        val cacheRequiredSpace = estimatedTempBytes + reserveBytes
        val availableSpace = context.cacheDir.usableSpace
        val mediaStoreAvailableSpace = runCatching {
            StatFs(Environment.getExternalStorageDirectory().path).availableBytes
        }.onFailure {
            Log.w("HTML2MP4", "MediaStore free-space probe failed; continuing without its advisory check.", it)
        }.getOrDefault(0L)
        if (mediaStoreAvailableSpace > 0L && mediaStoreAvailableSpace < mediaStoreRequiredSpace) {
            val needMb = mediaStoreRequiredSpace / (1024L * 1024L)
            val freeMb = mediaStoreAvailableSpace / (1024L * 1024L)
            throw IOException(
                "MediaStore hədəf yaddaşında ixrac üçün kifayət qədər boş yer yoxdur. " +
                    "Təxminən $needMb MB tələb olunur, $freeMb MB boşdur."
            )
        }
        if (availableSpace > 0L && availableSpace < cacheRequiredSpace) {
            val needMb = cacheRequiredSpace / (1024L * 1024L)
            val freeMb = availableSpace / (1024L * 1024L)
            throw IOException(
                "İxrac üçün keş yaddaşında kifayət qədər boş yer yoxdur. " +
                    "Təxminən $needMb MB tələb olunur, $freeMb MB boşdur."
            )
        }

        var cover: Bitmap? = null
        var background: Bitmap? = null
        var videoFile: File? = null
        var audioFile: File? = null
        var joinedFile: File? = null
        var bgReader: BgVideoFrameReader? = null
        var published: Uri? = null
        try {
            val exportCover = loadCover(config).also { cover = it }
            val exportBackground = if (!config.bgIsVideo && config.bgUri != null) {
                decodeImage(config.bgUri, 768).also { background = it }
            } else {
                exportCover
            }
            val lyrics = config.lrcUri?.let {
                MediaParsers.readLrc(context.contentResolver, it, File(context.filesDir, "selected-media"))
            } ?: emptyList()
            cleanupStaleTemporaryFiles()
            val videoOutput = File.createTempFile("offline-video-", ".mp4", context.cacheDir)
                .also { videoFile = it }
            val audioOutput = File.createTempFile("offline-audio-", ".m4a", context.cacheDir)
                .also { audioFile = it }
            val joinedOutput = File.createTempFile("offline-joined-", ".mp4", context.cacheDir)
                .also { joinedFile = it }
            if (config.bgIsVideo && config.bgUri != null) {
                bgReader = BgVideoFrameReader(context, config.bgUri, 768, isOfflineExport = true)
            }

            val audioUri = config.audioUri ?: throw IllegalArgumentException("Musiqi faylı seçilməyib.")
            fun encodeAudioPass(): AudioEncodeResult {
                var lastAudioProgressAt = 0L
                var lastAudioProgressPercent = -1
                return AudioTrackProcessor(context, timeline, cancelled) { done, total ->
                    val stageProgress = if (total > 0L) {
                        (done * 15L / total).toInt().coerceIn(0, 15)
                    } else 0
                    val percent = if (total > 0L) (done * 100L / total).toInt() else 0
                    val now = SystemClock.elapsedRealtime()
                    if (percent != lastAudioProgressPercent || now - lastAudioProgressAt >= 200L || done >= total) {
                        onProgress(stageProgress, 100, "Audio emalı: ${if (total > 0L) "$percent%" else "hazırlanır"}")
                        lastAudioProgressAt = now
                        lastAudioProgressPercent = percent
                    }
                }.encodeToAac(audioUri, audioOutput)
            }

            onProgress(0, 100, "Audio 48 kHz PCM və AAC-LC hazırlanır")
            var audioResult = encodeAudioPass()
            var durationCorrectionPass = 0
            while (
                shouldReconcileDecodedAudioDuration(
                    config.clipDurationSec,
                    timeline.trackDurationSec,
                    audioResult.sourceDecodedDurationSec
                ) && durationCorrectionPass < 2
            ) {
                checkNotCancelled()
                val previousDuration = timeline.trackDurationSec
                val decodedDuration = audioResult.sourceDecodedDurationSec
                Log.w(
                    "HTML2MP4",
                    "Audio decoder duration differs from preflight: timeline=" +
                        previousDuration + "s, encoder decode=" + decodedDuration +
                        "s. Rebuilding timeline/fade and re-encoding AAC."
                )
                timeline = ExactTimeline(config, decodedDuration)
                require(timeline.sequenceDurationSec > 0.0) {
                    "Decoded audio müddəti sıfırdır; ixrac təhlükəsiz davam etdirilə bilməz."
                }
                if (!audioOutput.delete()) {
                    throw IOException("VBR duration correction üçün əvvəlki AAC müvəqqəti faylı silinə bilmədi.")
                }
                audioResult = encodeAudioPass()
                durationCorrectionPass++
            }
            if (shouldReconcileDecodedAudioDuration(
                    config.clipDurationSec,
                    timeline.trackDurationSec,
                    audioResult.sourceDecodedDurationSec
                )
            ) {
                throw IOException(
                    "Audio decoder müddəti təkrar ölçmədən sonra da sabitləşmədi; VBR audio kəsilməsinin qarşısını almaq üçün ixrac dayandırıldı."
                )
            }
            val correctedEstimatedTempBytes = (
                timeline.sequenceDurationSec *
                    (expectedVideoBitrate * 2.0 + expectedAudioBitrate) / 8.0 * 1.15
            ).toLong().coerceAtLeast(0L)
            val correctedMediaStoreRequired = correctedEstimatedTempBytes + reserveBytes
            val correctedCacheRequired = correctedEstimatedTempBytes * 2L + reserveBytes
            if (mediaStoreAvailableSpace > 0L &&
                mediaStoreAvailableSpace < correctedMediaStoreRequired
            ) {
                throw IOException(
                    "VBR müddət düzəlişindən sonra MediaStore üçün boş yer kifayət etmir."
                )
            }
            if (availableSpace > 0L && availableSpace < correctedCacheRequired) {
                throw IOException(
                    "VBR müddət düzəlişindən sonra ixrac keşi üçün boş yer kifayət etmir."
                )
            }
            checkNotCancelled()
            val eq = audioResult.frameFeatures
            onProgress(15, 100, "H.264 encoder və OpenGL hazırlanır")
            val stats = encodeVideo(
                videoOutput, config, timeline, exportCover, exportBackground, bgReader, lyrics, eq
            )
            check(stats.encodedFrames == timeline.totalFrames && stats.ptsUs.size == timeline.totalFrames) {
                "Encoder " + stats.encodedFrames + " kadr yazdı, gözlənilən " + timeline.totalFrames + "."
            }
            check(validateFrameTimestamps(stats.ptsUs, timeline)) {
                "Encoder-in MP4 PTS aralığı 60 FPS deyil; natamam fayl saxlanmadı."
            }
            onProgress(98, 100, "Audio və video MP4-də birləşdirilir")
            muxStreams(videoOutput, audioOutput, joinedOutput)
            checkNotCancelled()
            val publishedUri = publish(joinedOutput)
            published = publishedUri
            onProgress(100, 100, "MP4 faylı yayımlandı")
            val elapsed = SystemClock.elapsedRealtime() - startMs
            val fps = if (stats.ptsUs.size > 1) {
                (stats.ptsUs.size - 1) * 1_000_000.0 /
                    (stats.ptsUs.last() - stats.ptsUs.first()).coerceAtLeast(1L)
            } else 60.0
            return ExportReport(
                publishedUri, stats.encodedFrames, timeline.totalFrames, fps,
                config.outputWidth, config.outputHeight, timeline.sequenceDurationSec,
                stats.codecName, stats.profile, stats.bitrate, joinedOutput.length(),
                elapsed
            )
        } catch (t: Throwable) {
            published?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            throw t
        } finally {
            runCatching { bgReader?.close() }
            background?.takeIf { it !== cover }?.let { runCatching { if (!it.isRecycled) it.recycle() } }
            cover?.let { runCatching { if (!it.isRecycled) it.recycle() } }
            videoFile?.let { runCatching { it.delete() } }
            audioFile?.let { runCatching { it.delete() } }
            joinedFile?.let { runCatching { it.delete() } }
        }
    }

    private fun cleanupStaleTemporaryFiles() {
        val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        context.cacheDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("offline-") && file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    private fun checkNotCancelled() {
        if (cancelled()) throw CancellationException("İxrac ləğv edildi.")
    }

    private fun durationOf(uri: Uri, decodeToEndForVbr: Boolean): Double {
        require(isAllowedMediaUriScheme(uri.scheme)) {
            "Dəstəklənməyən media URI sxemi: ${uri.scheme}"
        }
        val retriever = MediaMetadataRetriever()
        val metadataDuration = try {
            if (uri.scheme == "file") {
                val selectedRoot = File(context.filesDir, "selected-media")
                val selectedFile = File(uri.path ?: throw IOException("Media faylının yolu tapılmadı."))
                require(isCanonicalFileWithinRoot(selectedFile, selectedRoot)) {
                    "file:// media URI-si yalnız tətbiqin selected-media qovluğundakı mövcud fayla aid ola bilər."
                }
                retriever.setDataSource(selectedFile.absolutePath)
            } else {
                retriever.setDataSource(context, uri)
            }
            (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L) / 1000.0
        } finally {
            runCatching { retriever.release() }
        }

        val decodedDuration = try {
            if (decodeToEndForVbr) decodedAudioDurationOf(uri) else 0.0
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Log.w(
                "HTML2MP4",
                "Decoded audio duration probe failed; MediaMetadataRetriever duration will be used.",
                error
            )
            0.0
        }
        if (decodedDuration > 0.0) {
            if (metadataDuration > 0.0 &&
                abs(decodedDuration - metadataDuration) >
                audioDurationToleranceSec(max(decodedDuration, metadataDuration))
            ) {
                Log.w(
                    "HTML2MP4",
                    "Audio duration mismatch: metadata=" + metadataDuration +
                        "s, decoded=" + decodedDuration +
                        "s; using decoded duration to preserve VBR tail and fade timing."
                )
            }
            return decodedDuration
        }
        return metadataDuration
    }

    /**
     * Decode the selected audio track through EOS and count actual output PCM frames.
     * This is intentionally independent of container duration metadata, which can be
     * inaccurate for VBR MP3 and can otherwise move the final fade too early.
     */
    private fun decodedAudioDurationOf(uri: Uri): Double {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            if (uri.scheme == "file") {
                val selectedRoot = File(context.filesDir, "selected-media")
                val selectedFile = File(uri.path ?: throw IOException("Media faylının yolu tapılmadı."))
                require(isCanonicalFileWithinRoot(selectedFile, selectedRoot)) {
                    "file:// audio URI-si yalnız tətbiqin selected-media qovluğundakı mövcud fayla aid ola bilər."
                }
                extractor.setDataSource(selectedFile.absolutePath)
            } else {
                extractor.setDataSource(context, uri, null)
            }

            var selectedTrack = -1
            var sampleRate = ExactTimeline.AUDIO_SAMPLE_RATE
            var channelCount = ExactTimeline.AUDIO_CHANNELS
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    selectedTrack = index
                    sampleRate = format.intOr(MediaFormat.KEY_SAMPLE_RATE, sampleRate).coerceAtLeast(1)
                    channelCount = format.intOr(MediaFormat.KEY_CHANNEL_COUNT, channelCount).coerceIn(1, 8)
                    break
                }
            }
            require(selectedTrack >= 0) { "Seçilən faylda audio axını tapılmadı." }
            extractor.selectTrack(selectedTrack)
            val sourceFormat = extractor.getTrackFormat(selectedTrack)
            val mime = sourceFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("Audio MIME tipi müəyyən edilmədi.")
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(sourceFormat, null, null, 0)
            decoder.start()

            val info = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            var decodedDurationSec = 0.0
            val deadline = SystemClock.elapsedRealtime() + AUDIO_DURATION_PROBE_TIMEOUT_MS
            while (!outputEos) {
                checkNotCancelled()
                if (SystemClock.elapsedRealtime() >= deadline) {
                    throw IOException("Audio decoded-duration probe vaxt limitini keçdi.")
                }
                var didWork = false
                if (!inputEos) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        val input = decoder.getInputBuffer(inputIndex)
                            ?: throw IOException("Audio duration probe input buffer əlçatan deyil.")
                        input.clear()
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            inputEos = true
                            decoder.queueInputBuffer(
                                inputIndex, 0, 0, 0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                        } else {
                            decoder.queueInputBuffer(
                                inputIndex, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0
                            )
                            extractor.advance()
                        }
                        didWork = true
                    }
                }

                while (true) {
                    val outputIndex = decoder.dequeueOutputBuffer(info, 0L)
                    when {
                        outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outputFormat = decoder.outputFormat
                            sampleRate = outputFormat.intOr(MediaFormat.KEY_SAMPLE_RATE, sampleRate).coerceAtLeast(1)
                            channelCount = outputFormat.intOr(MediaFormat.KEY_CHANNEL_COUNT, channelCount).coerceIn(1, 8)
                            didWork = true
                        }
                        outputIndex >= 0 -> {
                            val outputFormat = decoder.outputFormat
                            sampleRate = outputFormat.intOr(MediaFormat.KEY_SAMPLE_RATE, sampleRate).coerceAtLeast(1)
                            channelCount = outputFormat.intOr(MediaFormat.KEY_CHANNEL_COUNT, channelCount).coerceIn(1, 8)
                            val encoding = outputFormat.intOr(
                                MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT
                            )
                            require(
                                encoding == AudioFormat.ENCODING_PCM_16BIT ||
                                    encoding == AudioFormat.ENCODING_PCM_FLOAT
                            ) { "Audio decoder dəstəklənməyən PCM formatı qaytardı: $encoding" }
                            val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                            if (info.size > 0) {
                                val decodedFrames = info.size / (channelCount * bytesPerSample)
                                decodedDurationSec += decodedFrames.toDouble() / sampleRate.coerceAtLeast(1)
                            }
                            outputEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            decoder.releaseOutputBuffer(outputIndex, false)
                            didWork = true
                            if (outputEos) break
                        }
                        else -> break
                    }
                }
                if (!didWork) Thread.sleep(1L)
            }
            return decodedDurationSec
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun MediaFormat.intOr(key: String, fallback: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(fallback) else fallback

    private fun loadCover(config: ExportConfig): Bitmap {
        config.coverUri?.let { return decodeImage(it, 1024) }
        config.audioUri?.let {
            val bitmap = runCatching { MediaParsers.readId3(context, it).cover }.getOrNull()
            if (bitmap != null) return bitmap
        }
        val titleFont = InterFonts.load(context, 44f).light
        val subtitleFont = InterFonts.load(context, 24f).regular
        return MediaParsers.createDefaultCover(1024, titleFont, subtitleFont)
    }

    private fun decodeImage(uri: Uri, maxEdge: Int): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val ratio = min(1.0, maxEdge.toDouble() / max(info.size.width, info.size.height).coerceAtLeast(1))
            decoder.setTargetSize(
                max(1, (info.size.width * ratio).roundToInt()),
                max(1, (info.size.height * ratio).roundToInt())
            )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
        }
    }

    private fun encodeVideo(
        output: File,
        config: ExportConfig,
        timeline: ExactTimeline,
        cover: Bitmap,
        background: Bitmap,
        bgReader: BgVideoFrameReader?,
        lyrics: List<LyricLine>,
        eqFrames: List<EqFrame>
    ): VideoStats {
        val shader = LiquidGlassShader()
        val overlays = OverlayRenderer(context)
        val choice = selectEncoder(
            config.outputWidth,
            config.outputHeight,
            config.resolution == ExportResolution.FHD_1080
        )
        val codec = choice.codec
        var inputSurface: Surface? = choice.inputSurface
        var egl: EglOutput? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var eos = false
        var written = 0
        val pts = LongArray(timeline.totalFrames)
        val info = MediaCodec.BufferInfo()
        val hasLrc = lyrics.isNotEmpty()
        try {
            val outputEgl = EglOutput(inputSurface ?: throw IllegalStateException("Encoder input surface yoxdur."))
            egl = outputEgl
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            shader.initialize(context)
            bgReader?.initializeGl()

            fun drain(end: Boolean) {
                var idle = 0
                while (true) {
                    val index = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!end || ++idle > 8) return
                        }
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            check(!muxerStarted) { "Video encoder output format iki dəfə dəyişdi." }
                            val outputFormat = codec.outputFormat
                            fun colorValue(key: String): Int? =
                                if (outputFormat.containsKey(key)) runCatching { outputFormat.getInteger(key) }.getOrNull() else null
                            Log.i(
                                "HTML2MP4",
                                "AVC output format: color-standard=${colorValue(MediaFormat.KEY_COLOR_STANDARD)}, " +
                                    "color-range=${colorValue(MediaFormat.KEY_COLOR_RANGE)}, " +
                                    "color-transfer=${colorValue(MediaFormat.KEY_COLOR_TRANSFER)}"
                            )
                            trackIndex = muxer!!.addTrack(outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        index >= 0 -> {
                            val encoded = codec.getOutputBuffer(index)
                            if (encoded != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                check(muxerStarted && trackIndex >= 0) { "Video muxer hazır deyil." }
                                encoded.position(info.offset)
                                encoded.limit(info.offset + info.size)
                                val sample = MediaCodec.BufferInfo()
                                sample.set(0, info.size, info.presentationTimeUs, info.flags)
                                muxer!!.writeSampleData(trackIndex, encoded, sample)
                                if (written < pts.size) pts[written] = info.presentationTimeUs
                                written++
                            }
                            val isEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(index, false)
                            if (isEos) {
                                eos = true
                                return
                            }
                        }
                        else -> return
                    }
                }
            }

            var lastProgressAt = 0L
            var lastProgressPercent = -1
            for (frame in 0 until timeline.totalFrames) {
                checkNotCancelled()
                val time = timeline.frameTimeSec(frame)
                val bgTextureId = bgReader?.textureAt(time) ?: 0
                val bg = if (bgTextureId != 0) background else bgReader?.frameAt(time) ?: background
                val eq = eqFrames.getOrElse(frame) { eqFrames.lastOrNull() ?: EqFrame(FloatArray(5) { 0.24f }, 0f) }
                val lyricRowCount = if (hasLrc) {
                    LrcPerspectiveRenderer.estimateRowCount(
                        context,
                        config.outputWidth,
                        config.outputHeight,
                        time,
                        timeline.safeClipStartSec,
                        lyrics,
                        config.formatMode,
                        timeline.isIntroFrame(time),
                        timeline.introActiveDur
                    )
                } else 1
                val transform = overlays.stageTransformAt(time, config, timeline)
                val overlay = overlays.renderFrame(
                    width = config.outputWidth,
                    height = config.outputHeight,
                    timeSec = time,
                    config = config,
                    timeline = timeline,
                    cover = cover,
                    lyrics = lyrics,
                    eq = eq,
                    lyricRowCount = lyricRowCount,
                    showLiveIdle = false
                )
                shader.drawFrame(
                    width = config.outputWidth,
                    height = config.outputHeight,
                    timeSec = time,
                    background = bg,
                    cover = cover,
                    overlay = overlay,
                    config = config,
                    features = eq,
                    playing = !timeline.isSilentTail(time),
                    hasLrc = hasLrc,
                    lrcLines = lyrics,
                    clipStartSec = timeline.safeClipStartSec,
                    availableMusicSec = timeline.availableMusicSec,
                    lyricsVisible = timeline.lyricsAllowed(time),
                    stageScale = transform.scale,
                    stageOffsetYCss = transform.offsetYCss,
                    cardAlpha = transform.alpha,
                    cardBlur = transform.blurPx,
                    playingSmooth = timeline.playingSmoothAt(time),
                    lyricRowCount = lyricRowCount,
                    instantLrc = false,
                    backgroundTextureId = bgTextureId,
                    backgroundTextureWidth = bgReader?.textureWidth ?: 0,
                    backgroundTextureHeight = bgReader?.textureHeight ?: 0
                )
                drain(false)
                outputEgl.present(timeline.framePresentationTimeNs(frame))
                drain(false)
                val now = SystemClock.elapsedRealtime()
                val percent = (frame + 1) * 100 / timeline.totalFrames
                if (percent != lastProgressPercent || now - lastProgressAt >= 200L) {
                    onProgress(
                        15 + ((frame + 1) * 83 / timeline.totalFrames).coerceIn(0, 83),
                        100,
                        "Kadr " + (frame + 1) + " / " + timeline.totalFrames
                    )
                    lastProgressAt = now
                    lastProgressPercent = percent
                }
            }
            codec.signalEndOfInputStream()
            val deadline = SystemClock.elapsedRealtime() + 30_000L
            while (!eos && SystemClock.elapsedRealtime() < deadline) drain(true)
            check(eos) { "Video encoder EOS vermədi." }
            check(muxerStarted) { "Video encoder output format vermədi." }
            muxer.stop()
            muxerStarted = false
            return VideoStats(codec.name, choice.profile, choice.bitrate, written, pts.copyOf(min(written, pts.size)))
        } finally {
            runCatching { overlays.release() }
            runCatching { shader.release() }
            runCatching { bgReader?.releaseGl() }
            runCatching { egl?.close() }
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { inputSurface?.release() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    private fun selectEncoder(width: Int, height: Int, fullHd: Boolean): EncoderChoice {
        val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
            .sortedByDescending { runCatching { it.isHardwareAccelerated }.getOrDefault(false) }
        val targetBitrate = if (fullHd) 16_000_000 else 8_000_000
        val profiles = listOf(
            Triple("high-vbr", MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR),
            Triple("high-cbr", MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR),
            Triple("baseline-cbr", MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR),
            Triple("default-vbr", 0, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR),
            Triple("default-cbr", 0, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR),
            Triple("default-auto", 0, -1),
            Triple("minimal", 0, -1)
        )
        var attempted = 0
        var lastFailure: String? = null
        for (info in infos) {
            checkNotCancelled()
            if (Build.VERSION.SDK_INT >= 29 && info.isAlias) continue
            val caps = runCatching {
                info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }.getOrNull() ?: continue
            val videoCaps = caps.videoCapabilities ?: continue
            if (!videoCaps.supportedWidths.contains(width) || !videoCaps.supportedHeights.contains(height)) continue
            val supports60 = runCatching {
                videoCaps.areSizeAndRateSupported(width, height, ExactTimeline.FPS.toDouble())
            }.getOrDefault(false)
            if (!supports60) {
                // Some vendor codecs under-report frame-rate ranges. Still try configure();
                // the exact output timestamps are validated after encoding.
                Log.w("HTML2MP4", "Encoder ${info.name} does not advertise ${ExactTimeline.FPS} FPS at ${width}x${height}; testing configure()")
            }
            for (profile in profiles) {
                checkNotCancelled()
                attempted++
                val codec = runCatching { MediaCodec.createByCodecName(info.name) }.getOrNull() ?: continue
                var surface: Surface? = null
                var codecStarted = false
                val bitrate = if (profile.first == "minimal") {
                    max(if (fullHd) 10_000_000 else 6_000_000, targetBitrate / 2)
                } else targetBitrate
                try {
                    val format = MediaFormat.createVideoFormat(
                        MediaFormat.MIMETYPE_VIDEO_AVC,
                        width,
                        height
                    ).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, ExactTimeline.FPS)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                        if (Build.VERSION.SDK_INT >= 29) {
                            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                        }
                        if (profile.first != "minimal") {
                            setFloat(MediaFormat.KEY_OPERATING_RATE, ExactTimeline.FPS.toFloat())
                        }
                        // Let the codec choose a compatible level for the requested dimensions and exact 60 FPS timestamps.
                        // Explicit profile is tested, but a fixed AVC level is intentionally omitted.
                        if (profile.second != 0) {
                            setInteger(MediaFormat.KEY_PROFILE, profile.second)
                        }
                        if (profile.third >= 0) setInteger(MediaFormat.KEY_BITRATE_MODE, profile.third)
                        if (profile.first != "minimal" && Build.VERSION.SDK_INT >= 24) {
                            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                        }
                    }
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    surface = codec.createInputSurface()
                    codec.start()
                    codecStarted = true
                    Log.i("HTML2MP4", "Selected AVC encoder ${info.name}, profile=${profile.first}, bitrate=${bitrate}, 60fps")
                    return EncoderChoice(codec, surface, profile.first, bitrate)
                } catch (error: Throwable) {
                    lastFailure = "${info.name}/${profile.first}: ${error.message ?: error.javaClass.simpleName}"
                    Log.w("HTML2MP4", "AVC encoder candidate rejected: $lastFailure", error)
                    runCatching { surface?.release() }
                    if (codecStarted) runCatching { codec.stop() }
                    runCatching { codec.release() }
                }
            }
        }
        val detail = lastFailure?.let { " Son konfiqurasiya xətası: $it" } ?: ""
        throw IllegalStateException(
            "Bu cihazda ${width}x${height} ölçüsündə sabit 60 FPS H.264 encoder başladılmadı. " +
                "${infos.size} encoder yoxlanıldı, ${attempted} konfiqurasiya sınağı edildi.$detail"
        )
    }

    private fun validateFrameTimestamps(pts: LongArray, timeline: ExactTimeline): Boolean {
        if (!validateCfrFrameTimestampSteps(pts, timeline.totalFrames)) return false
        val offsetUs = pts.first()
        if (offsetUs != 0L) {
            Log.w(
                "HTML2MP4",
                "Encoder PTS uses a constant vendor origin offset (${offsetUs}us); validating CFR relative to the first frame."
            )
        }
        return true
    }

    private fun muxStreams(video: File, audio: File, output: File) {
        val ve = MediaExtractor()
        val ae = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            ve.setDataSource(video.absolutePath)
            ae.setDataSource(audio.absolutePath)
            val vt = findTrack(ve, "video/")
            val at = findTrack(ae, "audio/")
            require(vt >= 0 && at >= 0) { "MP4 daxilində video və audio axınları tapılmadı." }
            ve.selectTrack(vt)
            ae.selectTrack(at)
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outV = muxer.addTrack(ve.getTrackFormat(vt))
            val outA = muxer.addTrack(ae.getTrackFormat(at))
            muxer.start()
            var lastAudioPts = -1L
            var lastVideoPts = -1L
            var firstVideoPtsOriginUs: Long? = null
            var videoDone = false
            var audioDone = false
            var vBuf = ByteBuffer.allocateDirect(8 * 1024 * 1024)
            var aBuf = ByteBuffer.allocateDirect(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                checkNotCancelled()
                val vTime = if (!videoDone && ve.sampleTrackIndex >= 0) ve.sampleTime else Long.MAX_VALUE
                val aTime = if (!audioDone && ae.sampleTrackIndex >= 0) ae.sampleTime else Long.MAX_VALUE
                if (vTime == Long.MAX_VALUE && aTime == Long.MAX_VALUE) break
                val isVideo = vTime <= aTime
                val extractor = if (isVideo) ve else ae
                val time = extractor.sampleTime
                val sampleSize = extractor.sampleSize
                if (!isMuxSampleSizeSafe(sampleSize)) {
                    throw IOException(
                        "MP4 sample ölçüsü təhlükəsiz ${MAX_MUX_SAMPLE_BYTES / (1024L * 1024L)} MB yaddaş limitini keçir."
                    )
                }
                if (isVideo && sampleSize > vBuf.capacity()) {
                    vBuf = ByteBuffer.allocateDirect(sampleSize.toInt())
                } else if (!isVideo && sampleSize > aBuf.capacity()) {
                    aBuf = ByteBuffer.allocateDirect(sampleSize.toInt())
                }
                val buffer = if (isVideo) vBuf else aBuf
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) {
                    if (isVideo) videoDone = true else audioDone = true
                    continue
                }
                val pts = if (isVideo) {
                    val origin = firstVideoPtsOriginUs ?: time.coerceAtLeast(0L).also {
                        firstVideoPtsOriginUs = it
                    }
                    val rebased = rebaseMuxVideoPtsToOrigin(time, origin)
                    if (rebased <= lastVideoPts) lastVideoPts + 1L else rebased
                } else {
                    if (time <= lastAudioPts) lastAudioPts + 1L else time.coerceAtLeast(0L)
                }
                if (isVideo) lastVideoPts = pts else lastAudioPts = pts
                val sampleFlags = extractor.sampleFlags
                var muxerFlags = 0
                if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    muxerFlags = muxerFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                }
                if (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0) {
                    muxerFlags = muxerFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                }
                info.set(0, size, pts, muxerFlags)
                buffer.position(0)
                buffer.limit(size)
                muxer.writeSampleData(if (isVideo) outV else outA, buffer, info)
                if (!extractor.advance()) {
                    if (isVideo) videoDone = true else audioDone = true
                }
            }
            muxer.stop()
        } finally {
            runCatching { muxer?.release() }
            runCatching { ve.release() }
            runCatching { ae.release() }
        }
    }

    private fun findTrack(extractor: MediaExtractor, prefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            if (extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true) return i
        }
        return -1
    }

    private fun publish(file: File): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "HTML2MP4_" + System.currentTimeMillis() + ".mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/HTML2MP4")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore MP4 sətri yarada bilmədi.")
        try {
            context.contentResolver.openOutputStream(uri, "w")?.use { out ->
                FileInputStream(file).use { input ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        checkNotCancelled()
                        val count = input.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                    }
                }
            } ?: throw IllegalStateException("MP4 faylı yaddaşa yazılmadı.")
            checkNotCancelled()
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(context.contentResolver.update(uri, done, null, null) == 1) { "MP4 faylı yayımlanmadı." }
            return uri
        } catch (t: Throwable) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            throw t
        }
    }

    private fun cleanupStalePending() {
        val cutoff = System.currentTimeMillis() / 1000L - 86400L
        val selection = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.IS_PENDING + "=1"
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED),
                selection,
                arrayOf(Environment.DIRECTORY_MOVIES + "/HTML2MP4/"),
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                while (cursor.moveToNext()) {
                    if (cursor.getLong(dateCol) < cutoff) {
                        val stale = Uri.withAppendedPath(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            cursor.getLong(idCol).toString()
                        )
                        runCatching { context.contentResolver.delete(stale, null, null) }
                    }
                }
            }
        }.onFailure { Log.w("HTML2MP4", "Stale pending MediaStore query failed; export will continue.", it) }
    }
}