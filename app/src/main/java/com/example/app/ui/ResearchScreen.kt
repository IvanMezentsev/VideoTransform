package com.example.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.app.data.SimulatorVariant
import com.example.app.model.ExperimentScenario
import com.example.app.model.LocalizationStatus
import com.example.app.processing.Interpolation
import com.example.app.processing.GeometryRequirement
import com.example.app.processing.ProcessingDecision
import com.example.app.processing.OpenCvRuntime
import com.example.app.processing.OrientationMode
import com.example.app.processing.SelectionMode
import com.example.app.processing.SelectionSettings
import com.example.app.processing.TransformType
import java.util.Locale

@Composable
fun ResearchScreen(
    state: DashboardState,
    onConfig: (DashboardConfig) -> Unit,
    onScenario: (ExperimentScenario) -> Unit,
    onAlgorithms: (SelectionSettings) -> Unit,
    onRun: () -> Unit,
    onSave: () -> Unit,
    onExport: () -> Unit = {}
) {
    Scaffold { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets).testTag("Dashboard"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item {
                Column(Modifier.widthIn(max = 960.dp).fillMaxWidth()) {
                    Text("VIDEO TRANSFORM LAB", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary)
                    Text("Панель дослідження", style = MaterialTheme.typography.headlineMedium)
                    Text(state.status, style = MaterialTheme.typography.bodyMedium)
                }
            }
            item {
                Card(Modifier.widthIn(max = 960.dp).fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF101822)),
                        contentAlignment = Alignment.Center) {
                        val bitmap = state.frame?.bitmap
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = "Оброблений кадр ${state.frame.record.frameId}",
                                modifier = Modifier.fillMaxSize().testTag("VideoPreview"),
                                contentScale = ContentScale.Fit
                            )
                        } else {
                            Text("Відеоперегляд\nОберіть джерело та натисніть «Запустити»",
                                color = Color.White, modifier = Modifier.padding(24.dp))
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${state.config.scenario.name} · ${state.config.variant.displayName()}", style = MaterialTheme.typography.labelLarge)
                        Text(state.frame?.let { "Кадр ${it.record.frameId} · ${it.count} оброблено" } ?: "Очікування кадрів")
                    }
                }
            }
            item {
                Row(Modifier.widthIn(max = 960.dp).fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onRun, enabled = OpenCvRuntime.isReady,
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("RunButton")) {
                        Text(if (state.requested) "Зупинити" else "Запустити", textAlign = TextAlign.Center)
                    }
                    OutlinedButton(onClick = onSave,
                        enabled = state.frame != null && !state.saving,
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("SaveButton")) {
                        Text(if (state.saving) "Збереження…" else "Зберегти лог експерименту", textAlign = TextAlign.Center)
                    }
                }
            }
            state.error?.let { error ->
                item {
                    Text(error, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.widthIn(max = 960.dp).fillMaxWidth().testTag("DashboardError"))
                }
            }
            state.savedPath?.let { path ->
                item {
                    Column(Modifier.widthIn(max = 960.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Лог збережено: ${java.io.File(path).name}", modifier = Modifier.testTag("SavedPath"))
                        OutlinedButton(onClick = onExport, enabled = !state.exporting && !state.saving,
                            modifier = Modifier.testTag("ExportLogButton")) {
                            Text(if (state.exporting) "Експорт…" else "Експортувати CSV і протокол (ZIP)")
                        }
                        state.exportMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            item { Telemetry(state.frame) }
            item { ImageQualityPanel(state, onConfig) }
            item { LocalizationPanel(state, onConfig) }
            item { SourceControls(state.config, onConfig, onScenario) }
            item { OrientationControls(state.config, state.frame?.record, onConfig) }
            item { AlgorithmControls(state.controls, state.frame?.record?.selectionDecision, onAlgorithms) }
            item { GeometryControls(state.config, onConfig) }
        }
    }
}

@Composable
private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.widthIn(max = 960.dp).fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Telemetry(frame: DashboardFrame?) {
    val record = frame?.record
    val resources = record?.resources
    Panel("Телеметрія наживо") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Metric("FPS", number(resources?.fps, 1))
            Metric("Processing time", "${number(record?.processingTimeMs)} ms")
            Metric("RAM · PSS", "${number(resources?.processRamBytes?.div(1024.0 * 1024), 1)} MiB")
            Metric("CPU · процес", "${number(resources?.processCpuPercent, 1)} %")
        }
        if (frame != null) {
            Text("Оцінювання/лог: ${number(frame.evaluationTimeMs)} ms · Перегляд: ${number(frame.previewTimeMs)} ms",
                style = MaterialTheme.typography.bodySmall)
            Text("Обробка після декодування: ${number(frame.callbackTimeMs)} ms · RAM оновлюється раз на секунду",
                style = MaterialTheme.typography.bodySmall)
        }
        record?.geometryEvaluation?.let { geometry ->
            Text("Похибка корекції проти GT: ${number(geometry.rmsePx, 2)} px · точок: ${geometry.samples}",
                style = MaterialTheme.typography.bodySmall)
        }
        record?.let {
            val geometryLabel = if (it.selectionDecision?.mode == SelectionMode.AUTOMATIC &&
                it.selectionDecision.geometry == GeometryRequirement.NONE) "Без корекції (тотожне)"
                else it.transform.displayName()
            Text("$geometryLabel · ${it.interpolation.displayName()}",
                style = MaterialTheme.typography.labelLarge)
            Text("Зміна кадру: ${number(frame.frameChange, 3)} · timestamp: ${it.timestampUs} µs",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ImageQualityPanel(state: DashboardState, onConfig: (DashboardConfig) -> Unit) {
    val config = state.config
    Panel("Метрики якості зображення") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Порівнювати з Lanczos4", modifier = Modifier.weight(1f))
            Switch(checked = config.compareLanczos, enabled = !config.compareBaseline,
                onCheckedChange = { onConfig(config.copy(compareLanczos = it)) },
                modifier = Modifier.testTag("QualityComparisonSwitch"))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Порівнювати з вихідним кадром", modifier = Modifier.weight(1f))
            Switch(checked = config.compareBaseline,
                enabled = !config.compareLanczos && config.source == SourceChoice.FILE && config.fileUri == null,
                onCheckedChange = { onConfig(config.copy(compareBaseline = it)) },
                modifier = Modifier.testTag("BaselineComparisonSwitch"))
        }
        if (config.compareLanczos || config.compareBaseline) {
            Text(if (config.compareLanczos)
                "Порівняння з Lanczos4 для тієї самої геометрії; це не незалежний Ground Truth."
            else "Порівняння з кадром baseline того самого сценарію. Оцінюється весь кадр, включно з краями; зміна орієнтації та стиснення можуть впливати на метрики.",
                style = MaterialTheme.typography.bodySmall)
            val quality = state.frame?.record?.quality
            FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Metric("MSE", number(quality?.mse, 4))
                Metric("PSNR", "${number(quality?.psnr)} dB")
                Metric("SSIM · global", number(quality?.ssim, 4))
                Metric("AMBE", number(quality?.ambe, 4))
                Metric("NCC", number(quality?.ncc, 4))
            }
        } else {
            Text(if (config.source == SourceChoice.NETWORK) "Порівняння з вихідним кадром доступне для вбудованих відео."
                else "Розрахунок метрик якості вимкнено.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun LocalizationPanel(state: DashboardState, onConfig: (DashboardConfig) -> Unit) {
    val config = state.config
    val supported = config.source == SourceChoice.NETWORK || (config.source == SourceChoice.FILE && config.fileUri == null)
    val evaluation = state.frame?.record?.poseEvaluation
    Panel("Локалізація робота") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Оцінювати позицію за картою", modifier = Modifier.weight(1f))
            Switch(checked = config.localizationEnabled, enabled = supported,
                onCheckedChange = { onConfig(config.copy(localizationEnabled = it)) })
        }
        if (!supported) {
            Text("Для власного файлу карта й Ground Truth не підключені; автоматичне визначення геометрії недоступне.",
                style = MaterialTheme.typography.bodySmall)
        } else if (!config.localizationEnabled) {
            Text("Локалізацію вимкнено.", style = MaterialTheme.typography.bodySmall)
        } else if (evaluation == null) {
            Text("Очікування кадру та побудова індексу карти…", style = MaterialTheme.typography.bodySmall)
        } else {
            val result = evaluation.localization
            Text(when (result.status) {
                LocalizationStatus.SUCCESS -> "Позицію знайдено"
                LocalizationStatus.NO_FEATURES -> "Не знайдено ознак кадру"
                LocalizationStatus.INSUFFICIENT_MATCHES -> "Недостатньо відповідностей з картою"
                LocalizationStatus.UNRELIABLE -> "Ненадійний результат локалізації"
                LocalizationStatus.UNAVAILABLE -> "Локалізація недоступна"
            })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Metric("Похибка позиції", "${number(evaluation.positionErrorM, 3)} м")
                Metric("Похибка кута", "${number(evaluation.angleErrorDegrees, 2)}°")
                Metric("Локалізація", "${number(result.durationMs, 1)} ms")
            }
            Text("Оцінка: x=${number(result.pose?.x, 1)}, y=${number(result.pose?.y, 1)} px · " +
                "θ=${number(result.pose?.theta?.times(180.0 / kotlin.math.PI), 1)}°")
            Text("Ground Truth: x=${number(evaluation.truth?.pose?.x, 1)}, y=${number(evaluation.truth?.pose?.y, 1)} px · " +
                "θ=${number(evaluation.truth?.pose?.theta?.times(180.0 / kotlin.math.PI), 1)}°",
                style = MaterialTheme.typography.bodySmall)
            Text("Збіги: ${result.matches} · підтверджено: ${result.inliers}. Попередній метод ORB/RANSAC.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Metric(label: String, value: String) {
    Column(Modifier.widthIn(min = 100.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun SourceControls(
    config: DashboardConfig,
    onConfig: (DashboardConfig) -> Unit,
    onScenario: (ExperimentScenario) -> Unit
) {
    Panel("Джерело та сценарій") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SourceChoice.entries.forEach { source ->
                FilterChip(selected = config.source == source,
                    onClick = { onConfig(config.copy(source = source, compareBaseline = if (source == SourceChoice.NETWORK) false else config.compareBaseline)) },
                    label = { Text(if (source == SourceChoice.NETWORK) "Мережа" else "Вбудовані відео") },
                    modifier = Modifier.testTag("Source.${source.name}"))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ExperimentScenario.entries.forEach { scenario ->
                FilterChip(selected = config.scenario == scenario,
                    onClick = { onScenario(scenario) }, label = { Text(scenario.name) })
            }
        }
        Text("Варіант сценарію", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SimulatorVariant.entries.forEach { variant ->
                FilterChip(selected = config.variant == variant,
                    onClick = { onConfig(config.copy(variant = variant, fileUri = null, fileName = null)) },
                    label = { Text(variant.displayName()) }, modifier = Modifier.testTag("Variant.${variant.name}"))
            }
        }
        if (config.source == SourceChoice.NETWORK) {
            Text((config.videoSource() as com.example.app.data.VideoSource.HttpMjpeg).url,
                style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !config.networkRealtime, onClick = { onConfig(config.copy(networkRealtime = false)) },
                    label = { Text("Усі кадри") })
                FilterChip(selected = config.networkRealtime, onClick = { onConfig(config.copy(networkRealtime = true)) },
                    label = { Text("Реальний час") })
            }
            Text("Реальний час може пропускати кадри; кут береться з накопиченої телеметрії.",
                style = MaterialTheme.typography.bodySmall)
        } else {
            Text("Вбудоване відео: ${config.demoAsset}", style = MaterialTheme.typography.bodySmall)
        }
        Text("Зміна джерела або сценарію відкриває новий експеримент.",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun OrientationControls(
    config: DashboardConfig,
    record: com.example.app.evaluation.ExperimentRecord?,
    onConfig: (DashboardConfig) -> Unit
) {
    val supported = config.source == SourceChoice.NETWORK || (config.source == SourceChoice.FILE && config.fileUri == null)
    Panel("Орієнтація робота") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OrientationMode.entries.forEach { mode ->
                FilterChip(selected = config.orientationMode == mode,
                    enabled = supported || mode == OrientationMode.VISUAL,
                    onClick = { onConfig(config.copy(orientationMode = mode)) },
                    modifier = Modifier.testTag("Orientation.${mode.name}"),
                    label = { Text(when (mode) {
                        OrientationMode.VISUAL -> "За кадром"
                        OrientationMode.IDEAL_GROUND_TRUTH -> "Ідеальна θ (GT)"
                        OrientationMode.INTEGRATED_ANGULAR_VELOCITY -> "Інтегрувати w"
                    }) })
            }
        }
        Text(if (supported)
            "Корекція орієнтації діє в адаптивному режимі. Ідеальна θ використовує Ground Truth як датчик; інтегрування — точну w симулятора та відому початкову орієнтацію. Зміна режиму починає новий експеримент."
        else "Для власного файлу синхронізована телеметрія недоступна.",
            style = MaterialTheme.typography.bodySmall)
        if (record?.orientationReferenceRadians != null) {
            Text("Орієнтація: ${number(record.orientationReferenceRadians * 180.0 / kotlin.math.PI, 2)}° · похибка відносно GT: ${number(record.orientationErrorDegrees, 3)}°",
                style = MaterialTheme.typography.bodySmall)
        } else if (record?.orientationStatus == "UNAVAILABLE") {
            Text("Орієнтація недоступна.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun AlgorithmControls(
    controls: LiveControls,
    decision: ProcessingDecision?,
    onAlgorithms: (SelectionSettings) -> Unit
) {
    val settings = controls.settings
    Panel("Алгоритми") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectionMode.entries.forEach { mode ->
                FilterChip(selected = settings.mode == mode,
                    onClick = { onAlgorithms(settings.copy(mode = mode)) },
                    label = { Text(if (mode == SelectionMode.AUTOMATIC) "Адаптивний" else "Ручний") })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TransformType.entries.forEach { type ->
                FilterChip(selected = settings.manualTransform == type,
                    enabled = settings.mode == SelectionMode.MANUAL,
                    onClick = { onAlgorithms(settings.copy(manualTransform = type)) },
                    label = { Text(type.displayName()) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Interpolation.entries.forEach { interpolation ->
                FilterChip(selected = settings.manualInterpolation == interpolation,
                    enabled = settings.mode == SelectionMode.MANUAL,
                    onClick = { onAlgorithms(settings.copy(manualInterpolation = interpolation)) },
                    label = { Text(interpolation.displayName()) })
            }
        }
        if (settings.mode == SelectionMode.AUTOMATIC) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Дозволити Bicubic/Lanczos4 в автовиборі", modifier = Modifier.weight(1f))
                Switch(checked = settings.automaticMaxInterpolation == Interpolation.LANCZOS4,
                    onCheckedChange = { onAlgorithms(settings.copy(automaticMaxInterpolation =
                        if (it) Interpolation.LANCZOS4 else Interpolation.BILINEAR)) })
            }
        }
        if (settings.mode == SelectionMode.AUTOMATIC) {
            val observed = decision?.inputs?.observedGeometry
            Text(if (decision == null) "Очікування оцінки геометрії…"
                else if (observed == null) "Геометрію не визначено: недостатньо відповідностей або немає карти; застосовано тотожну матрицю."
                else "Автооцінка за картою: афінне відхилення ${number(observed.affineDeviationPx, 1)} px · перспективне ${number(observed.perspectiveDeviationPx, 1)} px",
                style = MaterialTheme.typography.bodySmall)
            Text("Порогова оцінка експериментальна. Поворот можна уточнювати вибраним джерелом орієнтації; зсув залишається неоднозначним.",
                style = MaterialTheme.typography.bodySmall)
        }
        val telemetry = decision?.inputs?.telemetry
        Text(if (telemetry != null)
            "Телеметрія симулятора: v=${number(telemetry.linearMetersPerSecond, 2)} м/с · w=${number(telemetry.angularRadiansPerSecond, 2)} рад/с"
            else if (decision != null) "Телеметрія швидкості недоступна для цього джерела."
            else "Очікування телеметрії…", style = MaterialTheme.typography.bodySmall)
        if (decision != null) {
            Text("Корекція: ${when (decision.geometry) {
                GeometryRequirement.NONE -> "відсутня (тотожна матриця)"
                GeometryRequirement.AFFINE -> "афінна"
                GeometryRequirement.PERSPECTIVE -> "проєктивна"
            }} · інтерполяція: ${decision.interpolation.displayName()}")
            Text("Рух: ${number(decision.motion, 2)} · навантаження: ${number(decision.inputs.systemLoad, 2)} · тиск: ${number(decision.pressure, 2)}",
                style = MaterialTheme.typography.bodySmall)
            Text("Причина вибору: ${when (decision.reason) {
                "MANUAL" -> "ручний режим"
                "HYSTERESIS" -> "гістерезис проти частих перемикань"
                "QUALITY_CAP" -> "обмеження якості інтерполяції"
                "PRESSURE_CRITICAL" -> "критичний показник руху або навантаження"
                "PRESSURE_HIGH" -> "високий показник руху або навантаження"
                "PRESSURE_MEDIUM" -> "середній показник руху або навантаження"
                else -> "низький показник руху та навантаження"
            }}", style = MaterialTheme.typography.bodySmall)
        }
        Text("Пороги експериментальні. Для інших джерел використовуються зміна кадру та навантаження; швидкість не вигадується.",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun GeometryControls(config: DashboardConfig, onConfig: (DashboardConfig) -> Unit) {
    var rotation by remember(config.rotationDegrees) { mutableFloatStateOf(config.rotationDegrees) }
    var perspective by remember(config.perspective) { mutableFloatStateOf(config.perspective) }
    var scale by remember(config.scale) { mutableFloatStateOf(config.scale) }
    var translationX by remember(config.translationX) { mutableFloatStateOf(config.translationX) }
    var translationY by remember(config.translationY) { mutableFloatStateOf(config.translationY) }
    Panel("Геометрія тесту") {
        Text("Афінне перетворення", style = MaterialTheme.typography.titleSmall)
        Text("Обертання: ${number(rotation.toDouble(), 1)}°")
        Slider(value = rotation, onValueChange = { rotation = it }, valueRange = -180f..180f,
            onValueChangeFinished = { onConfig(config.copy(rotationDegrees = rotation)) })
        Text("Масштаб: ${number(scale.toDouble(), 2)}×")
        Slider(value = scale, onValueChange = { scale = it }, valueRange = 0.25f..3f,
            onValueChangeFinished = { onConfig(config.copy(scale = scale)) })
        Text("Зміщення X: ${number(translationX * 100.0, 1)}% ширини (праворуч +)")
        Slider(value = translationX, onValueChange = { translationX = it }, valueRange = -1f..1f,
            onValueChangeFinished = { onConfig(config.copy(translationX = translationX)) })
        Text("Зміщення Y: ${number(translationY * 100.0, 1)}% висоти (вниз +)")
        Slider(value = translationY, onValueChange = { translationY = it }, valueRange = -1f..1f,
            onValueChangeFinished = { onConfig(config.copy(translationY = translationY)) })
        OutlinedButton(onClick = {
            onConfig(config.copy(rotationDegrees = 0f, scale = 1f, translationX = 0f, translationY = 0f))
        }) { Text("Скинути афінні параметри") }
        HorizontalDivider()
        Text("Проєктивне перетворення", style = MaterialTheme.typography.titleSmall)
        Text("Проєктивний коефіцієнт: ${number(perspective.toDouble(), 2)}")
        Slider(value = perspective, onValueChange = { perspective = it }, valueRange = 0f..0.3f,
            onValueChangeFinished = { onConfig(config.copy(perspective = perspective)) })
        Text("Афінне: обертання і масштабування навколо центру, потім зміщення. Проєктивне використовує лише свій коефіцієнт. Розмір кадру зберігається; краї можуть обрізатися. Зміна геометрії починає новий експеримент.",
            style = MaterialTheme.typography.bodySmall)
    }
}

internal fun number(value: Double?, digits: Int = 2): String = when {
    value == null || value.isNaN() -> "—"
    value == Double.POSITIVE_INFINITY -> "∞"
    value == Double.NEGATIVE_INFINITY -> "−∞"
    else -> String.format(Locale.US, "%.${digits}f", value)
}

private fun SimulatorVariant.displayName() = when (this) {
    SimulatorVariant.BASELINE -> "Без спотворення"
    SimulatorVariant.AFFINE -> "Афінне"
    SimulatorVariant.PERSPECTIVE -> "Проєктивне"
    SimulatorVariant.DYNAMIC -> "Змінне"
}

private fun TransformType.displayName() = if (this == TransformType.AFFINE) "Афінне" else "Проєктивне"
private fun Interpolation.displayName() = when (this) {
    Interpolation.NEAREST -> "Nearest"
    Interpolation.BILINEAR -> "Bilinear"
    Interpolation.BICUBIC -> "Bicubic"
    Interpolation.LANCZOS4 -> "Lanczos4"
}
