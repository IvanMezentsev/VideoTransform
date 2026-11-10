package com.example.app.ui

import android.content.Context
import android.graphics.Bitmap
import com.example.app.data.ReceptionStatus
import com.example.app.data.VideoSourceRepository
import com.example.app.evaluation.EvaluationRecorder
import com.example.app.evaluation.ExperimentLogger
import com.example.app.evaluation.PerformanceMonitor
import com.example.app.model.VideoFrame
import com.example.app.processing.AdaptiveProcessingPipeline
import com.example.app.processing.GeometricProcessor
import com.example.app.processing.Interpolation
import com.example.app.processing.SelectionInputs
import com.example.app.processing.TransformType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/** A single source session, with immutable geometry and experiment protocol. */
class DashboardSession(
    context: Context,
    val config: DashboardConfig,
    private val controls: () -> LiveControls,
    private val repository: VideoSourceRepository = VideoSourceRepository(context)
) {
    private val appContext = context.applicationContext
    private val directory = File(appContext.cacheDir, "dashboard-${UUID.randomUUID()}")
    private val logger = ExperimentLogger(directory, "frames.csv")
    private val protocolFile = File(directory, "protocol.json")
    private val outputLock = Mutex()
    private val pipeline = AdaptiveProcessingPipeline()
    private val referenceProcessor = GeometricProcessor()

    suspend fun run(onFrame: (DashboardFrame) -> Unit) = withContext(Dispatchers.IO) {
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create experiment cache")
        protocolFile.writeText(JSONObject().apply {
            put("source", config.videoSource().toString())
            put("scenario", config.scenario.name)
            put("rotation_degrees", config.rotationDegrees)
            put("perspective_strength", config.perspective)
            put("reference", if (config.compareLanczos) "LANCZOS4_SAME_GEOMETRY_BASELINE_NOT_GROUND_TRUTH" else "NONE")
            put("quality", "8-bit grayscale; global SSIM; centered NCC")
            put("robot_speed", "Normalized user input, not robot telemetry")
        }.toString(2))
        val monitor = PerformanceMonitor()
        val recorder = EvaluationRecorder(logger, monitor = monitor)
        recorder.start()
        val changes = FrameChangeEstimator()
        var count = 0L
        var cpuLoad = 0.0
        try {
            repository.select(config.videoSource())
            coroutineScope {
                val receiver = launch {
                    repository.collectFrames { input ->
                        val live = controls()
                        pipeline.configure(live.settings)
                        val change = changes.measure(input.pixels)
                        val affine = Imgproc.getRotationMatrix2D(
                            Point((input.pixels.cols() - 1) / 2.0, (input.pixels.rows() - 1) / 2.0),
                            config.rotationDegrees.toDouble(), 1.0
                        )
                        val homography = Mat.eye(3, 3, CvType.CV_64F)
                        try {
                            for (row in 0..1) for (column in 0..2) {
                                homography.put(row, column, affine.get(row, column)[0])
                            }
                            homography.put(2, 0, config.perspective.toDouble() / input.pixels.cols())
                            pipeline.process(
                                input.pixels, affine, homography, input.pixels.size(),
                                SelectionInputs(live.robotSpeed.toDouble(), change, cpuLoad)
                            ).use { processed ->
                                val referencePixels = if (config.compareLanczos &&
                                    processed.decision.interpolation == Interpolation.LANCZOS4) {
                                    processed.pixels
                                } else if (config.compareLanczos) {
                                    val matrix = if (processed.decision.transform == TransformType.AFFINE) affine else homography
                                    referenceProcessor.transform(
                                        input.pixels, matrix, input.pixels.size(),
                                        processed.decision.transform, Interpolation.LANCZOS4
                                    )
                                } else null
                                val record = try {
                                    outputLock.withLock {
                                        recorder.record(
                                            input.metadata, config.scenario, processed,
                                            referencePixels?.let { VideoFrame(it, input.metadata) }
                                        )
                                    }
                                } finally {
                                    if (referencePixels !== processed.pixels) referencePixels?.release()
                                }
                                cpuLoad = (record.resources.processCpuPercent ?: 0.0) / 100.0
                                val bitmap = preview(processed.pixels)
                                var published = false
                                try {
                                    currentCoroutineContext().ensureActive()
                                    onFrame(DashboardFrame(bitmap, record, ++count, change))
                                    published = true
                                } finally {
                                    if (!published) bitmap.recycle()
                                }
                            }
                        } finally {
                            affine.release()
                            homography.release()
                        }
                    }
                }
                val terminal = async {
                    repository.status.first { it is ReceptionStatus.Completed || it is ReceptionStatus.Failed }
                }
                try {
                    val status = terminal.await()
                    if (status is ReceptionStatus.Failed) throw status.cause
                } finally {
                    receiver.cancelAndJoin()
                    terminal.cancel()
                }
            }
        } finally {
            changes.close()
        }
    }

    /** Snapshot includes all flushed rows at the instant the lock is acquired. */
    suspend fun saveSnapshot(): File = withContext(Dispatchers.IO) {
        outputLock.withLock {
            if (!logger.file.isFile || logger.file.length() == 0L) throw IOException("Немає кадрів для збереження")
            val exports = File(appContext.filesDir, "experiments")
            if (!exports.isDirectory && !exports.mkdirs()) throw IOException("Cannot create export directory")
            val id = "experiment-${config.scenario.name}-${UUID.randomUUID()}"
            val csv = File(exports, "$id.csv")
            val protocol = File(exports, "$id.protocol.json")
            try {
                logger.file.inputStream().use { input -> csv.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val size = input.read(buffer)
                        if (size < 0) break
                        output.write(buffer, 0, size)
                    }
                } }
                protocolFile.copyTo(protocol)
                currentCoroutineContext().ensureActive()
                csv
            } catch (error: Throwable) {
                csv.delete()
                protocol.delete()
                throw error
            }
        }
    }

    suspend fun discard() = withContext(Dispatchers.IO) {
        outputLock.withLock { directory.deleteRecursively() }
    }

    private fun preview(pixels: Mat): Bitmap {
        val resized = Mat()
        val rgba = Mat()
        var bitmap: Bitmap? = null
        try {
            val scale = minOf(1.0, 960.0 / max(pixels.cols(), pixels.rows()))
            Imgproc.resize(pixels, resized, Size(
                max(1, (pixels.cols() * scale).roundToInt()).toDouble(),
                max(1, (pixels.rows() * scale).roundToInt()).toDouble()
            ))
            Imgproc.cvtColor(resized, rgba, Imgproc.COLOR_BGR2RGBA)
            return Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888).also {
                bitmap = it
                Utils.matToBitmap(rgba, it)
            }
        } catch (error: Throwable) {
            bitmap?.recycle()
            throw error
        } finally {
            resized.release()
            rgba.release()
        }
    }
}

private class FrameChangeEstimator : AutoCloseable {
    private val previous = Mat()
    fun measure(image: Mat): Double {
        val small = Mat()
        val gray = Mat()
        val difference = Mat()
        try {
            Imgproc.resize(image, small, Size(64.0, 36.0), 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.cvtColor(small, gray, Imgproc.COLOR_BGR2GRAY)
            val change = if (previous.empty()) 0.0 else {
                Core.absdiff(gray, previous, difference)
                (Core.mean(difference).`val`[0] / 255.0).coerceIn(0.0, 1.0)
            }
            gray.copyTo(previous)
            return change
        } finally {
            small.release(); gray.release(); difference.release()
        }
    }
    override fun close() = previous.release()
}
