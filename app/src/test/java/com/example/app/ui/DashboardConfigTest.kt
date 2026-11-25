package com.example.app.ui

import com.example.app.data.VideoSource
import com.example.app.data.SimulatorVariant
import com.example.app.model.ExperimentScenario
import org.junit.Assert.*
import org.junit.Test

class DashboardConfigTest {
    @Test fun firstLaunchUsesBundledDemoWithoutDocumentSelection() {
        val config = DashboardConfig()
        assertEquals(SourceChoice.FILE, config.source)
        assertEquals("s2_baseline_video.mp4", (config.videoSource() as VideoSource.Asset).path)
    }

    @Test fun allScenariosSelectTheirBundledDemo() {
        ExperimentScenario.entries.forEach { scenario ->
            val config = DashboardConfig().selectDemo(scenario)
            assertEquals("${scenario.name.lowercase()}_baseline_video.mp4", (config.videoSource() as VideoSource.Asset).path)
        }
    }

    @Test fun scenarioSwitchReplacesCustomFileWithDemoIncludingSameScenario() {
        val selected = DashboardConfig(fileUri = "content://documents/video/42", fileName = "robot.mp4")
        ExperimentScenario.entries.forEach { scenario ->
            val changed = selected.selectDemo(scenario)
            assertTrue(changed.videoSource() is VideoSource.Asset)
            assertNull(changed.fileUri)
            assertNull(changed.fileName)
            assertEquals(scenario, changed.scenario)
        }
    }

    @Test fun everyScenarioAndVariantSelectsItsMatchingAsset() {
        ExperimentScenario.entries.forEach { scenario ->
            SimulatorVariant.entries.forEach { variant ->
                val config = DashboardConfig(scenario = scenario, variant = variant)
                assertEquals("${scenario.name.lowercase()}_${variant.assetName}_video.mp4",
                    (config.videoSource() as VideoSource.Asset).path)
            }
        }
    }

    @Test fun explicitUserFileOverridesDemo() {
        val config = DashboardConfig(fileUri = "content://documents/video/42", fileName = "robot.mp4")
        assertEquals("content://documents/video/42", (config.videoSource() as VideoSource.Document).uri)
    }

    @Test fun scenarioSelectsCorrectNetworkUrl() {
        ExperimentScenario.entries.forEach { scenario ->
            val config = DashboardConfig(source = SourceChoice.NETWORK).selectDemo(scenario)
            assertEquals("http://127.0.0.1:5050/api/scenarios/${scenario.name}/baseline/video_feed?mode=all",
                (config.videoSource() as VideoSource.HttpMjpeg).url)
        }
    }

    @Test fun telemetryDistinguishesMissingAndInfiniteMeasurements() {
        assertEquals("—", number(null))
        assertEquals("∞", number(Double.POSITIVE_INFINITY))
        assertEquals("1.25", number(1.25))
    }
}
