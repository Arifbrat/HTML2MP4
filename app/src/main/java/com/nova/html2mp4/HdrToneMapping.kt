package com.nova.html2mp4

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

/** Pure HDR transfer helpers shared by decoder negotiation and regression tests. */
internal object HdrToneMapping {
    const val TRANSFER_PQ = 6
    const val TRANSFER_HLG = 7
    const val TRANSFER_SDR = 3

    fun isHdrTransfer(transfer: Int?): Boolean =
        transfer == TRANSFER_PQ || transfer == TRANSFER_HLG

    fun shouldRequestSdr(apiLevel: Int, sourceTransfer: Int?): Boolean =
        apiLevel >= 31 && isHdrTransfer(sourceTransfer)

    fun resolveOutputTransfer(
        sourceTransfer: Int?,
        reportedOutputTransfer: Int?,
        inputTransferRequest: Int?
    ): Int? {
        // A request echoed by outputFormat does not prove the decoder really converted
        // its pixels. Only an explicit output COLOR_TRANSFER=SDR is authoritative.
        return reportedOutputTransfer ?: sourceTransfer
    }

    fun shouldToneMap(
        sourceTransfer: Int?,
        outputTransfer: Int?,
        sdrRequestApplied: Boolean
    ): Boolean {
        if (!isHdrTransfer(sourceTransfer)) return false
        if (outputTransfer == TRANSFER_SDR) return false
        if (isHdrTransfer(outputTransfer)) return true
        return !sdrRequestApplied
    }

    fun pqEotfNits(encoded: Double): Double {
        val m1 = 2610.0 / 16384.0
        val m2 = 2523.0 / 32.0
        val c1 = 3424.0 / 4096.0
        val c2 = 2413.0 / 128.0
        val c3 = 2392.0 / 128.0
        val p = encoded.coerceIn(0.0, 1.0).pow(1.0 / m2)
        val ratio = max(p - c1, 0.0) / max(c2 - c3 * p, 1e-12)
        return ratio.pow(1.0 / m1) * 10_000.0
    }

    fun hlgEotfNits(encoded: Double): Double {
        val a = 0.17883277
        val b = 0.28466892
        val c = 0.55991073
        val v = encoded.coerceIn(0.0, 1.0)
        val sceneLinear = if (v <= 0.5) v * v / 3.0 else (exp((v - c) / a) + b) / 12.0
        return sceneLinear.pow(1.2) * 1_000.0
    }

    private fun hable(x: Double): Double {
        val a = 0.15
        val b = 0.50
        val c = 0.10
        val d = 0.20
        val e = 0.02
        val f = 0.30
        return (x * (a * x + c * b) + d * e) / (x * (a * x + b) + d * f) - e / f
    }

    fun mapNitsToSdrLinear(nits: Double): Double {
        val normalized = hable(max(0.0, nits) / 100.0) / hable(11.2)
        return normalized.coerceIn(0.0, 1.0)
    }

    /** Hable luminance mapping and post-map Rec.709 gamut compression. */
    fun mapRgbNitsToSdrLinear(redNits: Double, greenNits: Double, blueNits: Double): DoubleArray {
        val rgb = doubleArrayOf(max(0.0, redNits), max(0.0, greenNits), max(0.0, blueNits))
        val sourceLuma = rgb[0] * 0.2126 + rgb[1] * 0.7152 + rgb[2] * 0.0722
        if (sourceLuma <= 1e-5) return doubleArrayOf(0.0, 0.0, 0.0)
        val mappedLuma = mapNitsToSdrLinear(sourceLuma)
        val scale = mappedLuma / sourceLuma
        val mapped = DoubleArray(3) { rgb[it] * scale }
        val mappedLuma709 = mapped[0] * 0.2126 + mapped[1] * 0.7152 + mapped[2] * 0.0722
        val maxChannel = max(mapped[0], max(mapped[1], mapped[2]))
        if (maxChannel > 1.0) {
            val compress = ((1.0 - mappedLuma709) / max(maxChannel - mappedLuma709, 1e-6))
                .coerceIn(0.0, 1.0)
            for (index in mapped.indices) {
                mapped[index] = mappedLuma709 + (mapped[index] - mappedLuma709) * compress
            }
        }
        return DoubleArray(3) { mapped[it].coerceIn(0.0, 1.0) }
    }
}
