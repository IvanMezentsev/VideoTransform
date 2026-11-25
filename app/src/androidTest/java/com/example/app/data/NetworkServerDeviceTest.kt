package com.example.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.app.model.ExperimentScenario
import com.example.app.processing.OpenCvRuntime
import kotlinx.coroutines.delay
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

    @Test fun dashboardProcessesCompleteNetworkExperiment() = runBlocking<Unit> {
        withTimeout(300_000) {
            assertTrue(OpenCvRuntime.initialize())
            val client = StreamingClient.create()
            val online = try {
                client.newCall(Request.Builder().url("http://127.0.0.1:5050/api/scenarios").build())
                    .execute().use { it.isSuccessful }
            } catch (_: Exception) { false }
            assumeTrue("Local v8 test server is not available", online)
            val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
            val config = com.example.app.ui.DashboardConfig(
                source = com.example.app.ui.SourceChoice.NETWORK,
                scenario = ExperimentScenario.S1,
                variant = SimulatorVariant.DYNAMIC,
                orientationMode = com.example.app.processing.OrientationMode.INTEGRATED_ANGULAR_VELOCITY,
                localizationEnabled = true,
                compareLanczos = false
            )
            val session = com.example.app.ui.DashboardSession(context, config, { com.example.app.ui.LiveControls() })
            var count = 0L
            try {
                session.run { frame ->
                    assertEquals(count, frame.record.frameId)
                    assertNotNull(frame.record.poseEvaluation)
                    assertNotNull(frame.record.network)
                    count++
                    frame.bitmap.recycle()
                }
                assertEquals(180L, count)
            } finally { session.discard() }
        }
    }

    @Test fun realtimeReportsDroppedFramesWithoutBreakingYaw() = runBlocking<Unit> {
        withTimeout(120_000) {
            assertTrue(OpenCvRuntime.initialize())
            val client = StreamingClient.create()
            val online = try {
                client.newCall(Request.Builder().url("http://127.0.0.1:5050/api/scenarios").build())
                    .execute().use { it.isSuccessful }
            } catch (_: Exception) { false }
            assumeTrue("Local v8 test server is not available", online)
            val source = VideoSource.HttpMjpeg(
                "http://127.0.0.1:5050/api/scenarios/S5/dynamic/video_feed?mode=realtime"
            )
            val dataset = NetworkDatasetClient(client).load(source, ExperimentScenario.S5, SimulatorVariant.DYNAMIC)
            var previous = -1L
            var gaps = 0L
            NetworkFrameSource(client).read(source) { frame ->
                val network = requireNotNull(frame.metadata.network)
                assertTrue(frame.metadata.frameId > previous)
                assertEquals(frame.metadata.frameId - previous - 1, network.skippedFrames)
                val truth = requireNotNull(dataset.truthFor(frame.metadata.frameId))
                assertEquals(truth.pose.theta, dataset.initialPose.theta + network.cumulativeYawRadians, 1e-8)
                gaps += network.skippedFrames
                previous = frame.metadata.frameId
                delay(100)
            }
            assertEquals(dataset.frameCount - 1L, previous)
            assertTrue("Expected at least one skipped frame", gaps > 0)
        }
    }

    @Test fun slowAllFramesStreamReachesItsFinalBoundary() = runBlocking<Unit> {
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
            var count = 0L
            NetworkFrameSource(client).read(source) { frame ->
                assertEquals(count, frame.metadata.frameId)
                assertEquals(dataset.datasetId, frame.metadata.network?.datasetId)
                count++
                // Simulate a slow device processing the frame before reading the next.
                delay(100)
            }
            assertEquals(dataset.frameCount.toLong(), count)
        }
    }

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
