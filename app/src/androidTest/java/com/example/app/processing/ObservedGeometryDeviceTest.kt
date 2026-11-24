package com.example.app.processing

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.app.data.LocalFrameSource
import com.example.app.data.SimulatorDataset
import com.example.app.data.SimulatorVariant
import com.example.app.data.VideoSource
import com.example.app.model.ExperimentScenario
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ObservedGeometryDeviceTest {
    private class FirstFrame : RuntimeException()

    @Test fun observationsUseActualDecodedScenarioFrames() = runBlocking<Unit> {
        withTimeout(180_000) {
            assertTrue(OpenCvRuntime.initialize())
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            for ((variant, expected) in listOf(
                SimulatorVariant.BASELINE to GeometryRequirement.NONE,
                SimulatorVariant.AFFINE to GeometryRequirement.AFFINE,
                SimulatorVariant.PERSPECTIVE to GeometryRequirement.PERSPECTIVE
            )) {
                val dataset = SimulatorDataset.load(context, ExperimentScenario.S1, variant)
                val localizer = MapLocalizer.create(context, dataset)
                var observation: ObservedGeometry? = null
                try {
                    try {
                        LocalFrameSource(context).read(
                            VideoSource.Asset("s1_${variant.assetName}_video.mp4", realtime = false)
                        ) { frame ->
                            observation = localizer.observeGeometry(frame.pixels)
                            throw FirstFrame()
                        }
                    } catch (_: FirstFrame) { }
                    Log.i("ObservedGeometryTest", "$variant -> $observation")
                    assertNotNull("No reliable map observation for $variant", observation)
                    assertEquals("Unexpected observation for $variant: $observation", expected, observation!!.geometry)
                } finally { localizer.close() }
            }
        }
    }
}
