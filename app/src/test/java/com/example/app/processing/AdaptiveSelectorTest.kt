package com.example.app.processing

import org.junit.Assert.*
import org.junit.Test

class AdaptiveSelectorTest {
    private val selector = AdaptiveSelector()
    private fun signals(v: Double? = null, w: Double = 0.0, change: Double = 0.0, load: Double = 0.0) =
        SelectionInputs.fromTelemetry(v?.let { MotionTelemetry(it, w) }, change, load)

    @Test fun manualModeHonorsBothChoicesRegardlessOfTelemetryAndLoad() {
        for (type in TransformType.entries) for (interpolation in Interpolation.entries) {
            val decision = selector.select(signals(1.0, 0.8, 1.0, 1.0),
                SelectionSettings(SelectionMode.MANUAL, type, interpolation))
            assertEquals(type, decision.transform)
            assertEquals(interpolation, decision.interpolation)
            assertEquals("MANUAL", decision.reason)
        }
    }

    @Test fun motionNeverInventsPerspectiveOrAnAffineCorrection() {
        val low = selector.select(signals(0.1))
        val fast = selector.select(signals(1.0, 0.8, 1.0, 1.0))
        assertEquals(GeometryRequirement.NONE, low.geometry)
        assertEquals(GeometryRequirement.NONE, fast.geometry)
        assertEquals(TransformType.AFFINE, fast.transform)
        assertEquals(Interpolation.BILINEAR, low.interpolation)
        assertEquals(Interpolation.NEAREST, fast.interpolation)
    }

    @Test fun explicitRequirementChoosesRequestedGeometryWithoutLoadDowngrade() {
        val required = SelectionSettings(automaticGeometry = GeometryRequirement.PERSPECTIVE)
        assertEquals(TransformType.PERSPECTIVE, selector.select(signals(1.0, load = 1.0), required).transform)
        assertEquals(Interpolation.NEAREST, selector.select(signals(1.0, load = 1.0), required).interpolation)
        assertEquals(TransformType.AFFINE, selector.select(signals(),
            required.copy(automaticGeometry = GeometryRequirement.AFFINE)).transform)
    }

    @Test(expected = IllegalArgumentException::class)
    fun requiredHomographyCannotBeSilentlyReplaced() {
        selector.select(signals().copy(perspectiveAvailable = false),
            SelectionSettings(automaticGeometry = GeometryRequirement.PERSPECTIVE))
    }

    @Test fun linearAndAngularTelemetryUseFixedReferencesAndCap() {
        val t = MotionTelemetry(-0.5, -0.4)
        assertEquals(0.5, t.normalizedLinear, 1e-9)
        assertEquals(0.5, t.normalizedAngular, 1e-9)
        assertEquals(1.0, MotionTelemetry(5.0, 4.0).normalizedLinear, 0.0)
        assertEquals(1.0, MotionTelemetry(5.0, 4.0).normalizedAngular, 0.0)
        val moving = selector.select(signals(0.0, 0.8),
            SelectionSettings(automaticMaxInterpolation = Interpolation.LANCZOS4))
        assertEquals(1.0, moving.pressure, 1e-9)
        assertEquals(Interpolation.NEAREST, moving.interpolation)
    }

    @Test fun unavailableTelemetryUsesFrameChangeAndLoadWithoutInventedSpeed() {
        val input = signals(change = 0.2, load = 0.9)
        val decision = selector.select(input)
        assertNull(input.robotSpeed)
        assertNull(input.angularSpeed)
        assertEquals(TelemetrySource.UNAVAILABLE, input.telemetrySource)
        assertEquals(Interpolation.NEAREST, decision.interpolation)
        assertEquals("PRESSURE_CRITICAL", decision.reason)
    }

    @Test fun hysteresisPreventsRapidRecoveryNearThreshold() {
        val high = selector.select(signals(load = 0.91))
        val held = selector.select(signals(load = 0.89), previous = high)
        assertEquals(Interpolation.NEAREST, held.interpolation)
        assertEquals("HYSTERESIS", held.reason)
        assertEquals(Interpolation.BILINEAR, selector.select(signals(load = 0.84), previous = high).interpolation)
    }

    @Test fun qualityCapIsExplicitAndHigherModesRemainAvailable() {
        val capped = selector.select(signals())
        assertEquals(Interpolation.BILINEAR, capped.interpolation)
        assertEquals("QUALITY_CAP", capped.reason)
        val uncapped = selector.select(signals(), SelectionSettings(automaticMaxInterpolation = Interpolation.LANCZOS4))
        assertEquals(Interpolation.LANCZOS4, uncapped.interpolation)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonfiniteTelemetry() { MotionTelemetry(Double.NaN, 0.0) }
}
