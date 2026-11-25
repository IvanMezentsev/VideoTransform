package com.example.app.data

import com.example.app.model.FrameMetadata
import com.example.app.model.NetworkFrameMetadata
import java.io.IOException

/** Validates a single v8 response; state must never be shared across connections. */
internal class NetworkFrameProtocol(
    private val datasetId: String,
    private val streamId: String,
    private val mode: String,
    private val frameCount: Int
) {
    private var previousId = -1L
    private var previousTimestamp = -1L

    init {
        if (!datasetId.matches(Regex("[0-9a-f]{24}")) || !streamId.matches(Regex("[0-9a-f]{32}")) ||
            mode !in setOf("all", "realtime") || frameCount <= 0)
            throw IOException("Invalid server stream metadata")
    }

    fun decode(headers: Map<String, String>): FrameMetadata {
        fun value(name: String) = headers[name] ?: throw IOException("Missing multipart header: $name")
        fun number(name: String): Double {
            val result = value(name).toDoubleOrNull()
            if (result == null || !result.isFinite()) throw IOException("Invalid multipart header: $name")
            return result
        }
        val id = value("x-frame-id").toLongOrNull() ?: throw IOException("Invalid frame ID")
        val timestamp = value("x-timestamp-us").toLongOrNull() ?: throw IOException("Invalid frame timestamp")
        if (value("x-stream-id") != streamId) throw IOException("Stream ID changed within a response")
        if (id < 0 || id >= frameCount || id <= previousId || timestamp <= previousTimestamp)
            throw IOException("Repeated, out-of-order or invalid stream frame")
        if (mode == "all" && previousId < 0 && id != 0L) throw IOException("All-frames stream must start at frame 0")
        val skipped = id - previousId - 1
        if (mode == "all" && skipped != 0L) throw IOException("Missing frame in all-frames stream")
        val result = FrameMetadata(id, timestamp, network = NetworkFrameMetadata(
            datasetId, streamId, number("x-linear-speed"), number("x-angular-speed"),
            number("x-cumulative-yaw-rad"), skipped, mode
        ))
        previousId = id
        previousTimestamp = timestamp
        return result
    }

    fun verifyComplete() {
        if (mode == "all" && previousId != frameCount - 1L)
            throw IOException("Stream ended before all frames were received")
    }
}
