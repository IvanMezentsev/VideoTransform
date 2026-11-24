package com.example.app.processing

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class OrientationReferenceTest {
    @Test fun integratesCurrentControlFromTimeZeroWithoutGroundTruthTheta() {
        val integrator = AngularVelocityIntegrator(0.2)
        assertEquals(0.3, integrator.advance(0, 0.1, 1.0), 1e-12)
        assertEquals(0.2, integrator.advance(1, 0.3, -0.5), 1e-12)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsSkippedTelemetryFrames() {
        AngularVelocityIntegrator(0.0).advance(1, 0.1, 1.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonIncreasingTimestamp() {
        val integrator = AngularVelocityIntegrator(0.0)
        integrator.advance(0, 0.1, 0.0)
        integrator.advance(1, 0.1, 0.0)
    }

    @Test fun independentHeadingCorrectsRotationInsteadOfPreservingIt() {
        val angle = -10 * PI / 180
        val h = listOf(cos(angle), -sin(angle), 1400.0,
            sin(angle), cos(angle), 1400.0, 0.0, 0.0, 1.0)
        assertEquals(GeometryRequirement.NONE,
            ObservedGeometryEstimator.estimate(h, 640, 480)!!.geometry)
        val corrected = requireNotNull(ObservedGeometryEstimator.estimate(h, 640, 480, 0.0))
        assertEquals(GeometryRequirement.AFFINE, corrected.geometry)
        assertEquals(angle, atan2(corrected.matrix[3], corrected.matrix[0]), 1e-9)
    }
}
