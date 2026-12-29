package com.nova.html2mp4

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Deterministic, bounded-size frame sampler for optional video backgrounds.
 * The sampler seeks by the export timeline rather than following wall-clock playback.
 * MediaMetadataRetriever is used as the device-compatibility fallback for codecs that
 * refuse parallel decode/encode sessions (notably some MediaTek codec combinations).
 */
class BgVideoFrameReader(
    context: Context,
    uri: Uri,
    private val maxEdge: Int = 384
) : AutoCloseable {
    private val retriever = MediaMetadataRetriever()
    private val appContext = context.applicationContext
    val durationSec: Double
    private val rotation: Int
    private var cachedFrame: Bitmap? = null
    private var cachedTimeSec = Double.NaN

    init {
        retriever.setDataSource(appContext, uri)
        durationSec = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toDoubleOrNull()?.div(1000.0) ?: 0.0
        rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            ?.toIntOrNull()?.let { ((it % 360) + 360) % 360 } ?: 0
    }

    @Synchronized
    fun frameAt(sequenceTimeSec: Double): Bitmap? {
        if (durationSec <= 0.0) return null
        val loopTime = ((sequenceTimeSec % durationSec) + durationSec) % durationSec
        val frameSlot = kotlin.math.floor(loopTime * 30.0) / 30.0
        if (cachedFrame != null && cachedTimeSec == frameSlot) return cachedFrame
        val extracted = retriever.getFrameAtTime(
            (frameSlot * 1_000_000.0).toLong(),
            MediaMetadataRetriever.OPTION_CLOSEST
        ) ?: return cachedFrame
        val rotated = if (rotation != 0) {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(extracted, 0, 0, extracted.width, extracted.height, matrix, true)
                .also { if (it !== extracted) extracted.recycle() }
        } else extracted
        val ratio = minOf(1.0, maxEdge.toDouble() / max(rotated.width, rotated.height).toDouble())
        val targetW = max(1, (rotated.width * ratio).roundToInt())
        val targetH = max(1, (rotated.height * ratio).roundToInt())
        val scaled = if (targetW != rotated.width || targetH != rotated.height) {
            Bitmap.createScaledBitmap(rotated, targetW, targetH, true).also { if (it !== rotated) rotated.recycle() }
        } else rotated
        cachedFrame?.recycle()
        cachedFrame = scaled
        cachedTimeSec = frameSlot
        return cachedFrame
    }

    override fun close() {
        synchronized(this) {
            cachedFrame?.recycle()
            cachedFrame = null
            runCatching { retriever.release() }
        }
    }
}
