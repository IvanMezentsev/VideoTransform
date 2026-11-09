package com.example.app.data

import com.example.app.model.VideoFrame
import kotlinx.coroutines.flow.Flow
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

sealed interface VideoSource {
    data class HttpMjpeg(val url: String) : VideoSource
    data class Asset(val path: String) : VideoSource
}

/**
 * Future MJPEG/asset decoders implement this contract.
 * Emit on an IO dispatcher, propagate cancellation, close network responses on completion.
 * Ownership transfers to the collector only when emit succeeds; otherwise release the frame.
 * Avoid buffering native Mats without an explicit disposal policy.
 */
interface FrameSource {
    fun frames(source: VideoSource): Flow<VideoFrame>
}

object StreamingClient {
    fun create(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}
