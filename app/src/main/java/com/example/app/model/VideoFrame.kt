package com.example.app.model

import org.opencv.core.Mat

/** Timestamps use microseconds on the source timeline; frameId is unique within a stream. */
data class FrameMetadata(
    val frameId: Long,
    val timestampUs: Long,
    val groundTruth: GroundTruth? = null,
    /** Server-issued metadata; null for assets and legacy MJPEG streams. */
    val network: NetworkFrameMetadata? = null,
    /** Measured source-side conversion; hardware video decoding itself is asynchronous. */
    val sourceConversionMs: Double? = null
)

data class NetworkFrameMetadata(
    val datasetId: String,
    val streamId: String,
    val linearSpeed: Double,
    val angularSpeed: Double,
    val cumulativeYawRadians: Double,
    val skippedFrames: Long,
    val streamMode: String
)

/** Row-major 3x3 homography mapping source pixels to reference pixels. */
data class GroundTruth(
    val referenceFrameId: Long,
    val homography: List<Double>
) {
    init {
        require(homography.size == 9 && homography.all { it.isFinite() })
    }
}

/** Owns pixels. Owners must close it; reception callbacks only borrow it until they return. */
class VideoFrame(val pixels: Mat, val metadata: FrameMetadata) : AutoCloseable {
    override fun close() = pixels.release()
}
