package com.example.app.evaluation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.app.model.ExperimentScenario
import com.example.app.model.FrameMetadata
import com.example.app.model.VideoFrame
import com.example.app.processing.AdaptiveProcessingPipeline
import com.example.app.processing.OpenCvRuntime
import com.example.app.processing.SelectionInputs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class EvaluationRecorderTest {
    @Test fun recordsMeasuredWarpWithQualityAndResources() = runBlocking<Unit> {
        assertTrue(OpenCvRuntime.initialize())
        val directory = File(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "evaluation-test-${UUID.randomUUID()}"
        )
        val logger = ExperimentLogger(directory)
        val evaluator = ImageQualityMetrics()
        val recorder = EvaluationRecorder(logger, evaluator = evaluator)
        val image = Mat(8, 8, CvType.CV_8UC3, Scalar.all(80.0))
        val affine = Mat.eye(2, 3, CvType.CV_64F)
        try {
            recorder.start()
            val metadata = FrameMetadata(7, 100_000)
            AdaptiveProcessingPipeline().process(
                image, affine, null, image.size(), SelectionInputs(null, 0.0, 0.0)
            ).use { processed ->
                val result = recorder.record(
                    metadata, ExperimentScenario.S2, processed, VideoFrame(image, metadata)
                )
                assertTrue(result.processingTimeMs >= 0.0)
                assertEquals(0.0, result.quality.mse!!, 0.0)
                assertTrue(result.resources.processRamBytes!! > 0)
                assertEquals(2, logger.file.readLines().size)
                assertEquals("7", logger.file.readLines()[1].split(';')[1])
            }
        } finally {
            recorder.close()
            image.release()
            affine.release()
            directory.deleteRecursively()
        }
    }
}
