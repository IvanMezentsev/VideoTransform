package com.example.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.app.model.ExperimentScenario
import com.example.app.processing.Interpolation
import com.example.app.processing.SelectionMode
import com.example.videotransform.ui.theme.VideoTransformTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DashboardUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun sourceScenarioAndAlgorithmsAreConnectedToState() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        var state by mutableStateOf(DashboardState())
        compose.setContent {
            VideoTransformTheme {
                ResearchScreen(state,
                    onConfig = { state = state.copy(config = it) },
                    onScenario = { state = state.copy(config = state.config.copy(scenario = it)) },
                    onAlgorithms = { state = state.copy(controls = state.controls.copy(settings = it)) },
                    onRun = {}, onSave = {})
            }
        }
        compose.onNodeWithTag("Dashboard").performScrollToNode(hasTestTag("Source.FILE"))
        compose.onNodeWithTag("Source.FILE").performClick()
        compose.onNodeWithText("Вбудовані відео").assertIsDisplayed()
        compose.onNodeWithTag("PickVideoFile").assertDoesNotExist()
        compose.onNodeWithText("Застосувати ім’я").assertDoesNotExist()
        compose.onNodeWithText("s1_video.mp4").assertDoesNotExist()
        compose.onNodeWithText("S3").performClick()
        compose.runOnIdle {
            assertEquals(SourceChoice.FILE, state.config.source)
            assertEquals(ExperimentScenario.S3, state.config.scenario)
        }
        compose.onNodeWithTag("Dashboard").performScrollToNode(hasTestTag("Variant.PERSPECTIVE"))
        compose.onNodeWithTag("Variant.PERSPECTIVE").performClick()
        compose.runOnIdle { assertEquals(com.example.app.data.SimulatorVariant.PERSPECTIVE, state.config.variant) }
        compose.onNodeWithTag("Dashboard").performScrollToNode(hasText("S3 · Проєктивне"))
        compose.onNodeWithText("S3 · Проєктивне").assertIsDisplayed()
        compose.onNodeWithTag("Dashboard").performScrollToNode(hasTestTag("QualityComparisonSwitch"))
        compose.onNodeWithTag("QualityComparisonSwitch").performClick()
        compose.runOnIdle { assertTrue(state.config.compareLanczos) }
        compose.onNodeWithText("MSE").assertIsDisplayed()
        compose.onNodeWithTag("QualityComparisonSwitch").performClick()
        compose.onNodeWithText("MSE").assertDoesNotExist()
        compose.onNodeWithText("Швидкість робота · заданий параметр", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("Dashboard").performScrollToNode(hasText("Ручний"))
        compose.onNodeWithText("Ручний").performClick()
        compose.onNodeWithTag("Dashboard").performScrollToNode(hasText("Nearest"))
        compose.onNodeWithText("Nearest").performClick()
        compose.runOnIdle {
            assertEquals(SelectionMode.MANUAL, state.controls.settings.mode)
            assertEquals(Interpolation.NEAREST, state.controls.settings.manualInterpolation)
        }
    }
}
