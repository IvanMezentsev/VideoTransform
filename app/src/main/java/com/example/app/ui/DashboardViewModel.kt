package com.example.app.ui

import android.app.Application
import android.net.Uri
import com.example.app.evaluation.writeExperimentArchive
import java.io.File
import java.io.IOException
import android.util.Log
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
                    Log.e("VideoTransform", "Experiment failed", error)
                    val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                    mutableState.update { it.copy(requested = false, error = detail, status = "Експеримент зупинено") }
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

    fun selectScenario(scenario: ExperimentScenario) {
        configure(mutableState.value.config.selectDemo(scenario))
    }

    fun algorithms(settings: SelectionSettings) {
        mutableState.update { it.copy(controls = it.controls.copy(settings = settings)) }
    }

    fun exportLog(destination: Uri) {
        val path = mutableState.value.savedPath ?: return
        if (mutableState.value.exporting) return
        mutableState.update { it.copy(exporting = true, error = null, exportMessage = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = getApplication<Application>().contentResolver.openOutputStream(destination, "w")
                        ?: throw IOException("Не вдалося відкрити файл для запису")
                    stream.use { writeExperimentArchive(File(path), it) }
                }
                mutableState.update { it.copy(exportMessage = "Архів CSV і JSON збережено у вибраному місці") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.update { it.copy(error = "Не вдалося експортувати архів: ${error.message ?: error.javaClass.simpleName}") }
            } finally {
                mutableState.update { it.copy(exporting = false) }
            }
        }
    }

    fun saveLog() {
        val current = session ?: return
        if (mutableState.value.saving) return
        mutableState.update { it.copy(saving = true, error = null, exportMessage = null) }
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
