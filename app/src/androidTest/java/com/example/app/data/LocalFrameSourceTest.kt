package com.example.app.data

import android.media.MediaMetadataRetriever
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.app.processing.OpenCvRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File

@RunWith(AndroidJUnit4::class)
class LocalFrameSourceTest {
    private class EnoughFrames : RuntimeException()

    @Test fun sequentialDecodeReusesStorageAndCanRestartAfterEarlyExit() = runBlocking<Unit> {
        withTimeout(120_000) {
            assertTrue(OpenCvRuntime.initialize())
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val reader = LocalFrameSource(context)
            var frames = 0
            var previousPts = Long.MIN_VALUE
            var address = 0L
            val count = 24
            val started = System.nanoTime()
            try {
                reader.read(VideoSource.Asset("s2_baseline_video.mp4", realtime = false)) { frame ->
                    assertNotEquals(Looper.getMainLooper(), Looper.myLooper())
                    assertEquals(frames.toLong(), frame.metadata.frameId)
                    assertTrue(frame.metadata.timestampUs >= previousPts)
                    assertFalse(frame.pixels.empty())
                    if (frames == 0) address = frame.pixels.dataAddr()
                    assertEquals(address, frame.pixels.dataAddr())
                    previousPts = frame.metadata.timestampUs
                    if (++frames == count) throw EnoughFrames()
                }
            } catch (_: EnoughFrames) { }
            assertEquals(count, frames)
            val codecMs = (System.nanoTime() - started) / 1_000_000.0

            // Reproduce the former random-access decoder for a device-local comparison.
            val retrieverMs = withContext(Dispatchers.IO) {
                val file = File.createTempFile("decoder-baseline-", ".mp4", context.cacheDir)
                val retriever = MediaMetadataRetriever()
                val rgba = Mat()
                val bgr = Mat()
                try {
                    context.assets.open("s2_baseline_video.mp4").use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    }
                    retriever.setDataSource(file.absolutePath)
                    val origin = System.nanoTime()
                    repeat(count) { index ->
                        val bitmap = requireNotNull(retriever.getFrameAtIndex(index))
                        try {
                            Utils.bitmapToMat(bitmap, rgba)
                            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
                        } finally { bitmap.recycle() }
                    }
                    (System.nanoTime() - origin) / 1_000_000.0
                } finally {
                    rgba.release(); bgr.release()
                    try { retriever.release() } finally { file.delete() }
                }
            }
            Log.i("VideoTransformBenchmark",
                "decode $count frames: MediaCodec including asset copy=$codecMs ms; retriever decode-only=$retrieverMs ms")
            var restarted = false
            try {
                reader.read(VideoSource.Asset("s2_baseline_video.mp4", realtime = false)) {
                    assertEquals(0L, it.metadata.frameId)
                    restarted = true
                    throw EnoughFrames()
                }
            } catch (_: EnoughFrames) { }
            assertTrue(restarted)
        }
    }
}
