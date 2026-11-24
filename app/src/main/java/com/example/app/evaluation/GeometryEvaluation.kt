package com.example.app.evaluation

import kotlin.math.abs
import kotlin.math.sqrt

/** Error relative to simulator correction on a 5x5 sampling grid, in pixels. */
data class GeometryEvaluation(val rmsePx: Double, val samples: Int)

object GeometryEvaluator {
    fun evaluate(expected: List<Double>, applied: List<Double>, width: Int, height: Int): GeometryEvaluation? {
        if (expected.size != 9 || applied.size != 9 || width < 2 || height < 2 ||
            (expected + applied).any { !it.isFinite() }) return null
        fun project(m: List<Double>, x: Double, y: Double): Pair<Double, Double>? {
            val d = m[6] * x + m[7] * y + m[8]
            if (!d.isFinite() || abs(d) < 1e-9) return null
            val u = (m[0] * x + m[1] * y + m[2]) / d
            val v = (m[3] * x + m[4] * y + m[5]) / d
            return if (u.isFinite() && v.isFinite()) u to v else null
        }
        var sum = 0.0
        var count = 0
        for (iy in 0..4) for (ix in 0..4) {
            val x = (width - 1) * ix / 4.0
            val y = (height - 1) * iy / 4.0
            val gt = project(expected, x, y) ?: continue
            if (gt.first !in 0.0..(width - 1.0) || gt.second !in 0.0..(height - 1.0)) continue
            val actual = project(applied, x, y) ?: continue
            val dx = gt.first - actual.first
            val dy = gt.second - actual.second
            sum += dx * dx + dy * dy
            count++
        }
        return if (count == 0) null else GeometryEvaluation(sqrt(sum / count), count)
    }
}
