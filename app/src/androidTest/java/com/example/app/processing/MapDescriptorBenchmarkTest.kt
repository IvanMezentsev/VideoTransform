package com.example.app.processing

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.app.data.LocalFrameSource
import com.example.app.data.SimulatorDataset
import com.example.app.data.SimulatorVariant
import com.example.app.data.VideoSource
import com.example.app.model.ExperimentScenario
import com.example.app.model.LocalizationStatus
import com.example.app.model.PoseEvaluation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** Controlled device experiment, not a performance threshold test. */
@RunWith(AndroidJUnit4::class)
class MapDescriptorBenchmarkTest {
    @Test fun compareMapFeatureLimitsOnIdenticalS5DynamicFrames() = runBlocking<Unit> {
        withTimeout(420_000) {
            assertTrue(OpenCvRuntime.initialize())
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val dataset = SimulatorDataset.load(context, ExperimentScenario.S5, SimulatorVariant.DYNAMIC)
            for (limit in listOf(9000, 4500, 2250)) {
                val localizer = MapLocalizer.create(context, dataset, mapFeatureLimit = limit)
                var count = 0
                var successes = 0
                var errorPosition = 0.0
                var errorAngle = 0.0
                var errorCount = 0
                val matchTimes = mutableListOf<Double>()
                val orbTimes = mutableListOf<Double>()
                val observationTimes = mutableListOf<Double>()
                val statusCounts = mutableMapOf<String, Int>()
                val geometryCounts = mutableMapOf<String, Int>()
                var minDescriptors = Int.MAX_VALUE
                var maxDescriptors = 0
                try {
                    LocalFrameSource(context).read(
                        VideoSource.Asset("s5_dynamic_video.mp4", realtime = false)
                    ) { frame ->
                        val started = System.nanoTime()
                        val geometry = localizer.observeGeometry(frame.pixels)
                        observationTimes += (System.nanoTime() - started) / 1_000_000.0
                        val timing = localizer.lastMatchingTimings
                        timing.matchingMs?.let { matchTimes += it }
                        timing.orbMs?.let { orbTimes += it }
                        val countDescriptors = localizer.indexedDescriptorCount
                        minDescriptors = minOf(minDescriptors, countDescriptors)
                        maxDescriptors = maxOf(maxDescriptors, countDescriptors)
                        val result = requireNotNull(localizer.lastObservationResult)
                        statusCounts[result.status.name] = (statusCounts[result.status.name] ?: 0) + 1
                        val geometryName = geometry?.geometry?.name ?: "UNAVAILABLE"
                        geometryCounts[geometryName] = (geometryCounts[geometryName] ?: 0) + 1
                        if (result.status == LocalizationStatus.SUCCESS) {
                            successes++
                            val evaluation = PoseEvaluation.calculate(
                                dataset.truthFor(frame.metadata.frameId), result, dataset.metersPerPixel
                            )
                            if (evaluation.positionErrorM != null && evaluation.angleErrorDegrees != null) {
                                errorPosition += evaluation.positionErrorM
                                errorAngle += evaluation.angleErrorDegrees
                                errorCount++
                            }
                        }
                        count++
                    }
                    assertEquals(dataset.frameCount, count)
                    fun mean(values: List<Double>) = if (values.isEmpty()) Double.NaN else values.average()
                    fun p90(values: List<Double>): Double {
                        if (values.isEmpty()) return Double.NaN
                        val sorted = values.sorted()
                        return sorted[((sorted.size - 1) * 0.9).toInt()]
                    }
                    Log.i("MapDescriptorBench", String.format(Locale.US,
                        "limit=%d frames=%d descriptors=%d..%d success=%d position_m=%.5f angle_deg=%.4f matching_mean_ms=%.2f matching_p90_ms=%.2f orb_ms=%.2f observation_ms=%.2f status=%s geometry=%s",
                        limit, count, minDescriptors, maxDescriptors, successes,
                        if (errorCount == 0) Double.NaN else errorPosition / errorCount,
                        if (errorCount == 0) Double.NaN else errorAngle / errorCount,
                        mean(matchTimes), p90(matchTimes), mean(orbTimes), mean(observationTimes),
                        statusCounts, geometryCounts))
                } finally {
                    localizer.close()
                }
            }
        }
    }
}
