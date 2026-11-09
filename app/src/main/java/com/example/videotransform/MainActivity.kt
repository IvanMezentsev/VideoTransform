package com.example.videotransform

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.app.processing.OpenCvRuntime
import com.example.app.processing.AdaptiveProcessingPipeline
import com.example.app.ui.ResearchScreen
import com.example.videotransform.ui.theme.VideoTransformTheme

class MainActivity : ComponentActivity() {
    private val processingPipeline = AdaptiveProcessingPipeline()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            VideoTransformTheme {
                ResearchScreen(
                    openCvReady = OpenCvRuntime.isReady,
                    onSettingsChange = processingPipeline::configure
                )
            }
        }
    }
}
