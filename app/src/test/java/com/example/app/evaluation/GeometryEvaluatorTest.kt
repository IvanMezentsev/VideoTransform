package com.example.app.evaluation

import org.junit.Assert.*
import org.junit.Test

class GeometryEvaluatorTest {
    private val identity = listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    @Test fun identityMatchesAndTranslationProducesExpectedError() {
        val exact = requireNotNull(GeometryEvaluator.evaluate(identity, identity, 100, 80))
        assertEquals(25, exact.samples)
        assertEquals(0.0, exact.rmsePx, 0.0)
        val moved = listOf(1.0, 0.0, 3.0, 0.0, 1.0, 4.0, 0.0, 0.0, 1.0)
        val error = requireNotNull(GeometryEvaluator.evaluate(identity, moved, 100, 80))
        assertEquals(5.0, error.rmsePx, 1e-9)
    }

    @Test fun excludesPointsOutsideReferenceAndRejectsInvalidMatrices() {
        val shifted = listOf(1.0, 0.0, 80.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val evaluation = requireNotNull(GeometryEvaluator.evaluate(shifted, shifted, 100, 80))
        assertEquals(5, evaluation.samples)
        assertNull(GeometryEvaluator.evaluate(identity, List(9) { Double.NaN }, 100, 80))
    }
}
