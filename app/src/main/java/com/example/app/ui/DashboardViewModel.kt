package com.example.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Job
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.app.model.ExperimentScenario
import com.example.app.processing.OpenCvRuntime
import com.example.app.processing.SelectionSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DashboardViewModel(application: Application) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow(DashboardState())
    val state = mutableState.asStateFlow()
    private val configuration = MutableStateFlow(DashboardConfig())
    private val requested = MutableStateFlow(false)
    private val visible = MutableStateFlow(false)
    private var session: DashboardSession? = null
    private var fileSelection: Job? = null

    init {
        viewModelScope.launch {
            combine(configuration, requested, visible) { config, running, foreground ->
                Triple(config, running, foreground)
            }.collectLatest { (config, running, foreground) ->
                if (!running || !foreground) return@collectLatest
                val previous = session
                val current = withContext(Dispatchers.IO) {
                    DashboardSession(application, config, { mutableState.value.controls })
                }
                session = current
                previous?.discard()
                mutableState.update { it.copy(frame = null, error = null, status = "Підключення до джерела…") }
                try {
                    current.run { frame ->
                        mutableState.update { it.copy(frame = frame, status = "Обробка відео", error = null) }
                    }
                    requested.value = false
                    mutableState.update { it.copy(requested = false, status = "Відео завершено") }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    requested.value = false
                    mutableState.update { it.copy(requested = false, error = error.message ?: "Помилка обробки", status = "Експеримент зупинено") }
                }
            }
        }
    }

    fun setVisible(value: Boolean) {
        visible.value = value
        if (!value && requested.value) mutableState.update { it.copy(status = "Призупинено у фоні") }
    }

    fun toggleRunning() {
        if (!OpenCvRuntime.isReady) {
            mutableState.update { it.copy(error = "OpenCV недоступний") }
            return
        }
        requested.value = !requested.value
        mutableState.update { it.copy(requested = requested.value, error = null,
            status = if (requested.value) "Запуск…" else "Зупинено") }
    }

    fun configure(config: DashboardConfig) {
        mutableState.update { it.copy(config = config, error = null) }
        configuration.value = config
    }

    fun selectFile(uri: Uri) {
        fileSelection?.cancel()
        fileSelection = viewModelScope.launch {
            try {
                val name = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    try {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        // Some providers offer only a transient grant, usable for this session.
                    }
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                    } ?: "Відеофайл"
                }
                configure(mutableState.value.config.copy(
                    source = SourceChoice.FILE, fileUri = uri.toString(), fileName = name
                ))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.update { it.copy(error = "Не вдалося відкрити файл: ${error.message}") }
            }
        }
    }

    fun selectScenario(scenario: ExperimentScenario) {
        fileSelection?.cancel()
        configure(mutableState.value.config.selectDemo(scenario))
    }

    fun algorithms(settings: SelectionSettings) {
        mutableState.update { it.copy(controls = it.controls.copy(settings = settings)) }
    }

    fun speed(value: Float) {
        mutableState.update { it.copy(controls = it.controls.copy(robotSpeed = value.coerceIn(0f, 1f))) }
    }

    fun saveLog() {
        val current = session ?: return
        if (mutableState.value.saving) return
        mutableState.update { it.copy(saving = true, savedPath = null, error = null) }
        viewModelScope.launch {
            try {
                val file = current.saveSnapshot()
                mutableState.update { it.copy(savedPath = file.absolutePath) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.update { it.copy(error = error.message ?: "Не вдалося зберегти CSV") }
            } finally {
                mutableState.update { it.copy(saving = false) }
            }
        }
    }
}
