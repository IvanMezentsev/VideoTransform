package com.example.app.data

import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import com.example.app.model.FrameMetadata
import com.example.app.model.VideoFrame
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.IOException

/** IO-only sequential decoder. Callback borrows pixels until return; no decoded-frame queue. */
internal class SequentialVideoDecoder {
    suspend fun read(
        extractor: MediaExtractor,
        realtime: Boolean,
        shouldDeliver: (Long) -> Boolean,
        onFirstTimestamp: (Long) -> Unit,
        onFrame: suspend (VideoFrame) -> Unit
    ) {
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: throw IOException("No video track")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION))
            format.getInteger(MediaFormat.KEY_ROTATION) else 0
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        val converter = YuvWorkspace()
        val info = MediaCodec.BufferInfo()
        var started = false
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            started = true
            var inputEnded = false
            var outputEnded = false
            var frameId = 0L
            var originNs = 0L
            var firstPts: Long? = null
            var firstDecodedTimestampReported = false
            while (!outputEnded) {
                currentCoroutineContext().ensureActive()
                if (!inputEnded) {
                    val index = codec.dequeueInputBuffer(1_000)
                    if (index >= 0) {
                        val buffer = requireNotNull(codec.getInputBuffer(index))
                        buffer.clear()
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val output = codec.dequeueOutputBuffer(info, 1_000)
                if (output >= 0) {
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val currentFrameId = frameId++
                            if (!firstDecodedTimestampReported) {
                                onFirstTimestamp(info.presentationTimeUs)
                                firstDecodedTimestampReported = true
                            }
                            if (shouldDeliver(currentFrameId)) {
                            val conversionStarted = System.nanoTime()
                            val pixels = (codec.getOutputImage(output)
                                ?: throw IOException("Decoder does not expose YUV output images")).use {
                                converter.toBgr(it, rotation)
                            }
                            val conversionMs = (System.nanoTime() - conversionStarted) / 1_000_000.0
                            if (firstPts == null) {
                                firstPts = info.presentationTimeUs
                                originNs = SystemClock.elapsedRealtimeNanos()
                            }
                            if (realtime) {
                                val remainingUs = info.presentationTimeUs - firstPts!! -
                                    (SystemClock.elapsedRealtimeNanos() - originNs) / 1000
                                if (remainingUs > 0) delay((remainingUs + 999) / 1000)
                            }
                            currentCoroutineContext().ensureActive()
                            onFrame(VideoFrame(pixels, FrameMetadata(currentFrameId, info.presentationTimeUs, sourceConversionMs = conversionMs)))
                            }
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally { codec.releaseOutputBuffer(output, false) }
                }
            }
        } finally {
            converter.close()
            try { if (started) codec.stop() } finally { codec.release() }
        }
    }
}

/** Stride/crop-aware YUV_420_888 -> NV21 -> BGR, with reusable byte/native storage. */
private class YuvWorkspace : AutoCloseable {
    private val yuv = Mat()
    private val bgr = Mat()
    private val rotated = Mat()
    private var packed = ByteArray(0)
    private var row = ByteArray(0)

    fun toBgr(image: Image, rotation: Int): Mat {
        require(image.format == ImageFormat.YUV_420_888) { "Expected YUV_420_888 decoder output" }
        val crop = image.cropRect
        val width = crop.width()
        val height = crop.height()
        require(width % 2 == 0 && height % 2 == 0 && crop.left % 2 == 0 && crop.top % 2 == 0) {
            "YUV420 requires even crop coordinates and dimensions"
        }
        val length = Math.multiplyExact(Math.multiplyExact(width, height), 3) / 2
        if (packed.size != length) packed = ByteArray(length)
        image.planes.forEachIndexed { index, plane ->
            val shift = if (index == 0) 0 else 1
            val columns = width shr shift
            val rows = height shr shift
            val source = plane.buffer.duplicate()
            val span = (columns - 1) * plane.pixelStride + 1
            if (row.size < span) row = ByteArray(span)
            var target = when (index) { 0 -> 0; 1 -> width * height + 1; else -> width * height }
            val step = if (index == 0) 1 else 2
            val start = source.position() + (crop.top shr shift) * plane.rowStride +
                (crop.left shr shift) * plane.pixelStride
            for (y in 0 until rows) {
                source.position(start + y * plane.rowStride)
                if (step == 1 && plane.pixelStride == 1) {
                    source.get(packed, target, columns)
                    target += columns
                } else {
                    source.get(row, 0, span)
                    for (x in 0 until columns) {
                        packed[target] = row[x * plane.pixelStride]
                        target += step
                    }
                }
            }
        }
        yuv.create(height + height / 2, width, CvType.CV_8UC1)
        yuv.put(0, 0, packed)
        Imgproc.cvtColor(yuv, bgr, Imgproc.COLOR_YUV2BGR_NV21)
        val rotateCode = when ((rotation % 360 + 360) % 360) {
            0 -> return bgr
            90 -> Core.ROTATE_90_CLOCKWISE
            180 -> Core.ROTATE_180
            270 -> Core.ROTATE_90_COUNTERCLOCKWISE
            else -> throw IOException("Unsupported video rotation: $rotation")
        }
        Core.rotate(bgr, rotated, rotateCode)
        return rotated
    }

    override fun close() { yuv.release(); bgr.release(); rotated.release() }
}
