package com.example.app.ui

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.app.processing.Interpolation
import com.example.app.processing.OpenCvRuntime
import com.example.app.processing.SelectionMode
import com.example.app.processing.SelectionSettings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Device observations, not a timing pass/fail threshold. No renderer is attached to these bitmaps. */
@RunWith(AndroidJUnit4::class)
class DashboardPerformanceTest {
    private class EnoughFrames : RuntimeException()

    @Test fun reportsLiveAndQualityPipelineCostsOnBundledDemo() = runBlocking<Unit> {
        withTimeout(120_000) {
            assertTrue(OpenCvRuntime.initialize())
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            for (comparison in listOf(false, true)) {
                val session = DashboardSession(context, DashboardConfig(compareLanczos = comparison, localizationEnabled = false),
                    { LiveControls(SelectionSettings(mode = SelectionMode.MANUAL,
                        manualInterpolation = Interpolation.BILINEAR)) })
                var count = 0
                var workMs = 0.0
                var evaluationMs = 0.0
                var previewMs = 0.0
                var warpMs = 0.0
                var lastFps: Double? = null
                try {
                    try {
                        session.run { frame ->
                            assertEquals(comparison, frame.record.quality.mse != null)
                            if (count >= 10) {
                                workMs += frame.callbackTimeMs
                                evaluationMs += frame.evaluationTimeMs
                                previewMs += frame.previewTimeMs
                                warpMs += frame.record.processingTimeMs
                            }
                            lastFps = frame.record.resources.fps
                            frame.bitmap.recycle()
                            if (++count == 40) throw EnoughFrames()
                        }
                    } catch (_: EnoughFrames) { }
                    assertEquals(40, count)
                    Log.i("VideoTransformBenchmark",
                        "dashboard S2 comparison=$comparison FPS=$lastFps; mean after warmup: " +
                        "callback=${workMs / 30} ms; warp=${warpMs / 30} ms; " +
                        "evaluation/log=${evaluationMs / 30} ms; preview=${previewMs / 30} ms")
                } finally { session.discard() }
            }
        }
    }
}
