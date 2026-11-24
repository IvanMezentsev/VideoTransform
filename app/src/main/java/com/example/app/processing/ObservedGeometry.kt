package com.example.app.processing

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Frame-to-map homography decomposed relative to an orthographic, unit-scale camera.
 * Image centre is preserved; an optional independent heading allows rotation correction.
 * Without an independent heading, camera rotation cannot be distinguished from image
 * rotation. Translation remains ambiguous. This is an experimental residual estimate.
 */
data class ObservedGeometry(
    val geometry: GeometryRequirement,
    val matrix: List<Double>,
    val affineDeviationPx: Double,
    val perspectiveDeviationPx: Double
)

object ObservedGeometryEstimator {
    fun estimate(h: List<Double>, width: Int, height: Int, referenceTheta: Double? = null): ObservedGeometry? {
        if (referenceTheta != null && !referenceTheta.isFinite()) return null
        if (h.size != 9 || h.any { !it.isFinite() } || width < 2 || height < 2) return null
        val cx = (width - 1) / 2.0
        val cy = (height - 1) / 2.0
        fun map(x: Double, y: Double): Pair<Double, Double>? {
            val w = h[6] * x + h[7] * y + h[8]
            if (!w.isFinite() || abs(w) < 1e-8) return null
            val u = (h[0] * x + h[1] * y + h[2]) / w
            val v = (h[3] * x + h[4] * y + h[5]) / w
            return if (u.isFinite() && v.isFinite()) u to v else null
        }
        val center = map(cx, cy) ?: return null
        val axis = map(cx + 1.0, cy) ?: return null
        val theta = referenceTheta ?: atan2(axis.second - center.second, axis.first - center.first)
        val c = cos(theta)
        val s = sin(theta)
        // Preserve the observed center; orientation may come from an explicit independent reference.
        val tx = cx - c * center.first - s * center.second
        val ty = cy + s * center.first - c * center.second
        val a = doubleArrayOf(c, s, tx, -s, c, ty, 0.0, 0.0, 1.0)
        val raw = DoubleArray(9) { index ->
            val row = index / 3
            val col = index % 3
            (0..2).sumOf { k -> a[row * 3 + k] * h[k * 3 + col] }
        }
        val norm = raw[8]
        if (!norm.isFinite() || abs(norm) < 1e-8) return null
        val m = raw.map { it / norm }
        // The denominator is linear, so equal nonzero signs at all corners keep
        // the entire frame on one side of the projective horizon.
        val denominators = listOf(0.0 to 0.0, (width - 1.0) to 0.0,
            0.0 to (height - 1.0), (width - 1.0) to (height - 1.0))
            .map { (x, y) -> m[6] * x + m[7] * y + m[8] }
        if (denominators.any { !it.isFinite() || it <= 1e-6 }) return null
        fun project(x: Double, y: Double): Pair<Double, Double>? {
            val w = m[6] * x + m[7] * y + m[8]
            if (!w.isFinite() || abs(w) < 1e-6) return null
            val px = (m[0] * x + m[1] * y + m[2]) / w
            val py = (m[3] * x + m[4] * y + m[5]) / w
            return if (px.isFinite() && py.isFinite()) px to py else null
        }
        val pc = project(cx, cy) ?: return null
        val px = project(cx + 1.0, cy) ?: return null
        val py = project(cx, cy + 1.0) ?: return null
        val ax = px.first - pc.first
        val ay = px.second - pc.second
        val bx = py.first - pc.first
        val by = py.second - pc.second
        if (ax * by - ay * bx <= 0.0) return null
        val affine = listOf(ax, bx, pc.first - ax * cx - bx * cy,
            ay, by, pc.second - ay * cx - by * cy, 0.0, 0.0, 1.0)
        var affineDeviation = 0.0
        var perspectiveDeviation = 0.0
        for ((x, y) in listOf(0.0 to 0.0, (width - 1.0) to 0.0,
            0.0 to (height - 1.0), (width - 1.0) to (height - 1.0))) {
            val q = project(x, y) ?: return null
            val fx = affine[0] * x + affine[1] * y + affine[2]
            val fy = affine[3] * x + affine[4] * y + affine[5]
            affineDeviation = maxOf(affineDeviation, hypot(fx - x, fy - y))
            perspectiveDeviation = maxOf(perspectiveDeviation, hypot(q.first - fx, q.second - fy))
        }
        // Guard against pathological RANSAC mappings and extreme extrapolation.
        if (maxOf(affineDeviation, perspectiveDeviation) > maxOf(width, height) * 0.6) return null
        val kind = when {
            perspectiveDeviation > 4.0 -> GeometryRequirement.PERSPECTIVE
            affineDeviation > 4.0 -> GeometryRequirement.AFFINE
            else -> GeometryRequirement.NONE
        }
        return ObservedGeometry(kind, if (kind == GeometryRequirement.AFFINE) affine else m,
            affineDeviation, perspectiveDeviation)
    }
}
