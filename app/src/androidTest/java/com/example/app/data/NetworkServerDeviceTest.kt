package com.example.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.app.model.ExperimentScenario
import com.example.app.processing.OpenCvRuntime
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Optional integration test: provide v8 server at device localhost:5050, e.g. via adb reverse. */
@RunWith(AndroidJUnit4::class)
class NetworkServerDeviceTest {
    private class FirstFrame : RuntimeException()

    @Test fun actualServerSuppliesConsistentDatasetAndFrame() = runBlocking<Unit> {
        withTimeout(120_000) {
            assertTrue(OpenCvRuntime.initialize())
            val client = StreamingClient.create()
            val online = try {
                client.newCall(Request.Builder().url("http://127.0.0.1:5050/api/scenarios").build())
                    .execute().use { it.isSuccessful }
            } catch (_: Exception) { false }
            assumeTrue("Local v8 test server is not available", online)
            val source = VideoSource.HttpMjpeg(
                "http://127.0.0.1:5050/api/scenarios/S1/dynamic/video_feed?mode=all"
            )
            val dataset = NetworkDatasetClient(client).load(source, ExperimentScenario.S1, SimulatorVariant.DYNAMIC)
            var checked = false
            try {
                NetworkFrameSource(client).read(source) { frame ->
                    val net = requireNotNull(frame.metadata.network)
                    assertEquals(dataset.datasetId, net.datasetId)
                    assertEquals(0L, frame.metadata.frameId)
                    assertEquals(0L, net.skippedFrames)
                    assertEquals("all", net.streamMode)
                    assertEquals(requireNotNull(dataset.truthFor(0)).timestampSeconds,
                        frame.metadata.timestampUs / 1_000_000.0, 0.000002)
                    assertEquals(requireNotNull(dataset.truthFor(0)).angularSpeedRadiansPerSecond,
                        net.angularSpeed, 1e-9)
                    assertEquals(dataset.frameWidth, frame.pixels.cols())
                    assertEquals(dataset.frameHeight, frame.pixels.rows())
                    checked = true
                    throw FirstFrame()
                }
            } catch (_: FirstFrame) { }
            assertTrue(checked)
        }
    }
}
