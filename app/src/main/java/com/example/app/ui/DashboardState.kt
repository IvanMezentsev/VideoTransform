package com.example.app.ui

import android.graphics.Bitmap
import com.example.app.data.VideoSource
import com.example.app.data.SimulatorVariant
import com.example.app.evaluation.ExperimentRecord
import com.example.app.model.ExperimentScenario
import com.example.app.processing.SelectionSettings
import com.example.app.processing.OrientationMode

enum class SourceChoice { NETWORK, FILE }

data class DashboardConfig(
    val source: SourceChoice = SourceChoice.FILE,
    val scenario: ExperimentScenario = ExperimentScenario.S2,
    val variant: SimulatorVariant = SimulatorVariant.BASELINE,
    val networkRealtime: Boolean = false,
    val fileUri: String? = null,
    val fileName: String? = null,
    val rotationDegrees: Float = 5f,
    val scale: Float = 1f,
    /** Translation as a fraction of frame width/height; positive means right/down. */
    val translationX: Float = 0f,
    val translationY: Float = 0f,
    val perspective: Float = 0.08f,
    val orientationMode: OrientationMode = OrientationMode.VISUAL,
    val compareLanczos: Boolean = false,
    val compareBaseline: Boolean = false,
    val localizationEnabled: Boolean = true
) {
    val demoAsset: String get() = "${scenario.name.lowercase()}_${variant.assetName}_video.mp4"

    fun selectDemo(scenario: ExperimentScenario): DashboardConfig =
        copy(scenario = scenario, fileUri = null, fileName = null)

    fun videoSource(): VideoSource = when (source) {
        SourceChoice.NETWORK -> VideoSource.HttpMjpeg.forScenario(scenario, variant, networkRealtime)
        SourceChoice.FILE -> fileUri?.let { VideoSource.Document(it) } ?: VideoSource.Asset(demoAsset)
    }
}

data class LiveControls(
    val settings: SelectionSettings = SelectionSettings()
)

data class DashboardFrame(
    val bitmap: Bitmap,
    val record: ExperimentRecord,
    val count: Long,
    val frameChange: Double,
    val evaluationTimeMs: Double = 0.0,
    val previewTimeMs: Double = 0.0,
    val callbackTimeMs: Double = 0.0
)

data class DashboardState(
    val config: DashboardConfig = DashboardConfig(),
    val controls: LiveControls = LiveControls(),
    val frame: DashboardFrame? = null,
    val requested: Boolean = false,
    val status: String = "Готово до експерименту",
    val error: String? = null,
    val saving: Boolean = false,
    val savedPath: String? = null,
    val exporting: Boolean = false,
    val exportMessage: String? = null
)
