package com.nova.html2mp4

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

/** Pure HDR transfer helpers shared by decoder negotiation and regression tests. */
internal object HdrToneMapping {
    const val TRANSFER_PQ = 6
    const val TRANSFER_HLG = 7
    const val TRANSFER_SDR = 3

    const val REC709_LUMA_R = 0.2126
    const val REC709_LUMA_G = 0.7152
    const val REC709_LUMA_B = 0.0722
    const val REC2020_LUMA_R = 0.2627
    const val REC2020_LUMA_G = 0.6780
    const val REC2020_LUMA_B = 0.0593

    const val PQ_M1 = 2610.0 / 16384.0
    const val PQ_M2 = 2523.0 / 32.0
    const val PQ_C1 = 3424.0 / 4096.0
    const val PQ_C2 = 2413.0 / 128.0
    const val PQ_C3 = 2392.0 / 128.0
    const val HLG_A = 0.17883277
    const val HLG_B = 0.28466892
    const val HLG_C = 0.55991073

    fun isHdrTransfer(transfer: Int?): Boolean =
        transfer == TRANSFER_PQ || transfer == TRANSFER_HLG

    fun shouldRequestSdr(apiLevel: Int, sourceTransfer: Int?): Boolean =
        apiLevel >= 31 && isHdrTransfer(sourceTransfer)

    fun resolveOutputTransfer(
        sourceTransfer: Int?,
        reportedOutputTransfer: Int?
    ): Int? {
        // Only an explicit output COLOR_TRANSFER value is authoritative. An echoed
        // KEY_COLOR_TRANSFER_REQUEST is not proof that the decoder converted the pixels.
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
        val m1 = PQ_M1
        val m2 = PQ_M2
        val c1 = PQ_C1
        val c2 = PQ_C2
        val c3 = PQ_C3
        val p = encoded.coerceIn(0.0, 1.0).pow(1.0 / m2)
        val ratio = max(p - c1, 0.0) / max(c2 - c3 * p, 1e-12)
        return ratio.pow(1.0 / m1) * 10_000.0
    }

    fun hlgOotfLuminanceNits(sceneLinearLuminance: Double): Double =
        sceneLinearLuminance.coerceAtLeast(0.0).pow(1.2) * 1_000.0

    /**
     * BT.2100 HLG OOTF: apply the display-system gamma to scene RGB using
     * the weighted scene luminance (Rec.2020 for BT.2020, Rec.709 otherwise).
     * The result is expressed in nits and matches the GLES shader's
     * vec3 *= pow(hlgLuma, 0.2) * 10.0 when shader units are 100 nits.
     */
    fun hlgOotfRgbNits(
        redSceneLinear: Double,
        greenSceneLinear: Double,
        blueSceneLinear: Double,
        colorStandard: Int
    ): DoubleArray {
        val red = max(0.0, redSceneLinear)
        val green = max(0.0, greenSceneLinear)
        val blue = max(0.0, blueSceneLinear)
        val rec2020 = colorStandard == 6
        val luma = red * (if (rec2020) REC2020_LUMA_R else REC709_LUMA_R) +
            green * (if (rec2020) REC2020_LUMA_G else REC709_LUMA_G) +
            blue * (if (rec2020) REC2020_LUMA_B else REC709_LUMA_B)
        val gainNits = luma.coerceAtLeast(0.0).pow(0.2) * 1_000.0
        return doubleArrayOf(red * gainNits, green * gainNits, blue * gainNits)
    }

    fun hlgEotfNits(encoded: Double): Double {
        val a = HLG_A
        val b = HLG_B
        val c = HLG_C
        val v = encoded.coerceIn(0.0, 1.0)
        val sceneLinear = if (v <= 0.5) v * v / 3.0 else (exp((v - c) / a) + b) / 12.0
        return hlgOotfRgbNits(
            sceneLinear, sceneLinear, sceneLinear, colorStandard = 6
        )[0]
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
        val sourceLuma = rgb[0] * REC709_LUMA_R + rgb[1] * REC709_LUMA_G + rgb[2] * REC709_LUMA_B
        if (sourceLuma <= 1e-5) return doubleArrayOf(0.0, 0.0, 0.0)
        val mappedLuma = mapNitsToSdrLinear(sourceLuma)
        val scale = mappedLuma / sourceLuma
        val mapped = DoubleArray(3) { rgb[it] * scale }
        val mappedLuma709 = mapped[0] * REC709_LUMA_R + mapped[1] * REC709_LUMA_G + mapped[2] * REC709_LUMA_B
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
