package com.example.app.data

import android.content.Context
import com.example.app.model.ExperimentScenario
import com.example.app.model.VideoFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

sealed interface ReceptionStatus {
    data object Idle : ReceptionStatus
    data class Reading(val source: VideoSource) : ReceptionStatus
    data class Completed(val source: VideoSource) : ReceptionStatus
    data class Failed(val source: VideoSource, val cause: Exception) : ReceptionStatus
}

class VideoSourceRepository(
    private val network: FrameSource,
    private val local: FrameSource
) {
    constructor(context: Context) : this(NetworkFrameSource(), LocalFrameSource(context))

    private data class Selection(val source: VideoSource?, val revision: Long = 0)
    private val selection = MutableStateFlow(Selection(VideoSource.HttpMjpeg()))
    private val mutableStatus = MutableStateFlow<ReceptionStatus>(ReceptionStatus.Idle)
    val status = mutableStatus.asStateFlow()
    private val collecting = AtomicBoolean(false)

    /** Every call restarts the source, including retry of the same URL after failure/EOF. */
    fun select(source: VideoSource) {
        selection.update { Selection(source, it.revision + 1) }
    }

    fun selectScenario(scenario: ExperimentScenario) = select(VideoSource.HttpMjpeg.forScenario(scenario))

    fun stop() {
        selection.update { Selection(null, it.revision + 1) }
    }

    /**
     * Call from a lifecycle-owned coroutine. Source changes cancel and join the previous
     * reader before starting another. Errors are exposed through status; selection stays live.
     * onFrame borrows pixels and runs on IO. Processing must finish before it returns.
     * No frames are queued or shared across collectors. Callback exceptions propagate.
     */
    suspend fun collectFrames(onFrame: suspend (VideoFrame) -> Unit) {
        check(collecting.compareAndSet(false, true)) { "Only one frame collector is supported" }
        try {
            selection.collectLatest { selected ->
                val source = selected.source
                if (source == null) {
                    mutableStatus.value = ReceptionStatus.Idle
                    return@collectLatest
                }
                mutableStatus.value = ReceptionStatus.Reading(source)
                var callbackFailure: Throwable? = null
                try {
                    val reader = if (source is VideoSource.HttpMjpeg) network else local
                    reader.read(source) { frame ->
                        try { onFrame(frame) } catch (error: Throwable) {
                            callbackFailure = error
                            throw error
                        }
                    }
                    mutableStatus.value = ReceptionStatus.Completed(source)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (callbackFailure != null) throw error
                    mutableStatus.value = ReceptionStatus.Failed(source, error)
                }
            }
        } finally {
            mutableStatus.value = ReceptionStatus.Idle
            collecting.set(false)
        }
    }
}
