package com.example.app.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.app.data.FrameSource
import com.example.app.data.VideoSource
import com.example.app.data.VideoSourceRepository
import com.example.app.model.FrameMetadata
import com.example.app.model.VideoFrame
import com.example.app.processing.Interpolation
import com.example.app.processing.OpenCvRuntime
import com.example.app.processing.SelectionMode
import com.example.app.processing.SelectionSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class DashboardSessionTest {
    @Test fun pipelinePublishesPreviewAndExportsConsistentSnapshot() = runBlocking<Unit> {
        withTimeout(30_000) {
            assertTrue(OpenCvRuntime.initialize())
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val received = CompletableDeferred<DashboardFrame>()
            val released = CompletableDeferred<Unit>()
            val source = object : FrameSource {
                override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) {
                    val image = Mat(36, 64, CvType.CV_8UC3, Scalar(80.0, 150.0, 200.0))
                    try {
                        VideoFrame(image, FrameMetadata(4, 123_456)).use { onFrame(it) }
                        awaitCancellation()
                    } finally { image.release(); released.complete(Unit) }
                }
            }
            val session = DashboardSession(
                context, DashboardConfig(source = SourceChoice.FILE, fileUri = "content://test/video/fixture", fileName = "fixture.mp4", compareLanczos = true),
                { LiveControls(SelectionSettings(mode = SelectionMode.MANUAL,
                    manualInterpolation = Interpolation.NEAREST)) },
                VideoSourceRepository(source, source)
            )
            val job = launch { session.run { received.complete(it) } }
            var exported: File? = null
            var bitmap: android.graphics.Bitmap? = null
            try {
                val frame = received.await()
                bitmap = frame.bitmap
                assertEquals(64, frame.bitmap.width)
                assertEquals(36, frame.bitmap.height)
                assertEquals(4L, frame.record.frameId)
                assertNotNull(frame.record.quality.mse)
                assertTrue(frame.record.processingTimeMs >= 0)
                exported = session.saveSnapshot()
                val lines = exported.readLines()
                assertEquals(2, lines.size)
                assertEquals("4", lines[1].split(',')[1])
                val protocol = File(exported.parentFile, exported.nameWithoutExtension + ".protocol.json")
                assertTrue(JSONObject(protocol.readText()).getString("reference").contains("NOT_GROUND_TRUTH"))
            } finally {
                job.cancelAndJoin()
                assertTrue(released.isCompleted)
                session.discard()
                bitmap?.recycle()
                exported?.let {
                    File(it.parentFile, it.nameWithoutExtension + ".protocol.json").delete()
                    it.delete()
                }
            }
        }
    }

    @Test fun affineScaleAndTranslationDoNotLeakIntoPerspective() = runBlocking<Unit> {
        withTimeout(30_000) {
            assertTrue(OpenCvRuntime.initialize())
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            suspend fun render(config: DashboardConfig, type: com.example.app.processing.TransformType): android.graphics.Bitmap {
                val received = CompletableDeferred<DashboardFrame>()
                val source = object : FrameSource {
                    override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) {
                        VideoFrame(Mat(40, 40, CvType.CV_8UC3, Scalar.all(255.0)),
                            FrameMetadata(0, 0)).use { onFrame(it) }
                        awaitCancellation()
                    }
                }
                val session = DashboardSession(context, config.copy(compareLanczos = false),
                    { LiveControls(SelectionSettings(mode = SelectionMode.MANUAL,
                        manualTransform = type, manualInterpolation = Interpolation.NEAREST)) },
                    VideoSourceRepository(source, source))
                val job = launch { session.run { received.complete(it) } }
                return try { received.await().bitmap } finally {
                    job.cancelAndJoin()
                    session.discard()
                }
            }
            val affine = com.example.app.processing.TransformType.AFFINE
            render(DashboardConfig(rotationDegrees = 0f, scale = 0.5f), affine).let { bitmap ->
                try {
                    assertEquals(android.graphics.Color.BLACK, bitmap.getPixel(0, 0))
                    assertEquals(android.graphics.Color.WHITE, bitmap.getPixel(20, 20))
                } finally { bitmap.recycle() }
            }
            render(DashboardConfig(rotationDegrees = 0f, translationX = 0.25f,
                translationY = 0.25f), affine).let { bitmap ->
                try {
                    assertEquals(android.graphics.Color.BLACK, bitmap.getPixel(5, 20))
                    assertEquals(android.graphics.Color.BLACK, bitmap.getPixel(20, 5))
                    assertEquals(android.graphics.Color.WHITE, bitmap.getPixel(20, 20))
                } finally { bitmap.recycle() }
            }
            render(DashboardConfig(rotationDegrees = 135f, scale = 0.5f,
                translationX = 0.5f, translationY = -0.5f, perspective = 0f),
                com.example.app.processing.TransformType.PERSPECTIVE).let { bitmap ->
                try {
                    for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                        assertEquals(android.graphics.Color.WHITE, bitmap.getPixel(x, y))
                    }
                } finally { bitmap.recycle() }
            }
        }
    }

    @Test fun sourceFailureIsPropagatedInsteadOfHanging() = runBlocking<Unit> {
        withTimeout(10_000) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val failed = object : FrameSource {
                override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) {
                    throw IOException("Missing video fixture")
                }
            }
            val session = DashboardSession(context, DashboardConfig(), { LiveControls() },
                VideoSourceRepository(failed, failed))
            try {
                try {
                    session.run { fail("Unexpected frame") }
                    fail("Expected source error")
                } catch (error: IOException) {
                    assertEquals("Missing video fixture", error.message)
                }
            } finally { session.discard() }
        }
    }
}
