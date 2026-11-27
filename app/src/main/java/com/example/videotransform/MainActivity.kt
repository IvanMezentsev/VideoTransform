package com.example.videotransform

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.app.ui.DashboardViewModel
import com.example.app.ui.ResearchScreen
import com.example.videotransform.ui.theme.VideoTransformTheme

class MainActivity : ComponentActivity() {
    private lateinit var dashboard: DashboardViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dashboard = ViewModelProvider(this)[DashboardViewModel::class.java]
        enableEdgeToEdge()
        setContent {
            val state by dashboard.state.collectAsStateWithLifecycle()
            val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri != null) dashboard.exportLog(uri)
            }
            VideoTransformTheme {
                ResearchScreen(
                    state = state,
                    onConfig = dashboard::configure,
                    onScenario = dashboard::selectScenario,
                    onAlgorithms = dashboard::algorithms,
                    onRun = dashboard::toggleRunning,
                    onSave = dashboard::saveLog,
                    onExport = { state.savedPath?.let { path ->
                        exportPicker.launch(java.io.File(path).nameWithoutExtension + ".zip")
                    } }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        dashboard.setVisible(true)
    }

    override fun onStop() {
        dashboard.setVisible(false)
        super.onStop()
    }
}
