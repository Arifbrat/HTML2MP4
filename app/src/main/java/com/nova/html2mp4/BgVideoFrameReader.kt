package com.nova.html2mp4

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal fun resolveManualVideoRotation(rotationDegrees: Int, surfaceTransformRotates: Boolean): Float {
    if (surfaceTransformRotates) return 0f
    return (((rotationDegrees % 360) + 360) % 360).toFloat()
}

internal fun resolveManualVideoRotation(rotationDegrees: Int, surfaceTransform: FloatArray): Float {
    val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
    val transformRotates = surfaceTransform.size > 4 && (
        abs(surfaceTransform[1]) > 0.001f ||
            abs(surfaceTransform[4]) > 0.001f ||
            (normalizedRotation == 180 && surfaceTransform[0] < -0.5f)
        )
    return resolveManualVideoRotation(rotationDegrees, transformRotates)
}

internal fun backgroundVideoFrameSlotUs(
    sequenceTimeSec: Double,
    durationSec: Double,
    fps: Int = ExactTimeline.FPS
): Long {
    if (!sequenceTimeSec.isFinite() || !durationSec.isFinite() || durationSec <= 0.0) return 0L
    val safeFps = fps.coerceAtLeast(1)
    val loopTime = ((sequenceTimeSec % durationSec) + durationSec) % durationSec
    return (floor(loopTime * safeFps + 1e-7) / safeFps * 1_000_000.0).toLong()
}

/**
 * Deterministic background-video source:
 * MediaExtractor -> MediaCodec -> SurfaceTexture/OES -> bounded output-resolution GLES3 FBO.
 *
 * A bounded MediaMetadataRetriever path remains as the compatibility fallback.
 * Call initializeGl() only after the export/preview EGL context is current, and
 * releaseGl() before that context is destroyed.
 */
internal object BackgroundVideoDecodeConfig {
    const val HTML_PARITY_MAX_EDGE = 384
    const val OFFLINE_EXPORT_MAX_EDGE = 768
}

internal fun isEmptyVideoEosBuffer(size: Int, eos: Boolean): Boolean = size == 0 && eos

