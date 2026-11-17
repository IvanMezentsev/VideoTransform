package com.example.app.evaluation

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.app.processing.OpenCvRuntime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar

@RunWith(AndroidJUnit4::class)
class ImageQualityMetricsTest {
    private val evaluator = ImageQualityMetrics()

    @Before fun initializeOpenCv() { assertTrue(OpenCvRuntime.initialize()) }

    @After fun releaseWorkspace() = runBlocking { evaluator.release() }

    @Test fun identicalFramesHaveInfinitePsnrAndUnitSsim() = runBlocking<Unit> {
        val image = Mat(2, 2, CvType.CV_8UC1, Scalar.all(0.0))
        image.put(0, 0, byteArrayOf(0, 10, 20, 30))
        try {
            val result = evaluator.evaluate(image, image)
            assertEquals(0.0, result.mse!!, 0.0)
            assertEquals(Double.POSITIVE_INFINITY, result.psnr!!, 0.0)
            assertEquals(1.0, result.ssim!!, 1e-10)
            assertEquals(1.0, result.ncc!!, 1e-10)
            assertEquals(0.0, result.ambe!!, 0.0)
        } finally { image.release() }
    }

    @Test fun blackAndWhiteHaveKnownErrorsAndUndefinedNcc() = runBlocking<Unit> {
        val black = Mat(4, 4, CvType.CV_8UC3, Scalar.all(0.0))
        val white = Mat(4, 4, CvType.CV_8UC3, Scalar.all(255.0))
        try {
            val result = evaluator.evaluate(black, white)
            assertEquals(65025.0, result.mse!!, 0.0)
            assertEquals(0.0, result.psnr!!, 1e-10)
            assertEquals(255.0, result.ambe!!, 0.0)
            assertEquals(6.5025 / (65025.0 + 6.5025), result.ssim!!, 1e-10)
            assertNull(result.ncc)
        } finally { black.release(); white.release() }
    }

    @Test fun reversePatternHasNegativeCorrelationAndKnownMse() = runBlocking<Unit> {
        val a = Mat(2, 2, CvType.CV_8UC1)
        val b = Mat(2, 2, CvType.CV_8UC1)
        try {
            a.put(0, 0, byteArrayOf(0, 10, 20, 30))
            b.put(0, 0, byteArrayOf(30, 20, 10, 0))
            val result = evaluator.evaluate(a, b)
            assertEquals(500.0, result.mse!!, 1e-10)
            assertEquals(-1.0, result.ncc!!, 1e-10)
            assertEquals(0.0, result.ambe!!, 1e-10)
            assertEquals((58.5225 - 250) / (58.5225 + 250), result.ssim!!, 1e-10)
        } finally { a.release(); b.release() }
    }

    @Test fun differentAlphaDoesNotAffectLuminanceMetrics() = runBlocking<Unit> {
        val a = Mat(2, 2, CvType.CV_8UC4, Scalar(10.0, 20.0, 30.0, 0.0))
        val b = Mat(2, 2, CvType.CV_8UC4, Scalar(10.0, 20.0, 30.0, 255.0))
        try {
            assertEquals(0.0, evaluator.evaluate(a, b).mse!!, 0.0)
            assertEquals(0.0, a.get(0, 0)[3], 0.0)
            assertEquals(255.0, b.get(0, 0)[3], 0.0)
        } finally { a.release(); b.release() }
    }

    @Test fun rejectsMismatchedFrames() = runBlocking<Unit> {
        val a = Mat(2, 2, CvType.CV_8UC1)
        val b = Mat(3, 3, CvType.CV_8UC1)
        try {
            try {
                evaluator.evaluate(a, b)
                fail("Expected validation failure")
            } catch (_: IllegalArgumentException) {
                assertFalse(a.empty())
                assertFalse(b.empty())
            }
        } finally { a.release(); b.release() }
    }
}
