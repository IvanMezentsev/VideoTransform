package com.example.app.ui

import android.content.Context
import android.graphics.Bitmap
import com.example.app.data.ReceptionStatus
import com.example.app.data.BaselineFrameReader
import com.example.app.data.SimulatorVariant
import com.example.app.data.SimulatorDataset
import com.example.app.data.NetworkDatasetClient
import com.example.app.data.VideoSource
import com.example.app.data.VideoSourceRepository
import com.example.app.evaluation.EvaluationRecorder
import com.example.app.evaluation.ExperimentLogger
import com.example.app.evaluation.FrameTimings
import com.example.app.evaluation.ImageQualityMetrics
import com.example.app.evaluation.GeometryEvaluator
import com.example.app.evaluation.PerformanceMonitor
import com.example.app.evaluation.QualityReference
import com.example.app.model.VideoFrame
import com.example.app.model.PoseEvaluation
import com.example.app.processing.AdaptiveProcessingPipeline
import com.example.app.processing.GeometricProcessor
import com.example.app.processing.Interpolation
import com.example.app.processing.MapLocalizer
import com.example.app.processing.GeometryRequirement
import com.example.app.processing.SelectionMode
import com.example.app.processing.MotionTelemetry
import com.example.app.processing.OrientationMode
import com.example.app.processing.AngularVelocityIntegrator
import com.example.app.processing.SelectionInputs
import com.example.app.processing.TransformType
import kotlinx.coroutines.NonCancellable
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
import kotlin.math.roundToLong

