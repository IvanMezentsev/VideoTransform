package com.example.app.data

import android.content.Context
import android.media.MediaExtractor
import android.net.Uri
import com.example.app.model.VideoFrame
import com.example.app.processing.OpenCvRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/** Sequential MediaCodec decoding, using actual presentation timestamps, without Bitmap round trips. */
class LocalFrameSource(context: Context) : FrameSource {
    private val appContext = context.applicationContext

    override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) =
        readSelected(source, { true }, {}, onFrame)

    internal suspend fun readSelected(
        source: VideoSource,
        shouldDeliver: (Long) -> Boolean,
        onFirstTimestamp: (Long) -> Unit,
        onFrame: suspend (VideoFrame) -> Unit
    ) {
        require(source is VideoSource.Asset || source is VideoSource.LocalFile || source is VideoSource.Document)
        withContext(Dispatchers.IO) {
            check(OpenCvRuntime.isReady) { "OpenCV is unavailable" }
            var temporary: File? = null
            val extractor = MediaExtractor()
            try {
                when (source) {
                    is VideoSource.Document -> {
                        val uri = Uri.parse(source.uri)
                        require(uri.scheme == "content") { "Expected a document content URI" }
                        extractor.setDataSource(appContext, uri, null)
                    }
                    is VideoSource.Asset -> {
                        // Compressed assets cannot be opened through openFd. Copy once, not per frame.
                        val file = File.createTempFile("video-source-", ".mp4", appContext.cacheDir)
                        temporary = file
                        appContext.assets.open(source.path).use { input ->
                            file.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val size = input.read(buffer)
                                    if (size < 0) break
                                    output.write(buffer, 0, size)
                                }
                            }
                        }
                        extractor.setDataSource(file.absolutePath)
                    }
                    is VideoSource.LocalFile -> {
                        val file = File(source.path)
                        require(file.isAbsolute && file.isFile) { "Expected an existing absolute video path" }
                        extractor.setDataSource(file.absolutePath)
                    }
                    else -> error("Unsupported source")
                }
                val realtime = when (source) {
                    is VideoSource.Asset -> source.realtime
                    is VideoSource.LocalFile -> source.realtime
                    is VideoSource.Document -> source.realtime
                    else -> false
                }
                SequentialVideoDecoder().read(extractor, realtime, shouldDeliver, onFirstTimestamp, onFrame)
            } finally {
                try { extractor.release() } finally { temporary?.delete() }
            }
        }
    }
}
