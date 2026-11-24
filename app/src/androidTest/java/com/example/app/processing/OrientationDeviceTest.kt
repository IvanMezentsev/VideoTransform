package com.example.app.processing

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.app.data.LocalFrameSource
import com.example.app.data.SimulatorDataset
import com.example.app.data.SimulatorVariant
import com.example.app.data.VideoSource
import com.example.app.evaluation.GeometryEvaluator
import com.example.app.model.ExperimentScenario
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrientationDeviceTest {
    private class Done : RuntimeException()

    @Test fun headingReferenceImprovesAffineCorrectionOnDecodedFrame() = runBlocking<Unit> {
        withTimeout(120_000) {
            assertTrue(OpenCvRuntime.initialize())
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val dataset = SimulatorDataset.load(context, ExperimentScenario.S1, SimulatorVariant.AFFINE)
            val truth = requireNotNull(dataset.truthFor(0))
            val thetaW = AngularVelocityIntegrator(dataset.initialPose.theta)
                .advance(truth.frameId, truth.timestampSeconds, truth.angularSpeedRadiansPerSecond)
            assertEquals(truth.pose.theta, thetaW, 1e-9)
            val localizer = MapLocalizer.create(context, dataset)
            var checked = false
            try {
                try {
                    LocalFrameSource(context).read(VideoSource.Asset("s1_affine_video.mp4", realtime = false)) { frame ->
                        val visual = requireNotNull(localizer.observeGeometry(frame.pixels))
                        val ideal = requireNotNull(localizer.observeGeometry(frame.pixels, truth.pose.theta))
                        val integrated = requireNotNull(localizer.observeGeometry(frame.pixels, thetaW))
                        val reference = requireNotNull(truth.correctionMatrix)
                        val oldError = requireNotNull(GeometryEvaluator.evaluate(reference, visual.matrix, 640, 480))
                        val idealError = requireNotNull(GeometryEvaluator.evaluate(reference, ideal.matrix, 640, 480))
                        val integratedError = requireNotNull(GeometryEvaluator.evaluate(reference, integrated.matrix, 640, 480))
                        assertTrue("GT heading: ${idealError.rmsePx} >= visual: ${oldError.rmsePx}",
                            idealError.rmsePx < oldError.rmsePx)
                        assertTrue("Integrated heading: ${integratedError.rmsePx} >= visual: ${oldError.rmsePx}",
                            integratedError.rmsePx < oldError.rmsePx)
                        checked = true
                        throw Done()
                    }
                } catch (_: Done) { }
                assertTrue(checked)
            } finally { localizer.close() }
        }
    }
}
