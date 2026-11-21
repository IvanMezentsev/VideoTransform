package com.example.app.model

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI

class PoseEvaluationTest {
    private val truth = SimulatorTruth(0, 1.0 / 30.0, RobotPose(100.0, 200.0, PI - 0.01), 0.3, 0.2, 1.0)

    @Test fun computesPositionInPixelsAndMetersAndWrapsAngle() {
        val estimate = LocalizationResult(LocalizationStatus.SUCCESS, RobotPose(103.0, 204.0, -PI + 0.01))
        val result = PoseEvaluation.calculate(truth, estimate, 0.01)
        assertEquals(5.0, result.positionErrorPx!!, 1e-10)
        assertEquals(0.05, result.positionErrorM!!, 1e-10)
        assertEquals(0.02 * 180 / PI, result.angleErrorDegrees!!, 1e-10)
    }

    @Test fun failedLocalizationNeverInventsAnError() {
        val result = PoseEvaluation.calculate(truth, LocalizationResult(LocalizationStatus.NO_FEATURES), 0.01)
        assertNull(result.positionErrorPx)
        assertNull(result.positionErrorM)
        assertNull(result.angleErrorDegrees)
        assertEquals(truth, result.truth)
    }
}
