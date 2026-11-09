package com.example.app.evaluation

import com.example.app.model.ExperimentScenario
import com.example.app.model.FrameMetadata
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

    /** Call before the reception loop so FPS includes waiting for its first frame. */
    suspend fun start() = mutex.withLock {
        monitor.start()
        started = true
    }

    suspend fun record(
        metadata: FrameMetadata,
        scenario: ExperimentScenario,
        processed: ProcessedFrame,
        reference: VideoFrame? = null
    ): ExperimentRecord = mutex.withLock {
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
        val quality = if (reference == null) QualityMetrics()
            else evaluator.evaluate(reference.pixels, processed.pixels)
        ExperimentRecord(
            metadata.timestampUs, metadata.frameId, scenario,
            processed.decision.transform, processed.decision.interpolation,
            processed.processingTimeMs, quality, resources, reference?.metadata?.frameId
        ).also { logger.append(it) }
    }
}
