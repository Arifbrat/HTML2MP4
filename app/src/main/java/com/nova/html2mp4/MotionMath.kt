package com.nova.html2mp4

internal object MotionMath {
    private fun normalize(start: Double, end: Double, value: Double): Double {
        if (!start.isFinite() || !end.isFinite() || !value.isFinite() || start == end) {
            return if (value >= end) 1.0 else 0.0
        }
        return ((value - start) / (end - start)).coerceIn(0.0, 1.0)
    }

    fun lerp(start: Double, end: Double, progress: Double): Double =
        start + (end - start) * progress.coerceIn(0.0, 1.0)

    fun smoothStep(start: Double, end: Double, value: Double): Double {
        val x = normalize(start, end, value)
        return x * x * (3.0 - 2.0 * x)
    }

    fun smootherStep(start: Double, end: Double, value: Double): Double {
        val x = normalize(start, end, value)
        return x * x * x * (x * (x * 6.0 - 15.0) + 10.0)
    }

    fun cubicBezier(
        progress: Double,
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double
    ): Float = ExactTimeline.cubicBezier(
        progress.coerceIn(0.0, 1.0), x1, y1, x2, y2
    ).toFloat()
}
