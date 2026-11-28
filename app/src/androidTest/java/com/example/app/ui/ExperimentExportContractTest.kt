package com.example.app.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.videotransform.ui.theme.VideoTransformTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExperimentExportContractTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun exportOpensSystemSaveDialogAndHandlesCancellation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val filter = IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("application/zip")
        }
        val monitor = instrumentation.addMonitor(
            filter, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true
        )
        var accepted = 0
        try {
            compose.setContent {
                val launcher = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("application/zip")
                ) { uri -> if (uri != null) accepted++ }
                VideoTransformTheme {
                    ResearchScreen(
                        state = DashboardState(savedPath = "/test/experiment-S2.csv"),
                        onConfig = {}, onScenario = {}, onAlgorithms = {},
                        onRun = {}, onSave = {},
                        onExport = { launcher.launch("experiment-S2.zip") }
                    )
                }
            }
            compose.onNodeWithTag("Dashboard").performScrollToNode(hasTestTag("ExportLogButton"))
            compose.onNodeWithTag("ExportLogButton").performClick()
            compose.runOnIdle {
                assertEquals(1, monitor.hits)
                assertEquals(0, accepted)
            }
            compose.onNodeWithTag("ExportLogButton").assertIsDisplayed()
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }
}
