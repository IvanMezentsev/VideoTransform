package com.example.app.evaluation

import com.example.app.model.ExperimentScenario
import com.example.app.model.PoseEvaluation
import com.example.app.model.NetworkFrameMetadata
import com.example.app.processing.Interpolation
import com.example.app.processing.ProcessingDecision
import com.example.app.processing.TransformType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** Durations are wall-clock milliseconds; null means not performed or measured. */
data class FrameTimings(
    val sourceConversionMs: Double? = null,
    val geometryObservationMs: Double? = null,
    val selectionMs: Double? = null,
    val localizationMs: Double? = null,
    val lanczosReferenceMs: Double? = null,
    val qualityMs: Double? = null,
    val previewMs: Double? = null,
    val callbackBeforeLogMs: Double? = null,
    val mapGrayscaleMs: Double? = null,
    val mapOrbMs: Double? = null,
    val mapMatchingMs: Double? = null,
    val mapFilterMs: Double? = null,
    val mapRansacMs: Double? = null,
    val mapIndexUpdateMs: Double? = null
)

data class ExperimentRecord(
    val timestampUs: Long,
    val frameId: Long,
    val scenario: ExperimentScenario,
    val transform: TransformType,
    val interpolation: Interpolation,
    val processingTimeMs: Double,
    val quality: QualityMetrics,
    val resources: ResourceMetrics,
    val referenceFrameId: Long? = null,
    val poseEvaluation: PoseEvaluation? = null,
    val selectionDecision: ProcessingDecision? = null,
    /** Simulator label for evaluation only; never passed to the selector. */
    val groundTruthDistortion: String? = null,
    val geometryEvaluation: GeometryEvaluation? = null,
    val orientationMode: String? = null,
    val orientationStatus: String? = null,
    val orientationReferenceRadians: Double? = null,
    val orientationErrorDegrees: Double? = null,
    val network: NetworkFrameMetadata? = null,
    val timings: FrameTimings = FrameTimings()
)

