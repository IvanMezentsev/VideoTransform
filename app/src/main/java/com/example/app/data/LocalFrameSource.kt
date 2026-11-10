package com.example.app.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import com.example.app.model.FrameMetadata
import com.example.app.model.VideoFrame
import com.example.app.processing.OpenCvRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileInputStream
import java.io.IOException

class LocalFrameSource(context: Context) : FrameSource {
    private val appContext = context.applicationContext

    override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) {
        require(source is VideoSource.Asset || source is VideoSource.LocalFile || source is VideoSource.Document)
        withContext(Dispatchers.IO) {
            check(OpenCvRuntime.isReady) { "OpenCV is unavailable" }
            var temporary: File? = null
            val retriever = MediaMetadataRetriever()
            try {
                if (source is VideoSource.Document) {
                    val uri = Uri.parse(source.uri)
                    require(uri.scheme == "content") { "Expected a document content URI" }
                    retriever.setDataSource(appContext, uri)
                } else {
                    val file = when (source) {
                        is VideoSource.Asset -> {
                            File.createTempFile("video-source-", ".mp4", appContext.cacheDir).also { target ->
                                temporary = target
                                appContext.assets.open(source.path).use { input ->
                                    target.outputStream().use { output ->
                                        val buffer = ByteArray(64 * 1024)
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            val count = input.read(buffer)
                                            if (count < 0) break
                                            output.write(buffer, 0, count)
                                        }
                                    }
                                }
                            }
                        }
                        is VideoSource.LocalFile -> File(source.path).also {
                            require(it.isAbsolute && it.isFile) { "Expected an existing absolute video path" }
                        }
                        else -> error("Unsupported local source")
                    }
                    FileInputStream(file).use { retriever.setDataSource(it.fd) }
                }
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.takeIf { it > 0 } ?: throw IOException("Video duration unavailable")
                val frameCount = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                    ?.toIntOrNull()?.takeIf { it > 0 }
                val fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                    ?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: 30.0
                val durationUs = Math.multiplyExact(durationMs, 1000L)
                val total = frameCount?.toLong() ?: kotlin.math.ceil(durationUs * fps / 1_000_000.0).toLong()
                val realtime = when (source) {
                    is VideoSource.Asset -> source.realtime
                    is VideoSource.LocalFile -> source.realtime
                    is VideoSource.Document -> source.realtime
                    else -> false
                }
                val originNs = SystemClock.elapsedRealtimeNanos()
                for (index in 0 until total) {
                    currentCoroutineContext().ensureActive()
                    // Index retrieval enumerates actual frames; timeline is estimated from duration/count.
                    val timestampUs = if (frameCount != null) (index.toDouble() * durationUs / total).toLong()
                        else (index * 1_000_000.0 / fps).toLong()
                    if (realtime) {
                        val remainingUs = timestampUs - (SystemClock.elapsedRealtimeNanos() - originNs) / 1000
                        if (remainingUs > 0) delay((remainingUs + 999) / 1000)
                    }
                    val bitmap = (if (frameCount != null) retriever.getFrameAtIndex(index.toInt())
                        else retriever.getFrameAtTime(timestampUs, MediaMetadataRetriever.OPTION_CLOSEST))
                        ?: throw IOException("Cannot decode frame $index")
                    val pixels = try { toBgr(bitmap) } finally { bitmap.recycle() }
                    VideoFrame(pixels, FrameMetadata(index, timestampUs)).use { frame ->
                        currentCoroutineContext().ensureActive()
                        onFrame(frame)
                    }
                }
            } finally {
                try { retriever.release() } finally { temporary?.delete() }
            }
        }
    }

    private fun toBgr(bitmap: Bitmap): Mat {
        val rgba = Mat()
        val bgr = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            return bgr
        } catch (error: Throwable) {
            bgr.release()
            throw error
        } finally {
            rgba.release()
        }
    }
}
