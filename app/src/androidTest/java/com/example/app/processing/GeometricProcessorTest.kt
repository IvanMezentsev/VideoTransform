package com.example.app.processing

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size

@RunWith(AndroidJUnit4::class)
class GeometricProcessorTest {
    private val processor = GeometricProcessor()

    @Before fun initializeOpenCv() {
        assertTrue(OpenCvRuntime.initialize())
    }

    @Test fun identityPreservesPixelsForAllMethods() = runBlocking<Unit> {
        val source = Mat(8, 8, CvType.CV_8UC1, Scalar.all(75.0))
        source.put(3, 3, byteArrayOf(120))
        try {
            for (type in TransformType.entries) {
                val matrix = Mat.eye(if (type == TransformType.AFFINE) 2 else 3, 3, CvType.CV_64F)
                try {
                    for (interpolation in Interpolation.entries) {
                        val output = processor.transform(source, matrix, source.size(), type, interpolation)
                        try {
                            assertEquals(0.0, Core.norm(source, output, Core.NORM_INF), 0.0)
                        } finally {
                            output.release()
                        }
                    }
                } finally {
                    matrix.release()
                }
            }
            assertFalse(source.empty())
        } finally {
            source.release()
        }
    }

    @Test fun translationUsesForwardMappingAndBlackBorder() = runBlocking<Unit> {
        val source = Mat(4, 4, CvType.CV_8UC1, Scalar.all(80.0))
        try {
            for (type in TransformType.entries) {
                val matrix = Mat.eye(if (type == TransformType.AFFINE) 2 else 3, 3, CvType.CV_64F)
                try {
                    matrix.put(0, 2, 1.0)
                    val output = processor.transform(source, matrix, Size(4.0, 4.0), type, Interpolation.NEAREST)
                    try {
                        assertEquals(0.0, output.get(1, 0)[0], 0.0)
                        assertEquals(80.0, output.get(1, 1)[0], 0.0)
                    } finally {
                        output.release()
                    }
                } finally {
                    matrix.release()
                }
            }
        } finally {
            source.release()
        }
    }

    @Test fun suppliedOutputBufferIsReusedAndBorrowedResultDoesNotReleaseIt() = runBlocking<Unit> {
        val source = Mat(8, 8, CvType.CV_8UC1, Scalar.all(80.0))
        val matrix = Mat.eye(2, 3, CvType.CV_64F)
        val buffer = Mat()
        val pipeline = AdaptiveProcessingPipeline()
        try {
            var address = 0L
            repeat(20) { index ->
                pipeline.process(source, matrix, null, source.size(),
                    SelectionInputs(null, 0.0, 0.0), buffer).use {
                    assertSame(buffer, it.pixels)
                    if (index == 0) address = buffer.dataAddr()
                    assertEquals(address, buffer.dataAddr())
                    assertEquals(0.0, Core.norm(source, buffer, Core.NORM_INF), 0.0)
                }
                assertFalse(buffer.empty())
            }
        } finally { source.release(); matrix.release(); buffer.release() }
    }

    @Test fun automaticNoCorrectionIgnoresNonIdentityAffineSettings() = runBlocking<Unit> {
        val source = Mat(8, 8, CvType.CV_8UC1, Scalar.all(80.0))
        val configuredAffine = Mat.eye(2, 3, CvType.CV_64F)
        configuredAffine.put(0, 2, 3.0)
        try {
            AdaptiveProcessingPipeline().process(source, configuredAffine, null, source.size(),
                SelectionInputs(null, 0.0, 0.0)).use { result ->
                assertEquals(GeometryRequirement.NONE, result.decision.geometry)
                assertEquals(0.0, Core.norm(source, result.pixels, Core.NORM_INF), 0.0)
            }
        } finally { source.release(); configuredAffine.release() }
    }

    @Test fun rejectsSingularMatrixWithoutReleasingInputs() = runBlocking<Unit> {
        val source = Mat(4, 4, CvType.CV_8UC1, Scalar.all(80.0))
        val matrix = Mat.zeros(3, 3, CvType.CV_64F)
        try {
            try {
                processor.transform(source, matrix, source.size(), TransformType.PERSPECTIVE, Interpolation.BILINEAR)
                fail("Expected validation failure")
            } catch (_: IllegalArgumentException) {
                assertFalse(source.empty())
                assertFalse(matrix.empty())
            }
        } finally {
            matrix.release()
            source.release()
        }
    }
}
