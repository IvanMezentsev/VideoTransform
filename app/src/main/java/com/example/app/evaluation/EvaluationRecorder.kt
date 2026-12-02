package com.example.app.evaluation

import com.example.app.model.ExperimentScenario
import com.example.app.model.FrameMetadata
import com.example.app.model.PoseEvaluation
import com.example.app.model.VideoFrame
import com.example.app.processing.ProcessedFrame
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Records one completed frame at a time. Does not take ownership of any input Mats. */
class EvaluationRecorder(
    private val logger: ExperimentLogger,
    private val evaluator: QualityEvaluator = ImageQualityMetrics(),
    private val monitor: PerformanceMonitor = PerformanceMonitor()
) {
    private val mutex = Mutex()
    private var started = false
    private var closed = false

    /** Owns the evaluator workspace and logger lifetime; call in a NonCancellable finally. */
    suspend fun close() = mutex.withLock {
        if (!closed) {
            closed = true
            try { (evaluator as? ImageQualityMetrics)?.release() } finally { logger.close() }
        }
    }

    /** Call before the reception loop so FPS includes waiting for its first frame. */
    suspend fun start() = mutex.withLock {
        check(!closed) { "Evaluation recorder is closed" }
        monitor.start()
        started = true
    }

    suspend fun record(
        metadata: FrameMetadata,
        scenario: ExperimentScenario,
        processed: ProcessedFrame,
        reference: VideoFrame? = null,
        poseEvaluation: PoseEvaluation? = null,
        groundTruthDistortion: String? = null,
        geometryEvaluation: GeometryEvaluation? = null,
        orientationMode: String? = null,
        orientationStatus: String? = null,
        orientationReferenceRadians: Double? = null,
        orientationErrorDegrees: Double? = null,
        timings: FrameTimings = FrameTimings(),
        callbackStartedNs: Long? = null,
        qualityReference: QualityReference = QualityReference.NONE
    ): ExperimentRecord = mutex.withLock {
        check(!closed) { "Evaluation recorder is closed" }
        if (!started) {
            monitor.start()
            started = true
        }
        if (reference != null) {
            require(reference.metadata.frameId == (metadata.groundTruth?.referenceFrameId ?: metadata.frameId)) {
                "Reference frame ID does not match the experiment frame"
            }
        }
        monitor.recordFrame(processed.processingTimeMs)
        val resources = monitor.sample()
        val qualityStarted = System.nanoTime()
        val quality = if (reference == null) QualityMetrics()
            else evaluator.evaluate(reference.pixels, processed.pixels)
        val qualityMs = if (reference == null) null else (System.nanoTime() - qualityStarted) / 1_000_000.0
        val measuredTimings = timings.copy(qualityMs = qualityMs,
            callbackBeforeLogMs = callbackStartedNs?.let { (System.nanoTime() - it) / 1_000_000.0 })
        ExperimentRecord(
            metadata.timestampUs, metadata.frameId, scenario,
            processed.decision.transform, processed.decision.interpolation,
            processed.processingTimeMs, quality, resources, reference?.metadata?.frameId, poseEvaluation, processed.decision, groundTruthDistortion, geometryEvaluation,
            orientationMode, orientationStatus, orientationReferenceRadians, orientationErrorDegrees, metadata.network, measuredTimings,
            qualityReference
        ).also { logger.append(it) }
    }
}
