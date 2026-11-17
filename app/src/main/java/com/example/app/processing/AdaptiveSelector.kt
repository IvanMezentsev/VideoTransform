package com.example.app.processing

import kotlin.math.max

enum class SelectionMode { MANUAL, AUTOMATIC }

data class SelectionSettings(
    val mode: SelectionMode = SelectionMode.AUTOMATIC,
    val manualTransform: TransformType = TransformType.AFFINE,
    val manualInterpolation: Interpolation = Interpolation.BILINEAR,
    val automaticMaxInterpolation: Interpolation = Interpolation.BILINEAR
)

/** Caller supplies measured, normalized values in [0,1], not raw m/s or CPU percentages. */
data class SelectionInputs(
    val robotSpeed: Double,
    val frameChange: Double,
    val systemLoad: Double,
    val perspectiveRequired: Boolean = false,
    val affineAvailable: Boolean = true,
    val perspectiveAvailable: Boolean = true
) {
    init {
        require(listOf(robotSpeed, frameChange, systemLoad).all { it.isFinite() && it in 0.0..1.0 })
    }
}

data class ProcessingDecision(
    val transform: TransformType,
    val interpolation: Interpolation,
    val reason: String
)

/** Initial research heuristic: thresholds must be calibrated against the S1–S6 datasets. */
class AdaptiveSelector {
    fun select(
        inputs: SelectionInputs,
        settings: SelectionSettings = SelectionSettings(),
        previous: ProcessingDecision? = null
    ): ProcessingDecision {
        require(inputs.affineAvailable || inputs.perspectiveAvailable) { "No transform matrix available" }
        fun available(type: TransformType) = when (type) {
            TransformType.AFFINE -> inputs.affineAvailable
            TransformType.PERSPECTIVE -> inputs.perspectiveAvailable
        }
        if (settings.mode == SelectionMode.MANUAL) {
            require(available(settings.manualTransform)) { "Manual transform matrix is unavailable" }
            return ProcessingDecision(settings.manualTransform, settings.manualInterpolation, "Manual selection")
        }
        require(!inputs.perspectiveRequired || inputs.perspectiveAvailable) {
            "Perspective correction requires a homography"
        }
        val motion = max(inputs.robotSpeed, inputs.frameChange)
        val preferPerspective = inputs.perspectiveRequired ||
            motion >= if (previous?.transform == TransformType.PERSPECTIVE) 0.45 else 0.60
        val type = when {
            preferPerspective && inputs.perspectiveAvailable -> TransformType.PERSPECTIVE
            inputs.affineAvailable -> TransformType.AFFINE
            else -> TransformType.PERSPECTIVE
        }
        // Geometry is preserved under load. Only sampling quality is reduced.
        val pressure = max(inputs.systemLoad, motion * 0.8)
        val candidate = when {
            pressure >= 0.90 -> Interpolation.NEAREST
            pressure >= 0.70 -> Interpolation.BILINEAR
            pressure >= 0.40 -> Interpolation.BICUBIC
            else -> Interpolation.LANCZOS4
        }
        val recoveryThreshold = when (previous?.interpolation) {
            Interpolation.NEAREST -> 0.85
            Interpolation.BILINEAR -> 0.65
            Interpolation.BICUBIC -> 0.35
            else -> 0.0
        }
        val interpolation = if (previous != null &&
            candidate.ordinal > previous.interpolation.ordinal && pressure >= recoveryThreshold) {
            previous.interpolation
        } else candidate
        val limited = if (interpolation.ordinal > settings.automaticMaxInterpolation.ordinal)
            settings.automaticMaxInterpolation else interpolation
        return ProcessingDecision(type, limited, "Automatic: motion=$motion, pressure=$pressure; cap=${settings.automaticMaxInterpolation}")
    }
}
