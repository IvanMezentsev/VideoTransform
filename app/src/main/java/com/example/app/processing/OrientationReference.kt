package com.example.app.processing

/** VISUAL preserves the observed image orientation; the other modes require simulator data. */
enum class OrientationMode { VISUAL, IDEAL_GROUND_TRUTH, INTEGRATED_ANGULAR_VELOCITY }

/**
 * Simulator timestamps denote the end of each interval, and w is constant over that
 * interval. This estimator does not receive per-frame theta in integrated mode.
 */
class AngularVelocityIntegrator(initialTheta: Double, initialTimestampSeconds: Double = 0.0) {
    private var theta = initialTheta
    private var timestamp = initialTimestampSeconds
    private var nextFrame = 0L

    init { require(theta.isFinite() && timestamp.isFinite()) }

    fun advance(frameId: Long, timestampSeconds: Double, angularVelocity: Double): Double {
        require(frameId == nextFrame) { "Orientation telemetry frames must be consecutive" }
        require(timestampSeconds.isFinite() && angularVelocity.isFinite() && timestampSeconds > timestamp) {
            "Invalid orientation telemetry timestamp or angular velocity"
        }
        theta += angularVelocity * (timestampSeconds - timestamp)
        require(theta.isFinite())
        timestamp = timestampSeconds
        nextFrame++
        return theta
    }
}
