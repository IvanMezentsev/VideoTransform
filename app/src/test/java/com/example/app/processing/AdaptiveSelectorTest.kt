package com.example.app.processing

import org.junit.Assert.*
import org.junit.Test

class AdaptiveSelectorTest {
    private val selector = AdaptiveSelector()
    private fun inputs(load: Double = 0.0, motion: Double = 0.0) =
        SelectionInputs(motion, motion, load)

    @Test fun manualSupportsEveryCombination() {
        for (type in TransformType.entries) for (interpolation in Interpolation.entries) {
            val decision = selector.select(inputs(1.0, 1.0),
                SelectionSettings(SelectionMode.MANUAL, type, interpolation))
            assertEquals(type, decision.transform)
            assertEquals(interpolation, decision.interpolation)
        }
    }

    @Test fun pressureSelectsAllFourInterpolations() {
        listOf(0.0 to Interpolation.LANCZOS4, 0.4 to Interpolation.BICUBIC,
            0.7 to Interpolation.BILINEAR, 0.9 to Interpolation.NEAREST).forEach { (load, expected) ->
            assertEquals(expected, selector.select(inputs(load), SelectionSettings(automaticMaxInterpolation = Interpolation.LANCZOS4)).interpolation)
        }
    }

    @Test fun realtimeDefaultCapsQualityButKeepsNearestUnderPressure() {
        assertEquals(Interpolation.BILINEAR, selector.select(inputs()).interpolation)
        assertEquals(Interpolation.NEAREST, selector.select(inputs(1.0)).interpolation)
    }

    @Test fun motionChoosesPerspectiveAndUsesHysteresis() {
        val high = selector.select(inputs(motion = 0.7))
        assertEquals(TransformType.PERSPECTIVE, high.transform)
        val middle = selector.select(inputs(motion = 0.5), previous = high)
        assertEquals(TransformType.PERSPECTIVE, middle.transform)
        assertEquals(TransformType.AFFINE, selector.select(inputs(motion = 0.3), previous = middle).transform)
    }

    @Test fun interpolationDoesNotOscillateNearThreshold() {
        val high = selector.select(inputs(0.91))
        assertEquals(Interpolation.NEAREST, selector.select(inputs(0.89), previous = high).interpolation)
        assertEquals(Interpolation.BILINEAR, selector.select(inputs(0.84), previous = high).interpolation)
    }

    @Test fun highLoadPreservesRequiredPerspective() {
        val decision = selector.select(inputs(1.0).copy(perspectiveRequired = true))
        assertEquals(TransformType.PERSPECTIVE, decision.transform)
        assertEquals(Interpolation.NEAREST, decision.interpolation)
    }

    @Test fun fallsBackOnlyToAvailableGeometry() {
        assertEquals(TransformType.AFFINE, selector.select(inputs(motion = 1.0).copy(perspectiveAvailable = false)).transform)
        assertEquals(TransformType.PERSPECTIVE, selector.select(inputs().copy(affineAvailable = false)).transform)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnavailableRequiredHomography() {
        selector.select(inputs().copy(perspectiveRequired = true, perspectiveAvailable = false))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnavailableManualMatrix() {
        selector.select(inputs().copy(affineAvailable = false), SelectionSettings(SelectionMode.MANUAL))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonfiniteSignals() { inputs(Double.NaN) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOutOfRangeSignals() { inputs(1.1) }
}