/** Use File(context.filesDir, "experiments"). One new CSV per logger/experiment. */
class ExperimentLogger(
    directory: File,
    fileName: String = "experiment-${UUID.randomUUID()}.csv",
    private val flushEachRow: Boolean = true
) {
    init {
        require(fileName == File(fileName).name && fileName.endsWith(".csv"))
    }
    val file = File(directory, fileName)
    private val mutex = Mutex()
    private var initialized = false

    private var writer: java.io.BufferedWriter? = null
    private var closed = false

    /** Buffered sessions flush on snapshot/stop, or at least once per second. */
    private var lastFlushNs = 0L
    suspend fun append(record: ExperimentRecord) = withContext(Dispatchers.IO) {
        require(record.processingTimeMs.isFinite() && record.processingTimeMs >= 0)
        mutex.withLock {
            check(!closed) { "Experiment logger is closed" }
            if (!initialized) {
                val parent = requireNotNull(file.parentFile)
                if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create $parent")
                if (!file.createNewFile()) throw IOException("Experiment file already exists: $file")
                writer = file.bufferedWriter(Charsets.UTF_8)
                writer!!.write(HEADER)
                writer!!.newLine()
                initialized = true
            }
            val output = if (flushEachRow) {
                writer ?: java.io.FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8)
            } else requireNotNull(writer)
            try {
                output.write(encode(record))
                output.newLine()
                val now = System.nanoTime()
                if (flushEachRow || now - lastFlushNs >= 1_000_000_000L) {
                    output.flush()
                    lastFlushNs = now
                }
            } finally {
                if (flushEachRow) { output.close(); writer = null }
            }
        }
    }

    suspend fun flush() = withContext(Dispatchers.IO) {
        mutex.withLock { writer?.flush() }
    }

    /** Session owner calls in a NonCancellable finally, including decoder/network failures. */
    suspend fun close() = withContext(Dispatchers.IO) {
        mutex.withLock {
            try { writer?.close() } finally { writer = null; closed = true }
        }
    }

    companion object {
        const val HEADER = "timestamp_us;frame_id;reference_frame_id;scenario;transform;interpolation;processing_time_ms;mse;psnr_db;ssim_global;ambe;ncc_centered;ram_pss_bytes;cpu_capacity_percent;fps;java_heap_bytes;localization_status;localization_time_ms;matches;inliers;estimated_x_px;estimated_y_px;estimated_theta_rad;ground_truth_x_px;ground_truth_y_px;ground_truth_theta_rad;position_error_px;position_error_m;angle_error_deg;ground_truth_timestamp_s;speed_m_s;angular_speed_rad_s;lighting;selection_mode;geometry_requirement;decision_reason;telemetry_source;input_v_m_s;input_w_rad_s;input_linear_normalized;input_angular_normalized;input_frame_change;input_system_load;motion_signal;selection_pressure;quality_cap;ground_truth_distortion;geometry_observation_status;affine_residual_px;perspective_residual_px;correction_rmse_px;correction_samples;orientation_mode;orientation_status;orientation_reference_rad;orientation_reference_error_deg;dataset_id;stream_id;stream_mode;skipped_frames;cumulative_yaw_rad;source_conversion_ms;geometry_observation_ms;selection_ms;localization_work_ms;lanczos_reference_ms;quality_metrics_ms;preview_ms;callback_before_log_ms;map_grayscale_ms;map_orb_ms;map_matching_ms;map_filter_ms;map_ransac_ms;map_index_update_ms"

        internal fun encode(record: ExperimentRecord): String = with(record) {
            listOf(
                timestampUs, frameId, referenceFrameId, scenario.name, transform.name, interpolation.name,
                processingTimeMs, quality.mse, quality.psnr, quality.ssim, quality.ambe, quality.ncc,
                resources.processRamBytes, resources.processCpuPercent, resources.fps, resources.javaHeapBytes,
                poseEvaluation?.localization?.status?.name, poseEvaluation?.localization?.durationMs,
                poseEvaluation?.localization?.matches, poseEvaluation?.localization?.inliers,
                poseEvaluation?.localization?.pose?.x, poseEvaluation?.localization?.pose?.y,
                poseEvaluation?.localization?.pose?.theta, poseEvaluation?.truth?.pose?.x,
                poseEvaluation?.truth?.pose?.y, poseEvaluation?.truth?.pose?.theta,
                poseEvaluation?.positionErrorPx, poseEvaluation?.positionErrorM, poseEvaluation?.angleErrorDegrees,
                poseEvaluation?.truth?.timestampSeconds, poseEvaluation?.truth?.speedMetersPerSecond,
                poseEvaluation?.truth?.angularSpeedRadiansPerSecond, poseEvaluation?.truth?.lighting,
                selectionDecision?.mode?.name, selectionDecision?.geometry?.name, selectionDecision?.reason,
                selectionDecision?.inputs?.telemetrySource?.name,
                selectionDecision?.inputs?.telemetry?.linearMetersPerSecond,
                selectionDecision?.inputs?.telemetry?.angularRadiansPerSecond,
                selectionDecision?.inputs?.robotSpeed, selectionDecision?.inputs?.angularSpeed,
                selectionDecision?.inputs?.frameChange, selectionDecision?.inputs?.systemLoad,
                selectionDecision?.motion, selectionDecision?.pressure, selectionDecision?.qualityCap?.name,
                groundTruthDistortion,
                if (selectionDecision?.mode == com.example.app.processing.SelectionMode.AUTOMATIC)
                    if (selectionDecision.inputs.observedGeometry == null) "UNAVAILABLE" else "OBSERVED" else "MANUAL",
                selectionDecision?.inputs?.observedGeometry?.affineDeviationPx,
                selectionDecision?.inputs?.observedGeometry?.perspectiveDeviationPx,
                geometryEvaluation?.rmsePx, geometryEvaluation?.samples,
                orientationMode, orientationStatus, orientationReferenceRadians, orientationErrorDegrees,
                network?.datasetId, network?.streamId, network?.streamMode, network?.skippedFrames, network?.cumulativeYawRadians,
                timings.sourceConversionMs, timings.geometryObservationMs, timings.selectionMs, timings.localizationMs,
                timings.lanczosReferenceMs, timings.qualityMs, timings.previewMs, timings.callbackBeforeLogMs,
                timings.mapGrayscaleMs, timings.mapOrbMs, timings.mapMatchingMs, timings.mapFilterMs,
                timings.mapRansacMs, timings.mapIndexUpdateMs
            ).joinToString(";") { value ->
                // Spreadsheet-friendly numbers for locales using comma decimals.
                when (value) {
                    null -> ""
                    is Double -> value.toString().replace('.', ',')
                    else -> value.toString()
                }
            }
        }
    }
}
