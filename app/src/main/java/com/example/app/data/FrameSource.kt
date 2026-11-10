package com.example.app.data

import com.example.app.model.ExperimentScenario
import com.example.app.model.VideoFrame
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

sealed interface VideoSource {
    data class HttpMjpeg(
        val url: String = "http://192.168.0.104:5050/video_feed/S2"
    ) : VideoSource {
        companion object {
            fun forScenario(scenario: ExperimentScenario) =
                HttpMjpeg("http://192.168.0.104:5050/video_feed/${scenario.name}")
        }
    }
    data class Asset(val path: String, val realtime: Boolean = true) : VideoSource
    /** A content URI granted through the Android document picker. */
    data class Document(val uri: String, val realtime: Boolean = true) : VideoSource
    /** Absolute path to an app-readable file, including context.filesDir. */
    data class LocalFile(val path: String, val realtime: Boolean = true) : VideoSource
}

/**
 * Callback receives a borrowed BGR Mat, valid only until callback returns.
 * Readers close each frame even on cancellation. Clone pixels if retaining them.
 * Callback is sequential and runs on IO; it provides backpressure without queued native Mats.
 */
interface FrameSource {
    suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit)
}

object StreamingClient {
    fun create(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}
