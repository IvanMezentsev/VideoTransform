package com.example.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.app.model.ExperimentScenario

@Composable
fun ResearchScreen(openCvReady: Boolean) {
    var selected by rememberSaveable { mutableStateOf(ExperimentScenario.S1) }
    Scaffold(modifier = Modifier.fillMaxSize()) { insets ->
        Column(
            modifier = Modifier.padding(insets).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Геометричні перетворення відео", style = MaterialTheme.typography.headlineSmall)
            Text(if (openCvReady) "OpenCV: готовий" else "OpenCV: помилка ініціалізації")
            Text("Сценарій дослідження")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExperimentScenario.entries.forEach { scenario ->
                    FilterChip(
                        selected = selected == scenario,
                        onClick = { selected = scenario },
                        label = { Text(scenario.name) }
                    )
                }
            }
            Text("Відео: джерело ще не підключено")
            Text("MSE / PSNR / SSIM / AMBE / NCC: —")
            Text("CPU / RAM / FPS: —")
            Text("Обрано ${selected.name}. Протокол сценарію ще не налаштовано.")
        }
    }
}
