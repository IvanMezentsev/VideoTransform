package com.example.app.processing

import org.junit.Assert.*
import org.junit.Test

class ObservedGeometryEstimatorTest {
    @Test fun rigidCameraMotionIsNotMistakenForDistortion() {
        val h = listOf(0.0, -1.0, 1600.0, 1.0, 0.0, 1200.0, 0.0, 0.0, 1.0)
        val result = requireNotNull(ObservedGeometryEstimator.estimate(h, 640, 480))
        assertEquals(GeometryRequirement.NONE, result.geometry)
        assertTrue(result.affineDeviationPx < 1e-6)
        assertTrue(result.perspectiveDeviationPx < 1e-6)
    }

    @Test fun nonRigidAffineAndPerspectiveAreDistinguished() {
        val affine = listOf(1.1, 0.05, 1000.0, 0.0, 0.9, 1000.0, 0.0, 0.0, 1.0)
        val projective = listOf(1.0, 0.0, 1000.0, 0.0, 1.0, 1000.0, 0.0003, 0.0002, 1.0)
        assertEquals(GeometryRequirement.AFFINE, ObservedGeometryEstimator.estimate(affine, 640, 480)?.geometry)
        assertEquals(GeometryRequirement.PERSPECTIVE, ObservedGeometryEstimator.estimate(projective, 640, 480)?.geometry)
    }

    @Test fun invalidOrFlippedMappingIsUnavailable() {
        assertNull(ObservedGeometryEstimator.estimate(List(9) { Double.NaN }, 640, 480))
        assertNull(ObservedGeometryEstimator.estimate(listOf(-1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), 640, 480))
    }
}
