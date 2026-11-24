package com.example.app.processing

import kotlin.math.abs
import kotlin.math.max

enum class SelectionMode { MANUAL, AUTOMATIC }
/** Explicit correction request; no geometric distortion is inferred from speed. */
enum class GeometryRequirement { NONE, AFFINE, PERSPECTIVE }
enum class TelemetrySource { SIMULATOR, UNAVAILABLE }

data class SelectionSettings(
    val mode: SelectionMode = SelectionMode.AUTOMATIC,
    val manualTransform: TransformType = TransformType.AFFINE,
    val manualInterpolation: Interpolation = Interpolation.BILINEAR,
    val automaticMaxInterpolation: Interpolation = Interpolation.BILINEAR,
    val automaticGeometry: GeometryRequirement = GeometryRequirement.NONE
)

/** Raw simulator controls, independently normalized using fixed experiment-wide reference values. */
data class MotionTelemetry(val linearMetersPerSecond: Double, val angularRadiansPerSecond: Double) {
    init { require(linearMetersPerSecond.isFinite() && angularRadiansPerSecond.isFinite()) }
    val normalizedLinear: Double get() = (abs(linearMetersPerSecond) / LINEAR_REFERENCE_M_S).coerceIn(0.0, 1.0)
    val normalizedAngular: Double get() = (abs(angularRadiansPerSecond) / ANGULAR_REFERENCE_RAD_S).coerceIn(0.0, 1.0)
    companion object {
        const val LINEAR_REFERENCE_M_S = 1.0
        const val ANGULAR_REFERENCE_RAD_S = 0.8
    }
}

/** Motion is nullable: unavailable telemetry is distinct from a measured zero. */
data class SelectionInputs(
    val robotSpeed: Double?,
    val frameChange: Double,
    val systemLoad: Double,
    val angularSpeed: Double? = null,
    val telemetry: MotionTelemetry? = null,
    val affineAvailable: Boolean = true,
    val perspectiveAvailable: Boolean = true,
    /** Null when visual geometry cannot be estimated reliably. */
    val observedGeometry: ObservedGeometry? = null
) {
    init {
        require(listOfNotNull(robotSpeed, angularSpeed, frameChange, systemLoad)
            .all { it.isFinite() && it in 0.0..1.0 })
        require((telemetry == null && robotSpeed == null && angularSpeed == null) ||
            (telemetry != null && robotSpeed == telemetry.normalizedLinear &&
                angularSpeed == telemetry.normalizedAngular)) {
            "Normalized telemetry must match its raw values"
        }
    }
    val telemetrySource: TelemetrySource get() =
        if (telemetry != null) TelemetrySource.SIMULATOR else TelemetrySource.UNAVAILABLE

    companion object {
        fun fromTelemetry(telemetry: MotionTelemetry?, frameChange: Double, systemLoad: Double) =
            SelectionInputs(telemetry?.normalizedLinear, frameChange, systemLoad,
                telemetry?.normalizedAngular, telemetry)
    }
}

data class ProcessingDecision(
    val transform: TransformType,
    val interpolation: Interpolation,
    val reason: String,
    val mode: SelectionMode,
    val geometry: GeometryRequirement,
    val inputs: SelectionInputs,
    val motion: Double,
    val pressure: Double,
    val qualityCap: Interpolation
)

/** Uncalibrated research heuristic, not a physical distortion detector. */
class AdaptiveSelector {
    fun select(inputs: SelectionInputs, settings: SelectionSettings = SelectionSettings(),
        previous: ProcessingDecision? = null): ProcessingDecision {
        val motion = max(inputs.frameChange, max(inputs.robotSpeed ?: 0.0, inputs.angularSpeed ?: 0.0))
        val pressure = max(inputs.systemLoad, motion)
        if (settings.mode == SelectionMode.MANUAL) {
            require(if (settings.manualTransform == TransformType.AFFINE) inputs.affineAvailable else inputs.perspectiveAvailable) {
                "Manual transform matrix is unavailable"
            }
            return ProcessingDecision(settings.manualTransform, settings.manualInterpolation, "MANUAL",
                settings.mode, if (settings.manualTransform == TransformType.AFFINE)
                    GeometryRequirement.AFFINE else GeometryRequirement.PERSPECTIVE,
                inputs, motion, pressure, settings.automaticMaxInterpolation)
        }
        val type = when (settings.automaticGeometry) {
            GeometryRequirement.NONE -> TransformType.AFFINE
            GeometryRequirement.AFFINE -> {
                require(inputs.affineAvailable) { "Affine matrix is unavailable" }
                TransformType.AFFINE
            }
            GeometryRequirement.PERSPECTIVE -> {
                require(inputs.perspectiveAvailable) { "Perspective correction requires a homography" }
                TransformType.PERSPECTIVE
            }
        }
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
        val held = previous != null && candidate.ordinal > previous.interpolation.ordinal &&
            pressure >= recoveryThreshold
        val hysteresisChoice = if (held) previous!!.interpolation else candidate
        val capped = hysteresisChoice.ordinal > settings.automaticMaxInterpolation.ordinal
        val selected = if (capped) settings.automaticMaxInterpolation else hysteresisChoice
        val reason = when {
            held -> "HYSTERESIS"
            capped -> "QUALITY_CAP"
            pressure >= 0.90 -> "PRESSURE_CRITICAL"
            pressure >= 0.70 -> "PRESSURE_HIGH"
            pressure >= 0.40 -> "PRESSURE_MEDIUM"
            else -> "PRESSURE_LOW"
        }
        return ProcessingDecision(type, selected, reason, settings.mode, settings.automaticGeometry,
            inputs, motion, pressure, settings.automaticMaxInterpolation)
    }
}
