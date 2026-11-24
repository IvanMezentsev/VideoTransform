package com.example.app.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** World-map pixels, radians, x right, y down; positive theta clockwise on screen. */
data class RobotPose(val x: Double, val y: Double, val theta: Double)
data class SimulatorTruth(
    val frameId: Long, val timestampSeconds: Double, val pose: RobotPose,
    val speedMetersPerSecond: Double, val angularSpeedRadiansPerSecond: Double, val lighting: Double,
    /** Evaluation only; never used to select a transform. */
    val distortionType: String? = null,
    /** Distorted-to-original mapping, for evaluation only. */
    val correctionMatrix: List<Double>? = null
)
data class LocalizationResult(
    val status: LocalizationStatus,
    val pose: RobotPose? = null,
    val matches: Int = 0,
    val inliers: Int = 0,
    val durationMs: Double = 0.0
)
enum class LocalizationStatus { SUCCESS, NO_FEATURES, INSUFFICIENT_MATCHES, UNRELIABLE, UNAVAILABLE }
data class PoseEvaluation(
    val truth: SimulatorTruth?,
    val localization: LocalizationResult,
    val positionErrorPx: Double?,
    val positionErrorM: Double?,
    val angleErrorDegrees: Double?
) {
    companion object {
        fun calculate(truth: SimulatorTruth?, result: LocalizationResult, metersPerPixel: Double): PoseEvaluation {
            val pose = result.pose
            val distance = if (truth != null && pose != null)
                hypot(pose.x - truth.pose.x, pose.y - truth.pose.y) else null
            val angle = if (truth != null && pose != null) {
                val delta = pose.theta - truth.pose.theta
                abs(atan2(sin(delta), cos(delta))) * 180.0 / PI
            } else null
            return PoseEvaluation(truth, result, distance, distance?.times(metersPerPixel), angle)
        }
    }
}
