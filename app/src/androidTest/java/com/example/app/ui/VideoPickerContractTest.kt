package com.example.app.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.videotransform.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoPickerContractTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun fileButtonLaunchesSystemDocumentPickerAndHandlesCancellation() {
        compose.activityRule.scenario.onActivity {
            it.setShowWhenLocked(true)
            it.setTurnScreenOn(true)
            it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val filter = IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("*/*")
        }
        // Intercept the external picker so the test remains independent of phone files.
        val monitor = instrumentation.addMonitor(
            filter, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true
        )
        try {
            compose.onNodeWithTag("Dashboard").performScrollToNode(hasTestTag("Source.FILE"))
            compose.onNodeWithTag("Source.FILE").performClick()
            compose.onNodeWithTag("PickVideoFile").performClick()
            compose.runOnIdle { assertEquals(1, monitor.hits) }
            compose.onNodeWithText("Демо: s2_baseline_video.mp4").assertIsDisplayed()
            compose.onNodeWithTag("Dashboard").performScrollToNode(hasTestTag("RunButton"))
            compose.onNodeWithTag("RunButton").assertIsEnabled()
            compose.onNodeWithTag("RunButton").performClick()
            try {
                compose.waitUntil(timeoutMillis = 60_000) {
                    compose.onAllNodesWithTag("VideoPreview").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("VideoPreview").assertExists()
            } finally {
                compose.onNodeWithTag("RunButton").performClick()
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }
}
