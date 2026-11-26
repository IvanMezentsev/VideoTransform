package com.example.app.data

import android.os.SystemClock
import com.example.app.model.FrameMetadata
import com.example.app.model.VideoFrame
import com.example.app.processing.OpenCvRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.opencv.core.Mat
import org.opencv.core.CvType
import org.opencv.imgcodecs.Imgcodecs
import java.io.IOException

/** Reads compressed frames independently from the sequential processing callback. */
class NetworkFrameSource(
    private val client: OkHttpClient = StreamingClient.create()
) : FrameSource {
    private data class PendingFrame(val bytes: ByteArray, val metadata: FrameMetadata, val permits: Int)

    override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) {
        require(source is VideoSource.HttpMjpeg)
        withContext(Dispatchers.IO) {
            check(OpenCvRuntime.isReady) { "OpenCV is unavailable" }
            coroutineScope {
                val call = client.newCall(Request.Builder().url(source.url).build())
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
                        val streamMode = response.header("X-Stream-Mode")
                        val protocol = if (datasetId != null) NetworkFrameProtocol(
                            datasetId,
                            response.header("X-Stream-Id") ?: throw IOException("Missing stream ID"),
                            streamMode ?: throw IOException("Missing stream mode"),
                            response.header("X-Frame-Count")?.toIntOrNull() ?: throw IOException("Missing frame count")
                        ) else null
                        val realtime = streamMode == "realtime"
                        // In all mode, buffer at most 16 MiB in 64 KiB units, plus the current frame.
                        // Realtime retains only the latest pending compressed frame.
                        val budget = Semaphore(256)
                        val pending = if (realtime)
                            Channel<PendingFrame>(1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
                        else Channel<PendingFrame>(256)

                        val reader = launch(Dispatchers.IO) {
                            var localFrameId = 0L
                            var lastReceivedFrame: Long? = null
                            try {
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val part = try {
                                        parser.nextPart()
                                    } catch (error: IOException) {
                                        val last = lastReceivedFrame?.toString() ?: "немає"
                                        val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                                        throw IOException("Помилка читання MJPEG після отриманого кадру $last: $detail", error)
                                    } ?: break
                                    if (protocol != null && part.headers["content-length"] == null)
                                        throw IOException("Missing Content-Length in v8 stream")
                                    val metadata = protocol?.decode(part.headers) ?: FrameMetadata(
                                        localFrameId++, (SystemClock.elapsedRealtimeNanos() - originNs) / 1000
                                    )
                                    val units = if (realtime) 0 else (part.jpeg.size + 65535) / 65536
                                    var acquired = 0
                                    try {
                                        repeat(units) { budget.acquire(); acquired++ }
                                        pending.send(PendingFrame(part.jpeg, metadata, units))
                                        acquired = 0
                                    } finally {
                                        repeat(acquired) { budget.release() }
                                    }
                                    lastReceivedFrame = metadata.frameId
                                }
                                protocol?.verifyComplete()
                                pending.close()
                            } catch (cancelled: CancellationException) {
                                pending.cancel(cancelled)
                                throw cancelled
                            } catch (error: Exception) {
                                pending.close(error)
                            }
                        }
                        try {
                            var lastDeliveredId = -1L
                            for (item in pending) {
                                repeat(item.permits) { budget.release() }
                                val network = item.metadata.network
                                val metadata = if (network != null) item.metadata.copy(
                                    network = network.copy(skippedFrames = item.metadata.frameId - lastDeliveredId - 1)
                                ) else item.metadata
                                val conversionStarted = System.nanoTime()
                                val bytes = item.bytes
                                encoded.create(1, bytes.size, CvType.CV_8UC1)
                                encoded.put(0, 0, bytes)
                                val pixels = Imgcodecs.imdecode(encoded, Imgcodecs.IMREAD_COLOR)
                                val conversionMs = (System.nanoTime() - conversionStarted) / 1_000_000.0
                                VideoFrame(pixels, metadata.copy(sourceConversionMs = conversionMs)).use { frame ->
                                    if (pixels.empty()) throw IOException("JPEG decoding failed")
                                    currentCoroutineContext().ensureActive()
                                    onFrame(frame)
                                }
                                lastDeliveredId = metadata.frameId
                            }
                        } finally {
                            reader.cancel()
                            pending.cancel()
                        }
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
