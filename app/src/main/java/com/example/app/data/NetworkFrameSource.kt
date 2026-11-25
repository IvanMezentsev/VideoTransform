package com.example.app.data

import android.os.SystemClock
import com.example.app.model.FrameMetadata
import com.example.app.model.VideoFrame
import com.example.app.processing.OpenCvRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.opencv.core.Mat
import org.opencv.core.CvType
import org.opencv.imgcodecs.Imgcodecs
import java.io.IOException

class NetworkFrameSource(
    private val client: OkHttpClient = StreamingClient.create()
) : FrameSource {
    override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) {
        require(source is VideoSource.HttpMjpeg)
        withContext(Dispatchers.IO) {
            check(OpenCvRuntime.isReady) { "OpenCV is unavailable" }
            coroutineScope {
                val call = client.newCall(Request.Builder().url(source.url).build())
                // Cancels blocked execute/read immediately when the collection is cancelled.
                val cancellation = launch(Dispatchers.Unconfined) {
                    try { awaitCancellation() } finally { call.cancel() }
                }
                val encoded = Mat()
                try {
                    call.execute().use { response ->
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        val body = response.body ?: throw IOException("Empty response body")
                        val parser = MjpegParser(body.source(), MjpegParser.boundary(response.header("Content-Type")))
                        val originNs = SystemClock.elapsedRealtimeNanos()
                        val datasetId = response.header("X-Dataset-Id")
                        if (source.url.contains("/api/scenarios/") && datasetId == null)
                            throw IOException("Server does not provide v8 stream metadata")
                        val protocol = if (datasetId != null) NetworkFrameProtocol(
                            datasetId,
                            response.header("X-Stream-Id") ?: throw IOException("Missing stream ID"),
                            response.header("X-Stream-Mode") ?: throw IOException("Missing stream mode"),
                            response.header("X-Frame-Count")?.toIntOrNull() ?: throw IOException("Missing frame count")
                        ) else null
                        var frameId = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val part = parser.nextPart() ?: break
                            if (protocol != null && part.headers["content-length"] == null)
                                throw IOException("Missing Content-Length in v8 stream")
                            val bytes = part.jpeg
                            val metadata = protocol?.decode(part.headers) ?: FrameMetadata(
                                frameId++, (SystemClock.elapsedRealtimeNanos() - originNs) / 1000
                            )
                            encoded.create(1, bytes.size, CvType.CV_8UC1)
                            encoded.put(0, 0, bytes)
                            // Java imdecode returns an owned Mat; release after the borrowed callback.
                            val pixels = Imgcodecs.imdecode(encoded, Imgcodecs.IMREAD_COLOR)
                            VideoFrame(pixels, metadata).use { frame ->
                                if (pixels.empty()) throw IOException("JPEG decoding failed")
                                currentCoroutineContext().ensureActive()
                                onFrame(frame)
                            }
                        }
                        protocol?.verifyComplete()
                    }
                } finally {
                    encoded.release()
                    cancellation.cancel()
                    call.cancel()
                }
            }
        }
    }
}
