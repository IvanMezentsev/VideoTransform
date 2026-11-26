package com.example.app.processing

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.app.data.LocalFrameSource
import com.example.app.data.SimulatorDataset
import com.example.app.data.VideoSource
import com.example.app.model.ExperimentScenario
import com.example.app.model.LocalizationStatus
import com.example.app.model.PoseEvaluation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.imgproc.Imgproc

@RunWith(AndroidJUnit4::class)
class MapLocalizerTest {
    private class Done : RuntimeException()

    @Test fun localizesActualDemoAndAccountsForAppliedGeometry() = runBlocking<Unit> {
        withTimeout(120_000) {
            assertTrue(OpenCvRuntime.initialize())
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val dataset = SimulatorDataset.load(context, ExperimentScenario.S2)
            assertEquals(180, dataset.frameCount)
            assertEquals(0.01, dataset.metersPerPixel, 0.0)
            assertNull(dataset.truthFor(180))
            val localizer = MapLocalizer.create(context, dataset)
            var checked = false
            try {
                try {
                    LocalFrameSource(context).read(VideoSource.Asset("s2_baseline_video.mp4", realtime = false)) { frame ->
                        val truth = requireNotNull(dataset.truthFor(frame.metadata.frameId))
                        assertEquals(0L, truth.frameId)
                        val affine = Imgproc.getRotationMatrix2D(Point(319.5, 239.5), 10.0, 1.0)
                        val perspective = Mat.eye(3, 3, CvType.CV_64F)
                        perspective.put(2, 0, 0.08 / frame.pixels.cols())
                        try {
                            for ((matrix, type) in listOf(affine to TransformType.AFFINE, perspective to TransformType.PERSPECTIVE)) {
                                assertNotNull(localizer.observeGeometry(frame.pixels))
                                val timings = localizer.lastMatchingTimings
                                Log.i("MapStageTiming", "$type $timings")
                                assertTrue(timings.grayscaleMs!! >= 0.0)
                                assertTrue(timings.orbMs!! >= 0.0)
                                assertTrue(timings.matchingMs!! >= 0.0)
                                assertTrue(timings.filterMs!! >= 0.0)
                                assertTrue(timings.ransacMs!! >= 0.0)
                                val reusedSource = localizer.reuseObservation(matrix, frame.pixels.cols(), frame.pixels.rows(), false)
                                val reusedCorrected = localizer.reuseObservation(matrix, frame.pixels.cols(), frame.pixels.rows(), true)
                                assertEquals(LocalizationStatus.SUCCESS, reusedSource.status)
                                assertEquals(LocalizationStatus.SUCCESS, reusedCorrected.status)
                                val transformed = GeometricProcessor().transform(frame.pixels, matrix, frame.pixels.size(), type, Interpolation.BILINEAR)
                                try {
                                    val identity = Mat.eye(2, 3, CvType.CV_64F)
                                    val correctedResult = try {
                                        localizer.estimate(transformed, identity, frame.pixels.cols(), frame.pixels.rows())
                                    } finally { identity.release() }
                                    assertEquals(LocalizationStatus.SUCCESS, correctedResult.status)
                                    assertTrue(kotlin.math.hypot(reusedCorrected.pose!!.x - correctedResult.pose!!.x,
                                        reusedCorrected.pose.y - correctedResult.pose.y) < 25.0)
                                    val correctedAngle = reusedCorrected.pose.theta - correctedResult.pose.theta
                                    assertTrue(kotlin.math.abs(kotlin.math.atan2(kotlin.math.sin(correctedAngle), kotlin.math.cos(correctedAngle))) < Math.toRadians(5.0))
                                    val result = localizer.estimate(transformed, matrix, frame.pixels.cols(), frame.pixels.rows())
                                    assertTrue(kotlin.math.hypot(reusedSource.pose!!.x - result.pose!!.x,
                                        reusedSource.pose.y - result.pose.y) < 25.0)
                                    val evaluation = PoseEvaluation.calculate(truth, result, dataset.metersPerPixel)
                                    Log.i("MapLocalizationTest", "$type result=$result errorPx=${evaluation.positionErrorPx} angle=${evaluation.angleErrorDegrees}")
                                    assertEquals(LocalizationStatus.SUCCESS, result.status)
                                    assertTrue("Position error ${evaluation.positionErrorPx}", evaluation.positionErrorPx!! < 25.0)
                                    assertTrue("Angle error ${evaluation.angleErrorDegrees}", evaluation.angleErrorDegrees!! < 5.0)
                                } finally { transformed.release() }
                            }
                            checked = true
                        } finally { affine.release(); perspective.release() }
                        throw Done()
                    }
                } catch (_: Done) { }
                assertTrue(checked)
            } finally { localizer.close() }
        }
    }
}