/** A single source session, with immutable geometry and experiment protocol. */
class DashboardSession(
    context: Context,
    val config: DashboardConfig,
    private val controls: () -> LiveControls,
    private val repository: VideoSourceRepository = VideoSourceRepository(context)
) {
    private val appContext = context.applicationContext
    private val directory = File(appContext.cacheDir, "dashboard-${UUID.randomUUID()}")
    private val logger = ExperimentLogger(directory, "frames.csv", flushEachRow = false)
    private val protocolFile = File(directory, "protocol.json")
    private val outputLock = Mutex()
    private val pipeline = AdaptiveProcessingPipeline()
    private val referenceProcessor = GeometricProcessor()

    suspend fun run(onFrame: (DashboardFrame) -> Unit) = withContext(Dispatchers.IO) {
        require(!(config.compareLanczos && config.compareBaseline)) { "Оберіть лише один спосіб порівняння" }
        val source = config.videoSource()
        require(!config.compareBaseline || source is VideoSource.Asset || source is VideoSource.HttpMjpeg) {
            "Порівняння з вихідним кадром доступне для вбудованих і мережевих сценаріїв"
        }
        if (config.compareBaseline && source is VideoSource.Asset)
            BaselineFrameReader.validatePair(appContext, config.scenario, config.variant)
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create experiment cache")
        protocolFile.writeText(JSONObject().apply {
            put("source", config.videoSource().toString())
            put("scenario", config.scenario.name)
            put("simulator_variant", if (config.videoSource() is VideoSource.Asset || config.videoSource() is VideoSource.HttpMjpeg) config.variant.assetName else JSONObject.NULL)
            put("network_stream_mode", if (config.videoSource() is VideoSource.HttpMjpeg) if (config.networkRealtime) "realtime" else "all" else JSONObject.NULL)
            put("network_ground_truth_policy", "GT downloaded before streaming for per-frame evaluation and explicit ideal-heading mode; never used for automatic distortion selection")
            put("rotation_degrees", config.rotationDegrees)
            put("affine_scale", config.scale)
            put("affine_translation_x_fraction", config.translationX)
            put("affine_translation_y_fraction", config.translationY)
            put("geometry_policy", "AFFINE: centered rotation and scale, then translation; PERSPECTIVE: independent identity with projective coefficient")
            put("perspective_strength", config.perspective)
            put("reference", when {
                config.compareLanczos -> "LANCZOS4_SAME_GEOMETRY_BASELINE_NOT_GROUND_TRUTH"
                config.compareBaseline && source is VideoSource.HttpMjpeg -> "NETWORK_UNDISTORTED_BASELINE_SAME_DATASET_SCENARIO_AND_FRAME_ID"
                config.compareBaseline -> "BUNDLED_UNDISTORTED_BASELINE_SAME_SCENARIO_AND_FRAME_ID"
                else -> "NONE"
            })
            if (config.compareBaseline) {
                put("baseline_comparison", if (source is VideoSource.HttpMjpeg)
                    "FULL_FRAME_INCLUDING_BORDERS; SAME_FRAME_ID_AND_SIMULATION_ELAPSED_TIME; INPUT_MP4_THEN_JPEG_AND_REFERENCE_MP4; NO_GT_MATRIX_USED_FOR_ALIGNMENT; ORIENTATION_MODE_MAY_CHANGE_COORDINATE_FRAME"
                else "FULL_FRAME_INCLUDING_BORDERS; SAME_FRAME_ID_AND_PRESENTATION_TIME; BOTH_MP4_LOSSY; NO_GT_MATRIX_USED_FOR_ALIGNMENT; ORIENTATION_MODE_MAY_CHANGE_COORDINATE_FRAME")
                put("baseline_video", "${config.scenario.name.lowercase()}_baseline_video.mp4")
            }
            put("quality", "8-bit grayscale; global SSIM; centered NCC")
            put("timing_semantics", "Milliseconds; source_conversion is JPEG decode or YUV-to-BGR conversion, excluding asynchronous MediaCodec decode; geometry_observation includes its map matching; localization_work excludes reused observation; Lanczos is zero when output reused; callback_before_log excludes source conversion, CSV write and UI publication; blank means stage not run")
            put("resource_sample_period_ms", 1000)
            put("automatic_target_frame_ms", 1000.0 / 30)
            put("localization", if (config.localizationEnabled && (config.videoSource() is VideoSource.Asset || config.videoSource() is VideoSource.HttpMjpeg)) "ORB_RANSAC_LOCAL_MAP_KNOWN_INITIAL_POSE_HEADING_SOURCE_DECLARED_SEPARATELY" else "UNAVAILABLE")
            put("motion_telemetry", if (config.videoSource() is VideoSource.Asset || config.videoSource() is VideoSource.HttpMjpeg) "SYNCHRONIZED_SIMULATOR_V_W" else "UNAVAILABLE")
            put("motion_normalization", "abs(v)/1.0_m_s; abs(w)/0.8_rad_s; clamp_0_1")
            put("automatic_geometry", "ORB_RANSAC_MAP_RESIDUAL; 4px threshold; unavailable uses identity; heading source explicitly declared")
            put("pose_evaluation_geometry", "AUTOMATIC_REUSES_SOURCE_TO_MAP_OBSERVATION; WITH_HEADING_USES_INVERSE_CORRECTION_FOR_OUTPUT_CENTER_AND_AXIS; HEADING_IS_NOT_INDEPENDENT")
            put("orientation_mode", config.orientationMode.name)
            put("orientation_reference", when (config.orientationMode) {
                OrientationMode.VISUAL -> "NO_EXTERNAL_HEADING"
                OrientationMode.IDEAL_GROUND_TRUTH -> "SIMULATOR_GT_THETA_IDEAL_SENSOR_NOT_BLIND"
                OrientationMode.INTEGRATED_ANGULAR_VELOCITY -> "SIMULATOR_EXACT_W_INTEGRATED_FROM_KNOWN_INITIAL_HEADING"
            })
            put("geometry_limitation", "Known unit camera scale; translation remains ambiguous; absolute heading uses only the declared orientation source")
        }.toString(2))
        val monitor = PerformanceMonitor()
        val evaluator = ImageQualityMetrics()
        val recorder = EvaluationRecorder(logger, evaluator = evaluator, monitor = monitor)
        val changes = FrameChangeEstimator()
        val buffers = SessionBuffers()
        var workPressure = 0.0
        var count = 0L
        var cpuLoad = 0.0
        var localizer: MapLocalizer? = null
        val networkBaselineFile = File(directory, "network-baseline.mp4")
        try {
            val dataset = when (val source = config.videoSource()) {
                is VideoSource.Asset -> SimulatorDataset.load(appContext, config.scenario, config.variant)
                is VideoSource.HttpMjpeg -> NetworkDatasetClient().load(source, config.scenario, config.variant)
                else -> null
            }
            if (config.compareBaseline && source is VideoSource.HttpMjpeg) {
                NetworkDatasetClient().downloadBaseline(source, config.scenario, config.variant,
                    requireNotNull(dataset), networkBaselineFile)
            }
            val orientationIntegrator = if (dataset != null && config.orientationMode == OrientationMode.INTEGRATED_ANGULAR_VELOCITY)
                AngularVelocityIntegrator(dataset.initialPose.theta) else null
            if (dataset != null && config.localizationEnabled) localizer = MapLocalizer.create(appContext, dataset)
            currentCoroutineContext().ensureActive()
            recorder.start()
            var firstPresentationUs: Long? = null
            repository.select(config.videoSource())
            coroutineScope {
                val baselineSource = when {
                    !config.compareBaseline -> null
                    source is VideoSource.HttpMjpeg -> VideoSource.LocalFile(networkBaselineFile.absolutePath, realtime = false)
                    config.variant != SimulatorVariant.BASELINE -> VideoSource.Asset("${config.scenario.name.lowercase()}_baseline_video.mp4", realtime = false)
                    else -> null
                }
                val baselineReader = baselineSource?.let { BaselineFrameReader(this, appContext, config.scenario, it) }
                val receiver = launch {
                    repository.collectFrames { input ->
                        val frameStarted = System.nanoTime()
                        val live = controls()
                        val change = changes.measure(input.pixels)
                        buffers.configure(config, input.pixels.cols(), input.pixels.rows())
                        val truth = if (dataset != null) {
                            require(input.pixels.cols() == dataset.frameWidth && input.pixels.rows() == dataset.frameHeight) {
                                "Video dimensions do not match dataset metadata"
                            }
                            val item = requireNotNull(dataset.truthFor(input.metadata.frameId)) {
                                "Ground Truth missing for frame ${input.metadata.frameId}"
                            }
                            val net = input.metadata.network
                            if (dataset.datasetId != null) {
                                requireNotNull(net) { "Server did not provide synchronized frame metadata" }
                                require(net.datasetId == dataset.datasetId) { "Dataset changed during connection" }
                                require(net.streamMode == if (config.networkRealtime) "realtime" else "all") { "Stream mode mismatch" }
                                require(kotlin.math.abs(input.metadata.timestampUs / 1_000_000.0 - item.timestampSeconds) <= 0.000002) {
                                    "Server timestamp does not match Ground Truth"
                                }
                            } else {
                                if (firstPresentationUs == null) firstPresentationUs = input.metadata.timestampUs
                                val videoElapsed = (input.metadata.timestampUs - firstPresentationUs!!) / 1_000_000.0
                                val truthElapsed = item.timestampSeconds - requireNotNull(dataset.truthFor(0)).timestampSeconds
                                require(kotlin.math.abs(videoElapsed - truthElapsed) <= 0.005) {
                                    "Video timestamps do not match the scenario Ground Truth"
                                }
                            }
                            item
                        } else null
                        val orientationTheta = when (config.orientationMode) {
                            OrientationMode.VISUAL -> null
                            OrientationMode.IDEAL_GROUND_TRUTH -> truth?.pose?.theta
                            OrientationMode.INTEGRATED_ANGULAR_VELOCITY -> input.metadata.network?.let {
                                requireNotNull(dataset).initialPose.theta + it.cumulativeYawRadians
                            } ?: truth?.let {
                                requireNotNull(orientationIntegrator).advance(it.frameId, it.timestampSeconds, it.angularSpeedRadiansPerSecond)
                            }
                        }
                        val orientationErrorDegrees = if (orientationTheta != null && truth != null) {
                            val delta = orientationTheta - truth.pose.theta
                            kotlin.math.abs(kotlin.math.atan2(kotlin.math.sin(delta), kotlin.math.cos(delta))) * 180.0 / kotlin.math.PI
                        } else null
                        val telemetry = input.metadata.network?.let { MotionTelemetry(it.linearSpeed, it.angularSpeed) }
                            ?: truth?.let { MotionTelemetry(it.speedMetersPerSecond, it.angularSpeedRadiansPerSecond) }
                        if (dataset != null && live.settings.mode == SelectionMode.AUTOMATIC && localizer == null)
                            localizer = MapLocalizer.create(appContext, dataset)
                        val observationStarted = System.nanoTime()
                        val observed = if (live.settings.mode == SelectionMode.AUTOMATIC)
                            localizer?.observeGeometry(input.pixels, orientationTheta) else null
                        val observationMs = if (live.settings.mode == SelectionMode.AUTOMATIC && localizer != null)
                            (System.nanoTime() - observationStarted) / 1_000_000.0 else null
                        val geometry = observed?.geometry ?: GeometryRequirement.NONE
                        pipeline.configure(live.settings.copy(automaticGeometry = geometry))
                        val automatic = live.settings.mode == SelectionMode.AUTOMATIC
                        val affine = if (automatic && observed != null) buffers.autoAffine else buffers.affine
                        val homography = if (automatic && observed != null) buffers.autoHomography else buffers.homography
                        if (automatic && observed != null) {
                            buffers.autoAffine.create(2, 3, CvType.CV_64F)
                            buffers.autoAffine.put(0, 0, *observed.matrix.take(6).toDoubleArray())
                            buffers.autoHomography.create(3, 3, CvType.CV_64F)
                            buffers.autoHomography.put(0, 0, *observed.matrix.toDoubleArray())
                        }
                        val selectionInputs = SelectionInputs.fromTelemetry(telemetry, change, max(cpuLoad, workPressure))
                            .copy(observedGeometry = observed)
                            pipeline.process(
                                input.pixels, affine, homography, input.pixels.size(),
                                selectionInputs, outputBuffer = buffers.output
                            ).use { processed ->
                                val evaluationStarted = System.nanoTime()
                                val activeAffine = if (processed.decision.mode == SelectionMode.AUTOMATIC &&
                                    processed.decision.geometry == GeometryRequirement.NONE) buffers.identity else affine
                                val appliedMatrix = if (processed.decision.transform == TransformType.AFFINE) activeAffine else homography
                                val coefficients = (0 until 3).flatMap { row ->
                                    (0 until 3).map { col ->
                                        if (row < appliedMatrix.rows()) appliedMatrix.get(row, col)[0]
                                        else if (col == 2) 1.0 else 0.0
                                    }
                                }
                                val geometryEvaluation = truth?.correctionMatrix?.let {
                                    GeometryEvaluator.evaluate(it, coefficients, input.pixels.cols(), input.pixels.rows())
                                }
                                var localizationMs: Double? = null
                                val poseEvaluation = if (dataset != null && localizer != null && config.localizationEnabled) {
                                    // With an external heading the corrected image axes are the intended
                                    // camera axes. This makes heading evaluation dependent on that input.
                                    val matrix = if (processed.decision.mode == SelectionMode.AUTOMATIC && orientationTheta != null)
                                        buffers.identity
                                    else if (processed.decision.transform == TransformType.AFFINE) activeAffine else homography
                                    val estimator = requireNotNull(localizer)
                                    // Reuse the source-to-map observation for every automatic warp.
                                    // Heading mode evaluates the corrected image's center and axes.
                                    val estimate = if (processed.decision.mode == SelectionMode.AUTOMATIC) {
                                        val correction = if (processed.decision.transform == TransformType.AFFINE) activeAffine else homography
                                        estimator.reuseObservation(correction, input.pixels.cols(), input.pixels.rows(), orientationTheta != null)
                                    } else {
                                        val localizationStarted = System.nanoTime()
                                        estimator.estimate(processed.pixels, matrix, input.pixels.cols(), input.pixels.rows()).also {
                                            localizationMs = (System.nanoTime() - localizationStarted) / 1_000_000.0
                                        }
                                    }
                                    PoseEvaluation.calculate(truth, estimate, dataset.metersPerPixel)
                                } else null
                                val referenceElapsedUs = if (config.compareBaseline && source is VideoSource.HttpMjpeg) {
                                    val first = requireNotNull(dataset?.truthFor(0))
                                    ((requireNotNull(truth).timestampSeconds - first.timestampSeconds) * 1_000_000.0).roundToLong()
                                } else null
                                val baselineFrame = if (config.compareBaseline) baselineReader?.frameFor(input, referenceElapsedUs) ?: input else null
                                try {
                                val referenceStarted = System.nanoTime()
                                val referencePixels = if (config.compareBaseline) {
                                    requireNotNull(baselineFrame).pixels
                                } else if (config.compareLanczos &&
                                    processed.decision.interpolation == Interpolation.LANCZOS4) {
                                    processed.pixels
                                } else if (config.compareLanczos) {
                                    val matrix = if (processed.decision.transform == TransformType.AFFINE) activeAffine else homography
                                    referenceProcessor.transformMeasured(
                                        input.pixels, matrix, input.pixels.size(),
                                        processed.decision.transform, Interpolation.LANCZOS4, buffers.reference
                                    ).pixels
                                } else null
                                val referenceMs = if (!config.compareLanczos) null
                                    else if (processed.decision.interpolation == Interpolation.LANCZOS4) 0.0
                                    else (System.nanoTime() - referenceStarted) / 1_000_000.0
                                val previewStarted = System.nanoTime()
                                val bitmap = preview(processed.pixels, buffers)
                                val previewMs = (System.nanoTime() - previewStarted) / 1_000_000.0
                                var published = false
                                try {
                                val record = outputLock.withLock {
                                        recorder.record(
                                            input.metadata, config.scenario, processed,
                                            if (baselineFrame != null) baselineFrame else referencePixels?.let { VideoFrame(it, input.metadata) }, poseEvaluation,
                                            groundTruthDistortion = truth?.distortionType,
                                            geometryEvaluation = geometryEvaluation,
                                            orientationMode = config.orientationMode.name,
                                            orientationStatus = when {
                                                config.orientationMode == OrientationMode.VISUAL -> "VISUAL"
                                                orientationTheta != null -> "AVAILABLE"
                                                else -> "UNAVAILABLE"
                                            },
                                            orientationReferenceRadians = orientationTheta,
                                            orientationErrorDegrees = orientationErrorDegrees,
                                            timings = FrameTimings(
                                                sourceConversionMs = input.metadata.sourceConversionMs,
                                                geometryObservationMs = observationMs,
                                                selectionMs = processed.selectionTimeMs,
                                                localizationMs = localizationMs,
                                                lanczosReferenceMs = referenceMs,
                                                previewMs = previewMs
                                            ),
                                            callbackStartedNs = frameStarted,
                                            qualityReference = when {
                                                config.compareLanczos -> QualityReference.LANCZOS4
                                                config.compareBaseline -> QualityReference.UNDISTORTED_BASELINE
                                                else -> QualityReference.NONE
                                            }
                                        )
                                }
                                val evaluationMs = (System.nanoTime() - evaluationStarted) / 1_000_000.0 - previewMs
                                cpuLoad = (record.resources.processCpuPercent ?: 0.0) / 100.0
                                val workMs = (System.nanoTime() - frameStarted) / 1_000_000.0
                                val pressure = (workMs / (1000.0 / 30) * 0.7).coerceIn(0.0, 1.0)
                                workPressure = workPressure * 0.8 + pressure * 0.2
                                    currentCoroutineContext().ensureActive()
                                    onFrame(DashboardFrame(bitmap, record, ++count, change, evaluationMs, previewMs, workMs))
                                    published = true
                                } finally {
                                    if (!published) bitmap.recycle()
                                }
                                } finally {
                                    if (baselineFrame != null && baselineReader != null) baselineReader.releaseFrame()
                                }
                            }
                    }
                }
                val terminal = async {
                    repository.status.first { it is ReceptionStatus.Completed || it is ReceptionStatus.Failed }
                }
                try {
                    val status = terminal.await()
                    if (status is ReceptionStatus.Failed) throw status.cause
                    if (dataset != null && !(config.source == SourceChoice.NETWORK && config.networkRealtime) && count != dataset.frameCount.toLong())
                        throw IOException("Кількість кадрів відео не відповідає Ground Truth")
                } finally {
                    receiver.cancelAndJoin()
                    terminal.cancel()
                    baselineReader?.close()
                }
            }
        } finally {
            localizer?.close()
            changes.close()
            buffers.close()
            withContext(NonCancellable) {
                try { recorder.close() } finally { networkBaselineFile.delete() }
            }
        }
    }

    /** Snapshot includes all flushed rows at the instant the lock is acquired. */
    suspend fun saveSnapshot(): File = withContext(Dispatchers.IO) {
        outputLock.withLock {
            logger.flush()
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

    private fun preview(pixels: Mat, buffers: SessionBuffers): Bitmap {
        var bitmap: Bitmap? = null
        try {
            val scale = minOf(1.0, 960.0 / max(pixels.cols(), pixels.rows()))
            val display = if (scale == 1.0) pixels else buffers.resized.also {
                Imgproc.resize(pixels, it, Size(
                    max(1, (pixels.cols() * scale).roundToInt()).toDouble(),
                    max(1, (pixels.rows() * scale).roundToInt()).toDouble()
                ), 0.0, 0.0, Imgproc.INTER_AREA)
            }
            Imgproc.cvtColor(display, buffers.rgb, Imgproc.COLOR_BGR2RGB)
            return Bitmap.createBitmap(display.cols(), display.rows(), Bitmap.Config.ARGB_8888).also {
                bitmap = it
                Utils.matToBitmap(buffers.rgb, it)
            }
        } catch (error: Throwable) {
            bitmap?.recycle()
            throw error
        }
    }
}

/** Session-local buffers; callback backpressure guarantees exclusive use. */
private class SessionBuffers : AutoCloseable {
    val affine = Mat()
    val identity = Mat.eye(2, 3, CvType.CV_64F)
    val homography = Mat()
    val autoAffine = Mat()
    val autoHomography = Mat()
    val output = Mat()
    val reference = Mat()
    val resized = Mat()
    val rgb = Mat()
    private var width = 0
    private var height = 0
    fun configure(config: DashboardConfig, width: Int, height: Int) {
        if (this.width == width && this.height == height) return
        val rotation = Imgproc.getRotationMatrix2D(
            Point((width - 1) / 2.0, (height - 1) / 2.0),
            config.rotationDegrees.toDouble(), config.scale.toDouble()
        )
        try { rotation.copyTo(affine) } finally { rotation.release() }
        affine.put(0, 2, affine.get(0, 2)[0] + config.translationX * width)
        affine.put(1, 2, affine.get(1, 2)[0] + config.translationY * height)
        homography.create(3, 3, CvType.CV_64F)
        homography.put(0, 0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0,
            config.perspective.toDouble() / width, 0.0, 1.0)
        this.width = width
        this.height = height
    }
    override fun close() {
        affine.release(); identity.release(); homography.release(); autoAffine.release(); autoHomography.release(); output.release()
        reference.release(); resized.release(); rgb.release()
    }
}

private class FrameChangeEstimator : AutoCloseable {
    private val previous = Mat()
    private val small = Mat()
    private val gray = Mat()
    private val difference = Mat()
    fun measure(image: Mat): Double {
        Imgproc.resize(image, small, Size(64.0, 36.0), 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.cvtColor(small, gray, Imgproc.COLOR_BGR2GRAY)
        val change = if (previous.empty()) 0.0 else {
            Core.absdiff(gray, previous, difference)
            (Core.mean(difference).`val`[0] / 255.0).coerceIn(0.0, 1.0)
        }
        gray.copyTo(previous)
        return change
    }
    override fun close() {
        previous.release(); small.release(); gray.release(); difference.release()
    }
}