class BgVideoFrameReader(
    context: Context,
    private val uri: Uri,
    private val maxEdge: Int = BackgroundVideoDecodeConfig.HTML_PARITY_MAX_EDGE,
    private val isOfflineExport: Boolean = false
) : AutoCloseable {
    private val appContext = context.applicationContext
    private var retriever: MediaMetadataRetriever? = null
    val durationSec: Double
    private val rotation: Int

    private var extractor: MediaExtractor? = null
    private var decoder: MediaCodec? = null
    private var decoderSurface: Surface? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var frameThread: HandlerThread? = null
    private var frameListenerHandler: Handler? = null
    private var frameGeneration = 0L
    private var externalTexture = 0
    private var fboTexture = 0
    private var framebuffer = 0
    private var program = 0
    private var vao = 0
    private var uTransformLoc = -1
    private var uRotationLoc = -1
    private var uToneMapTransferLoc = -1
    private var uToneMapStandardLoc = -1
    private var sourceColorTransfer: Int? = null
    private var sourceColorStandard: Int? = null
    private var toneMapTransfer = 0
    private var toneMapStandard = MediaFormat.COLOR_STANDARD_BT2020
    private var sdrToneMapRequested = false
    private var fboWidth = 1
    private var fboHeight = 1
    private val transform = FloatArray(16)
    private val frameLock = Object()
    @Volatile private var frameAvailable = false
    private var pendingOutputIndex = -1
    private var pendingOutputPtsUs = -1L
    private var inputEos = false
    private var outputEos = false
    private var glReady = false
    private var glFailed = false
    private var selectedVideoTrack = -1
    private var decodedUntilUs = -1L
    private var basePtsUs: Long? = null
    private var cachedSlot = Long.MIN_VALUE
    private var consecutiveFrameFailures = 0
    private var fallbackWarningLogged = false
    private var fallbackFailureLogged = false
    private var cachedFallbackFrame: Bitmap? = null
    private var cachedFallbackSlot = Long.MIN_VALUE
    private var lastFallbackQueryElapsed = 0L

    init {
        try {
            require(isAllowedMediaUriScheme(uri.scheme)) {
                "Dəstəklənməyən video URI sxemi: ${uri.scheme}"
            }
            val initialRetriever = MediaMetadataRetriever()
            retriever = initialRetriever
            if (uri.scheme == "file") {
                val selectedRoot = java.io.File(appContext.filesDir, "selected-media")
                val selectedFile = java.io.File(uri.path ?: throw IllegalArgumentException("Fon videosunun yolu tapılmadı."))
                require(isCanonicalFileWithinRoot(selectedFile, selectedRoot)) {
                    "file:// video URI-si yalnız tətbiqin selected-media qovluğundakı mövcud fayla aid ola bilər."
                }
                initialRetriever.setDataSource(selectedFile.absolutePath)
            } else initialRetriever.setDataSource(appContext, uri)
            val metadataDuration = initialRetriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toDoubleOrNull()?.div(1000.0) ?: 0.0
            durationSec = if (metadataDuration > 0.0) metadataDuration else runCatching {
                val durationExtractor = MediaExtractor()
                try {
                    if (uri.scheme == "file") {
                        val selectedRoot = java.io.File(appContext.filesDir, "selected-media")
                        val selectedFile = java.io.File(uri.path ?: throw IllegalArgumentException("Video yolu tapılmadı."))
                        require(isCanonicalFileWithinRoot(selectedFile, selectedRoot)) {
                            "file:// video URI-si yalnız tətbiqin selected-media qovluğundakı mövcud fayla aid ola bilər."
                        }
                        durationExtractor.setDataSource(selectedFile.absolutePath)
                    } else {
                        durationExtractor.setDataSource(appContext, uri, null)
                    }
                    var extractedDuration = 0.0
                    for (index in 0 until durationExtractor.trackCount) {
                        val format = durationExtractor.getTrackFormat(index)
                        if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true &&
                            format.containsKey(MediaFormat.KEY_DURATION)
                        ) {
                            extractedDuration = format.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
                            break
                        }
                    }
                    extractedDuration
                } finally {
                    durationExtractor.release()
                }
            }.onFailure {
                Log.w(
                    "HTML2MP4",
                    "Background video duration metadata and extractor probes failed; video frames will be disabled.",
                    it
                )
            }.getOrDefault(0.0)
            rotation = initialRetriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()?.let { ((it % 360) + 360) % 360 } ?: 0
        } catch (error: Throwable) {
            retriever?.let { runCatching { it.release() } }
            retriever = null
            throw error
        }
    }

    val textureWidth: Int
        get() = fboWidth

    val textureHeight: Int
        get() = fboHeight

    fun initializeGl() {
        if (glReady || glFailed) return
        cachedSlot = Long.MIN_VALUE
        try {
            val metadataExtractor = MediaExtractor()
            extractor = metadataExtractor
            if (uri.scheme == "file") {
                val selectedRoot = java.io.File(appContext.filesDir, "selected-media")
                val selectedFile = java.io.File(uri.path ?: throw IllegalArgumentException("Fon videosunun yolu tapılmadı."))
                require(isCanonicalFileWithinRoot(selectedFile, selectedRoot)) {
                    "file:// video URI-si yalnız tətbiqin selected-media qovluğundakı mövcud fayla aid ola bilər."
                }
                metadataExtractor.setDataSource(selectedFile.absolutePath)
            } else metadataExtractor.setDataSource(appContext, uri, null)
            for (i in 0 until metadataExtractor.trackCount) {
                val format = metadataExtractor.getTrackFormat(i)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    selectedVideoTrack = i
                    break
                }
            }
            check(selectedVideoTrack >= 0) { "Arxa fon videosunda video axını tapılmadı." }
            val extractorFormat = metadataExtractor.getTrackFormat(selectedVideoTrack)
            // Keep the source rotation metadata; the SurfaceTexture transform is inspected below.
            val mime = extractorFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Video MIME tipi müəyyən edilmədi.")
            metadataExtractor.selectTrack(selectedVideoTrack)

            val transfer = if (extractorFormat.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                runCatching { extractorFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER) }.getOrNull()
            } else null
            sourceColorTransfer = transfer
            sourceColorStandard = extractorFormat.getIntegerOrNull(MediaFormat.KEY_COLOR_STANDARD)
            sdrToneMapRequested = HdrToneMapping.shouldRequestSdr(Build.VERSION.SDK_INT, transfer)
            if (HdrToneMapping.isHdrTransfer(transfer)) {
                Log.i("HTML2MP4", "HDR background detected (transfer=$transfer); requesting SDR decoder output when supported.")
            }
            val decoderInfo = findDecoder(mime)
            var codec = if (decoderInfo != null) {
                MediaCodec.createByCodecName(decoderInfo.name)
            } else {
                MediaCodec.createDecoderByType(mime)
            }
            decoder = codec

            externalTexture = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTexture)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

            val videoWidth = extractorFormat.getIntegerOrNull(MediaFormat.KEY_WIDTH) ?: maxEdge
            val videoHeight = extractorFormat.getIntegerOrNull(MediaFormat.KEY_HEIGHT) ?: maxEdge
            val rotated = rotation == 90 || rotation == 270
            val sourceW = if (rotated) videoHeight else videoWidth
            val sourceH = if (rotated) videoWidth else videoHeight
            val ratio = min(1.0, maxEdge.toDouble() / max(sourceW, sourceH).coerceAtLeast(1))
            fboWidth = max(1, (sourceW * ratio).roundToInt())
            fboHeight = max(1, (sourceH * ratio).roundToInt())

            val thread = HandlerThread("BgVideoFrameListener").apply { start() }
            frameThread = thread
            val listenerHandler = Handler(thread.looper)
            frameListenerHandler = listenerHandler

            surfaceTexture = SurfaceTexture(externalTexture).apply {
                setDefaultBufferSize(fboWidth, fboHeight)
            }
            installFrameAvailableListener()
            decoderSurface = Surface(surfaceTexture)
            if (sdrToneMapRequested) {
                runCatching {
                    extractorFormat.setInteger(
                        MediaFormat.KEY_COLOR_TRANSFER_REQUEST,
                        MediaFormat.COLOR_TRANSFER_SDR_VIDEO
                    )
                }.onFailure {
                    sdrToneMapRequested = false
                    Log.w("HTML2MP4", "Decoder does not accept KEY_COLOR_TRANSFER_REQUEST; applying GLES tone mapping.", it)
                }
            }
            try {
                codec.configure(extractorFormat, decoderSurface, null, 0)
            } catch (error: Throwable) {
                if (!sdrToneMapRequested) throw error
                Log.w("HTML2MP4", "Decoder SDR-output request was rejected; retrying with source HDR format.", error)
                runCatching { codec.release() }
                val retryFormat = metadataExtractor.getTrackFormat(selectedVideoTrack)
                codec = if (decoderInfo != null) {
                    MediaCodec.createByCodecName(decoderInfo.name)
                } else {
                    MediaCodec.createDecoderByType(mime)
                }
                decoder = codec
                sdrToneMapRequested = false
                codec.configure(retryFormat, decoderSurface, null, 0)
            }
            codec.start()
            if (sdrToneMapRequested) {
                val acceptedRequest = runCatching {
                    codec.outputFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST)
                }.getOrNull()
                sdrToneMapRequested = acceptedRequest == MediaFormat.COLOR_TRANSFER_SDR_VIDEO
            }
            updateDecodedColorInfo(runCatching { codec.outputFormat }.getOrNull())
            // Hardware decoding is ready; the metadata retriever is now only needed by fallback.
            retriever?.let { runCatching { it.release() } }
            retriever = null

            fboTexture = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTexture)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_MIRRORED_REPEAT)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_MIRRORED_REPEAT)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                fboWidth, fboHeight, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )

            framebuffer = IntArray(1).also { GLES30.glGenFramebuffers(1, it, 0) }[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, fboTexture, 0
            )
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) {
                "Fon videosu üçün GLES FBO yaradıla bilmədi."
            }
            program = link(VERTEX_SHADER, FRAGMENT_SHADER)
            val uVideoLoc = GLES30.glGetUniformLocation(program, "uVideo")
            uTransformLoc = GLES30.glGetUniformLocation(program, "uTransform")
            uRotationLoc = GLES30.glGetUniformLocation(program, "uRotation")
            uToneMapTransferLoc = GLES30.glGetUniformLocation(program, "uToneMapTransfer")
            uToneMapStandardLoc = GLES30.glGetUniformLocation(program, "uToneMapStandard")

            val vaoIds = IntArray(1)
            GLES30.glGenVertexArrays(1, vaoIds, 0)
            vao = vaoIds[0]
            GLES30.glUseProgram(program)
            GLES30.glUniform1i(uVideoLoc, 0)
            glReady = true
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        } catch (error: Throwable) {
            Log.e("HTML2MP4", "Background video hardware decoder initialization failed; MediaMetadataRetriever fallback will be used.", error)
            glFailed = true
            releaseGl()
            releaseDecoder()
        }
    }

    @Synchronized
    fun textureAt(sequenceTimeSec: Double): Int {
        if (durationSec <= 0.0 || !glReady || glFailed) return 0
        val slot = backgroundVideoFrameSlotUs(sequenceTimeSec, durationSec)
        if (cachedSlot == slot) return fboTexture
        return try {
            if (decodeToFbo(slot)) {
                cachedSlot = slot
                consecutiveFrameFailures = 0
                fboTexture
            } else if (cachedSlot != Long.MIN_VALUE) {
                fboTexture
            } else 0
        } catch (error: Throwable) {
            consecutiveFrameFailures++
            Log.w("HTML2MP4", "Background video hardware decode stalled ($consecutiveFrameFailures/3); preserving the last frame before MediaMetadataRetriever fallback.", error)
            if (consecutiveFrameFailures < 3) {
                if (cachedSlot != Long.MIN_VALUE) fboTexture else 0
            } else {
                glFailed = true
                releaseGl()
                releaseDecoder()
                0
            }
        }
    }

    @Synchronized
    fun frameAt(sequenceTimeSec: Double): Bitmap? {
        if (durationSec <= 0.0) return null
        if (!fallbackWarningLogged) {
            Log.w("HTML2MP4", "Using MediaMetadataRetriever compatibility fallback for background video frames.")
            fallbackWarningLogged = true
        }
        // MediaMetadataRetriever remains a 30 FPS compatibility fallback to avoid
        // excessive CPU decoding on devices where the SurfaceTexture path fails.
        val slot = backgroundVideoFrameSlotUs(sequenceTimeSec, durationSec, fps = 30)
        if (cachedFallbackSlot == slot) return cachedFallbackFrame
        val now = SystemClock.elapsedRealtime()
        if (!isOfflineExport && cachedFallbackFrame != null && now - lastFallbackQueryElapsed < 25L) {
            return cachedFallbackFrame
        }
        lastFallbackQueryElapsed = now
        val result = try {
            fallbackFrameAt(slot)
        } catch (error: RuntimeException) {
            if (!fallbackFailureLogged) {
                Log.w(
                    "HTML2MP4",
                    "MediaMetadataRetriever background-frame fallback failed; retaining the last decoded frame.",
                    error
                )
                fallbackFailureLogged = true
            }
            cachedFallbackFrame
        }
        if (result != null) {
            cachedFallbackFrame?.takeIf { it !== result }?.recycle()
            cachedFallbackFrame = result
            cachedFallbackSlot = slot
        }
        return result
    }

    private fun normalizePts(ptsUs: Long): Long {
        val base = basePtsUs ?: ptsUs.also { basePtsUs = it }
        return (ptsUs - base).coerceAtLeast(0L)
    }

    private fun decodeToFbo(targetUs: Long): Boolean {
        decoder ?: return false
        extractor ?: return false
        if (targetUs < decodedUntilUs - 16_000L) resetDecoder()
        if (targetUs > decodedUntilUs) pumpTo(targetUs)
        if (decodedUntilUs < 0L && pendingOutputIndex >= 0) {
            val codec = decoder ?: return false
            val outputIndex = pendingOutputIndex
            val outputPts = pendingOutputPtsUs
            codec.releaseOutputBuffer(outputIndex, true)
            pendingOutputIndex = -1
            pendingOutputPtsUs = -1L
            awaitFrame()
            surfaceTexture?.updateTexImage()
            decodedUntilUs = outputPts
        }
        if (decodedUntilUs < 0L || (decodedUntilUs < targetUs && !outputEos)) return false

        val texture = surfaceTexture ?: return false
        texture.getTransformMatrix(transform)
        val manualRotation = resolveManualVideoRotation(rotation, transform)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
        GLES30.glViewport(0, 0, fboWidth, fboHeight)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glUseProgram(program)
        GLES30.glBindVertexArray(vao)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTexture)
        GLES30.glUniformMatrix4fv(uTransformLoc, 1, false, transform, 0)
        GLES30.glUniform1f(uRotationLoc, manualRotation)
        GLES30.glUniform1i(uToneMapTransferLoc, toneMapTransfer)
        GLES30.glUniform1i(uToneMapStandardLoc, toneMapStandard)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTexture)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return true
    }

    private fun pumpTo(targetUs: Long) {
        val codec = decoder ?: return
        val source = extractor ?: return
        val info = MediaCodec.BufferInfo()
        var idle = 0
        var steps = 0
        val maxSteps = ((targetUs - decodedUntilUs).coerceAtLeast(0L) / 16_000L + 240L)
            .coerceAtMost(100_000L).toInt()
        while (decodedUntilUs < targetUs && !outputEos && steps++ < maxSteps) {
            var worked = false
            if (pendingOutputIndex >= 0) {
                if (pendingOutputPtsUs <= targetUs) {
                    val outputIndex = pendingOutputIndex
                    val outputPts = pendingOutputPtsUs
                    codec.releaseOutputBuffer(outputIndex, true)
                    pendingOutputIndex = -1
                    pendingOutputPtsUs = -1L
                    awaitFrame()
                    surfaceTexture?.updateTexImage()
                    decodedUntilUs = max(decodedUntilUs, outputPts)
                    worked = true
                } else {
                    break
                }
            }
            if (!inputEos && pendingOutputIndex < 0) {
                val inputIndex = codec.dequeueInputBuffer(0)
                if (inputIndex >= 0) {
                    val input = codec.getInputBuffer(inputIndex)
                        ?: throw IllegalStateException("Fon video decoder input buffer yoxdur.")
                    input.clear()
                    val size = source.readSampleData(input, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEos = true
                    } else {
                        codec.queueInputBuffer(inputIndex, 0, size, source.sampleTime.coerceAtLeast(0L), 0)
                        source.advance()
                    }
                    worked = true
                }
            }
            if (pendingOutputIndex >= 0) {
                if (worked) idle = 0 else idle++
                if (idle > 900) {
                    Log.w("HTML2MP4", "Background video decoder remained idle for 1.8s while waiting for a queued output frame.")
                    break
                }
                if (!worked) Thread.sleep(2L)
                continue
            }
            val out = codec.dequeueOutputBuffer(info, 0)
            when {
                out == MediaCodec.INFO_TRY_AGAIN_LATER -> {}
                out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    updateDecodedColorInfo(codec.outputFormat)
                    worked = true
                }
                out >= 0 -> {
                    val pts = normalizePts(info.presentationTimeUs)
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (isEmptyVideoEosBuffer(info.size, eos)) {
                        outputEos = true
                        codec.releaseOutputBuffer(out, false)
                    } else if (info.size > 0 && pts <= targetUs) {
                        codec.releaseOutputBuffer(out, true)
                        awaitFrame()
                        surfaceTexture?.updateTexImage()
                        decodedUntilUs = max(decodedUntilUs, pts)
                    } else {
                        pendingOutputIndex = out
                        pendingOutputPtsUs = pts
                        if (eos) outputEos = true
                        break
                    }
                    if (eos) outputEos = true
                    worked = true
                }
                else -> {}
            }
            if (!worked) {
                if (++idle > 900) {
                    Log.w("HTML2MP4", "Background video decoder made no progress for 1.8s; retaining the last decoded frame.")
                    break
                }
                Thread.sleep(2L)
            } else idle = 0
        }
    }

    private fun awaitFrame() {
        synchronized(frameLock) {
            var attempts = 0
            while (!frameAvailable && attempts < 3) {
                val end = SystemClock.uptimeMillis() + 300L
                while (!frameAvailable && SystemClock.uptimeMillis() < end) {
                    frameLock.wait(10L)
                }
                attempts++
            }
            check(frameAvailable) { "SurfaceTexture fon video kadrını vaxtında vermədi." }
            frameAvailable = false
        }
    }

    private fun updateDecodedColorInfo(format: MediaFormat?) {
        val outputTransfer = format?.let {
            if (it.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                runCatching { it.getInteger(MediaFormat.KEY_COLOR_TRANSFER) }.getOrNull()
            } else null
        }
        val inputTransferRequest = format?.let {
            if (it.containsKey(MediaFormat.KEY_COLOR_TRANSFER_REQUEST)) {
                runCatching { it.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST) }.getOrNull()
            } else null
        }
        val resolvedOutputTransfer = HdrToneMapping.resolveOutputTransfer(
            sourceColorTransfer, outputTransfer, inputTransferRequest
        )
        val outputStandard = format?.getIntegerOrNull(MediaFormat.KEY_COLOR_STANDARD)
        if (outputTransfer == null && HdrToneMapping.isHdrTransfer(sourceColorTransfer)) {
            Log.w("HTML2MP4", "Decoder output format omitted COLOR_TRANSFER; using source metadata and accepted SDR request as fallback.")
        }
        val toneMapRequestApplied = outputTransfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO
        toneMapTransfer = if (
            HdrToneMapping.shouldToneMap(sourceColorTransfer, resolvedOutputTransfer, toneMapRequestApplied)
        ) {
            sourceColorTransfer ?: 0
        } else 0
        toneMapStandard = outputStandard ?: sourceColorStandard ?: MediaFormat.COLOR_STANDARD_BT2020
        if (toneMapTransfer != 0) {
            Log.w(
                "HTML2MP4",
                "Applying GLES HDR-to-SDR tone mapping (transfer=$toneMapTransfer, standard=$toneMapStandard)."
            )
        }
    }

    private fun resetDecoder() {
        val codec = decoder ?: return
        val source = extractor ?: return
        pendingOutputIndex = -1
        pendingOutputPtsUs = -1L
        inputEos = false
        outputEos = false
        decodedUntilUs = -1L
        basePtsUs = null
        synchronized(frameLock) {
            frameGeneration += 1L
            frameAvailable = false
        }
        codec.flush()
        installFrameAvailableListener()
        source.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
    }

    private fun installFrameAvailableListener() {
        val texture = surfaceTexture ?: return
        val handler = frameListenerHandler ?: return
        val generation = synchronized(frameLock) { frameGeneration }
        texture.setOnFrameAvailableListener({
            synchronized(frameLock) {
                if (frameGeneration == generation) {
                    frameAvailable = true
                    frameLock.notifyAll()
                }
            }
        }, handler)
    }

    private fun metadataRetriever(): MediaMetadataRetriever {
        retriever?.let { return it }
        val created = MediaMetadataRetriever()
        try {
            if (uri.scheme == "file") {
                val selectedRoot = java.io.File(appContext.filesDir, "selected-media")
                val selectedFile = java.io.File(uri.path ?: throw IllegalArgumentException("Fon videosunun yolu tapılmadı."))
                require(isCanonicalFileWithinRoot(selectedFile, selectedRoot)) {
                    "file:// video URI-si yalnız tətbiqin selected-media qovluğundakı mövcud fayla aid ola bilər."
                }
                created.setDataSource(selectedFile.absolutePath)
            } else {
                created.setDataSource(appContext, uri)
            }
            retriever = created
            return created
        } catch (error: Throwable) {
            runCatching { created.release() }
            throw error
        }
    }

    private fun fallbackFrameAt(slotUs: Long): Bitmap? {
        val frame = metadataRetriever().getFrameAtTime(slotUs, MediaMetadataRetriever.OPTION_CLOSEST)
            ?: return cachedFallbackFrame
        var working: Bitmap? = null
        try {
            val transformed = if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height, matrix, true)
            } else {
                frame
            }
            working = transformed
            if (transformed !== frame && !frame.isRecycled) frame.recycle()

            val ratio = min(
                1.0,
                maxEdge.toDouble() / max(transformed.width, transformed.height).toDouble()
            )
            val targetW = max(1, (transformed.width * ratio).roundToInt())
            val targetH = max(1, (transformed.height * ratio).roundToInt())
            val output = if (targetW != transformed.width || targetH != transformed.height) {
                Bitmap.createScaledBitmap(transformed, targetW, targetH, true)
            } else {
                transformed
            }
            working = output
            if (output !== transformed && !transformed.isRecycled) transformed.recycle()
            return output
        } catch (error: Throwable) {
            working?.let { if (!it.isRecycled) runCatching { it.recycle() } }
            if (working !== frame && !frame.isRecycled) runCatching { frame.recycle() }
            throw error
        }
    }

    private fun findDecoder(mime: String): MediaCodecInfo? {
        val infos = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            .filter {
                !it.isEncoder &&
                    (Build.VERSION.SDK_INT < 29 || !it.isAlias) &&
                    it.supportedTypes.any { type -> type.equals(mime, true) }
            }
            .sortedByDescending { runCatching { it.isHardwareAccelerated }.getOrDefault(false) }
        return infos.firstOrNull()
    }

    private fun releaseDecoder() {
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        decoder = null
        runCatching { decoderSurface?.release() }
        decoderSurface = null
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null
        val thread = frameThread
        runCatching { thread?.quitSafely() }
        if (thread != null && Thread.currentThread() !== thread) {
            runCatching { thread.join(500L) }
        }
        frameThread = null
        frameListenerHandler = null
        synchronized(frameLock) {
            frameGeneration += 1L
            frameAvailable = false
        }
        runCatching { extractor?.release() }
        extractor = null
    }

    @Synchronized
    fun releaseGl() {
        if (glReady || program != 0 || framebuffer != 0 || fboTexture != 0 || externalTexture != 0) {
            runCatching { if (program != 0) GLES30.glDeleteProgram(program) }
            runCatching { if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0) }
            runCatching { if (framebuffer != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0) }
            runCatching { if (fboTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(fboTexture), 0) }
            runCatching { if (externalTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(externalTexture), 0) }
        }
        program = 0
        vao = 0
        framebuffer = 0
        fboTexture = 0
        externalTexture = 0
        uTransformLoc = -1
        uRotationLoc = -1
        uToneMapTransferLoc = -1
        uToneMapStandardLoc = -1
        glReady = false
        cachedSlot = Long.MIN_VALUE
    }

    @Synchronized
    override fun close() {
        cachedFallbackFrame?.recycle()
        cachedFallbackFrame = null
        cachedFallbackSlot = Long.MIN_VALUE
        cachedSlot = Long.MIN_VALUE
        releaseDecoder()
        retriever?.let { runCatching { it.release() } }
        retriever = null
    }

    private fun link(vertex: String, fragment: String): Int {
        var vertexShader = 0
        var fragmentShader = 0
        var programId = 0
        try {
            vertexShader = compile(GLES30.GL_VERTEX_SHADER, vertex)
            fragmentShader = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
            programId = GLES30.glCreateProgram()
            check(programId != 0) { "Background OES shader program allocation failed." }
            GLES30.glAttachShader(programId, vertexShader)
            GLES30.glAttachShader(programId, fragmentShader)
            GLES30.glLinkProgram(programId)
            val status = IntArray(1)
            GLES30.glGetProgramiv(programId, GLES30.GL_LINK_STATUS, status, 0)
            val log = GLES30.glGetProgramInfoLog(programId)
            check(status[0] == GLES30.GL_TRUE) { "Background OES shader link xətası: $log" }
            return programId
        } catch (error: Throwable) {
            if (programId != 0) runCatching { GLES30.glDeleteProgram(programId) }
            throw error
        } finally {
            if (vertexShader != 0) runCatching { GLES30.glDeleteShader(vertexShader) }
            if (fragmentShader != 0) runCatching { GLES30.glDeleteShader(fragmentShader) }
        }
    }

    private fun compile(type: Int, source: String): Int {
        val shaderId = GLES30.glCreateShader(type)
        check(shaderId != 0) { "Background OES shader allocation failed." }
        try {
            GLES30.glShaderSource(shaderId, source)
            GLES30.glCompileShader(shaderId)
            val status = IntArray(1)
            GLES30.glGetShaderiv(shaderId, GLES30.GL_COMPILE_STATUS, status, 0)
            val log = GLES30.glGetShaderInfoLog(shaderId)
            check(status[0] == GLES30.GL_TRUE) {
                "Background OES shader compile xətası: $log"
            }
            return shaderId
        } catch (error: Throwable) {
            runCatching { GLES30.glDeleteShader(shaderId) }
            throw error
        }
    }

    private fun MediaFormat.getIntegerOrNull(key: String): Int? =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

    companion object {
        private const val VERTEX_SHADER = """#version 300 es
            precision highp float;
            out vec2 vUv;
            void main() {
                vec2 p[3] = vec2[3](vec2(-1.0,-1.0), vec2(3.0,-1.0), vec2(-1.0,3.0));
                gl_Position = vec4(p[gl_VertexID], 0.0, 1.0);
                vUv = p[gl_VertexID] * 0.5 + 0.5;
            }"""

        private val FRAGMENT_SHADER = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            uniform samplerExternalOES uVideo;
            uniform mat4 uTransform;
            uniform float uRotation;
            uniform int uToneMapTransfer;
            uniform int uToneMapStandard;
            in vec2 vUv;
            out vec4 outColor;

            float pqEotf(float value) {
                const float m1 = ${HdrToneMapping.PQ_M1};
                const float m2 = ${HdrToneMapping.PQ_M2};
                const float c1 = ${HdrToneMapping.PQ_C1};
                const float c2 = ${HdrToneMapping.PQ_C2};
                const float c3 = ${HdrToneMapping.PQ_C3};
                float p = pow(clamp(value, 0.0, 1.0), 1.0 / m2);
                return pow(max(p - c1, 0.0) / max(c2 - c3 * p, 1e-6), 1.0 / m1);
            }

            float hlgEotf(float value) {
                const float a = ${HdrToneMapping.HLG_A};
                const float b = ${HdrToneMapping.HLG_B};
                const float c = ${HdrToneMapping.HLG_C};
                float v = clamp(value, 0.0, 1.0);
                return v <= 0.5
                    ? (v * v) / 3.0
                    : (exp((v - c) / a) + b) / 12.0;
            }

            float hableCurve(float x) {
                const float A = 0.15;
                const float B = 0.50;
                const float C = 0.10;
                const float D = 0.20;
                const float E = 0.02;
                const float F = 0.30;
                return ((x * (A * x + C * B) + D * E) /
                    (x * (A * x + B) + D * F)) - E / F;
            }

            vec3 rec2020To709(vec3 value) {
                return vec3(
                    1.6605 * value.r - 0.5876 * value.g - 0.0728 * value.b,
                   -0.1246 * value.r + 1.1329 * value.g - 0.0083 * value.b,
                   -0.0182 * value.r - 0.1006 * value.g + 1.1187 * value.b
                );
            }

            vec3 linearToSrgb(vec3 value) {
                vec3 v = max(value, vec3(0.0));
                vec3 low = v * 12.92;
                vec3 high = 1.055 * pow(v, vec3(1.0 / 2.4)) - 0.055;
                return clamp(mix(low, high, step(vec3(0.0031308), v)), 0.0, 1.0);
            }

            vec3 toneMapHdr(vec3 encoded) {
                vec3 linear100Nit;
                if (uToneMapTransfer == 6) {
                    linear100Nit = vec3(
                        pqEotf(encoded.r), pqEotf(encoded.g), pqEotf(encoded.b)
                    ) * 100.0;
                } else {
                    linear100Nit = vec3(
                        hlgEotf(encoded.r), hlgEotf(encoded.g), hlgEotf(encoded.b)
                    );
                    vec3 hlgLumaWeights = uToneMapStandard == 6
                        ? vec3(${HdrToneMapping.REC2020_LUMA_R}, ${HdrToneMapping.REC2020_LUMA_G}, ${HdrToneMapping.REC2020_LUMA_B})
                        : vec3(${HdrToneMapping.REC709_LUMA_R}, ${HdrToneMapping.REC709_LUMA_G}, ${HdrToneMapping.REC709_LUMA_B});
                    float hlgLuma = dot(linear100Nit, hlgLumaWeights);
                    linear100Nit *= pow(max(hlgLuma, 1e-6), 0.2) * 10.0;
                }
                if (uToneMapStandard == 6) {
                    linear100Nit = rec2020To709(linear100Nit);
                    float luma709 = dot(linear100Nit, vec3(0.2126, 0.7152, 0.0722));
                    float minChannel = min(linear100Nit.r, min(linear100Nit.g, linear100Nit.b));
                    if (minChannel < 0.0) {
                        float desaturate = clamp(
                            luma709 / max(luma709 - minChannel, 1e-6), 0.0, 1.0
                        );
                        linear100Nit = mix(vec3(luma709), linear100Nit, desaturate);
                    }
                }
                linear100Nit = max(linear100Nit, vec3(0.0));
                float sourceLuma = dot(linear100Nit, vec3(0.2126, 0.7152, 0.0722));
                float whiteScale = max(hableCurve(11.2), 1e-5);
                float mappedLuma = clamp(hableCurve(sourceLuma) / whiteScale, 0.0, 1.0);
                vec3 mappedLinear = linear100Nit *
                    (mappedLuma / max(sourceLuma, 1e-5));
                float mappedLuma709 = dot(mappedLinear, vec3(0.2126, 0.7152, 0.0722));
                float mappedMaxChannel = max(
                    mappedLinear.r, max(mappedLinear.g, mappedLinear.b)
                );
                if (mappedMaxChannel > 1.0) {
                    float compress = clamp(
                        (1.0 - mappedLuma709) / max(mappedMaxChannel - mappedLuma709, 1e-6),
                        0.0, 1.0
                    );
                    mappedLinear = mix(vec3(mappedLuma709), mappedLinear, compress);
                }
                return linearToSrgb(mappedLinear);
            }

            void main() {
                vec2 uv = vUv;
                vec2 centered = uv - vec2(0.5);
                if (uRotation > 45.0 && uRotation < 135.0) {
                    uv = vec2(0.5) + vec2(-centered.y, centered.x);
                } else if (uRotation >= 135.0 && uRotation < 225.0) {
                    uv = vec2(0.5) - centered;
                } else if (uRotation >= 225.0 && uRotation < 315.0) {
                    uv = vec2(0.5) + vec2(centered.y, -centered.x);
                }
                uv = (uTransform * vec4(uv, 0.0, 1.0)).xy;
                vec4 sampleColor = texture(uVideo, uv);
                if (uToneMapTransfer == 6 || uToneMapTransfer == 7) {
                    sampleColor.rgb = toneMapHdr(sampleColor.rgb);
                }
                outColor = vec4(sampleColor.rgb, 1.0);
            }"""
    }
}