package com.example.app.processing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size

/** Owns output pixels; close after use. Inputs remain borrowed. */
class ProcessedFrame(
    val pixels: Mat,
    val decision: ProcessingDecision,
    val processingTimeMs: Double,
    private val ownsPixels: Boolean = true,
    val selectionTimeMs: Double? = null
) : AutoCloseable {
    override fun close() { if (ownsPixels) pixels.release() }
}

class AdaptiveProcessingPipeline(
    private val processor: GeometricProcessor = GeometricProcessor(),
    private val selector: AdaptiveSelector = AdaptiveSelector()
) {
    private val mutableSettings = MutableStateFlow(SelectionSettings())
    val settings = mutableSettings.asStateFlow()
    private val mutex = Mutex()
    private var previous: ProcessingDecision? = null
    private var previousSettings: SelectionSettings? = null

    fun configure(settings: SelectionSettings) {
        mutableSettings.value = settings
    }

    /** Clears hysteresis between source sessions; call before processing a new stream. */
    suspend fun reset() = mutex.withLock {
        previous = null
        previousSettings = null
    }

    /**
     * Supply only geometrically valid candidate matrices for this frame.
     * Selector never invents or truncates a homography into an affine matrix.
     * Configuration changes apply to the next frame. Processing is sequential.
     */
    suspend fun process(
        source: Mat,
        affineMatrix: Mat?,
        homography: Mat?,
        outputSize: Size,
        inputs: SelectionInputs,
        outputBuffer: Mat? = null
    ): ProcessedFrame {
        var undelivered: ProcessedFrame? = null
        try {
        return withContext(Dispatchers.IO) { mutex.withLock {
        val settings = mutableSettings.value
        val selectionStarted = System.nanoTime()
        val decision = selector.select(
            inputs.copy(affineAvailable = affineMatrix != null, perspectiveAvailable = homography != null),
            settings,
            previous.takeIf { settings == previousSettings }
        )
        val selectionTimeMs = (System.nanoTime() - selectionStarted) / 1_000_000.0
        val identity = if (decision.mode == SelectionMode.AUTOMATIC && decision.geometry == GeometryRequirement.NONE)
            Mat.eye(2, 3, CvType.CV_64F) else null
        val measured = try {
            val matrix = identity ?: when (decision.transform) {
                TransformType.AFFINE -> requireNotNull(affineMatrix)
                TransformType.PERSPECTIVE -> requireNotNull(homography)
            }
            processor.transformMeasured(source, matrix, outputSize, decision.transform, decision.interpolation, outputBuffer)
        } finally { identity?.release() }
        val pixels = measured.pixels
        try {
            val result = ProcessedFrame(pixels, decision, measured.processingTimeMs, ownsPixels = outputBuffer == null, selectionTimeMs = selectionTimeMs)
            previous = decision
            previousSettings = settings
            undelivered = result
            result
        } catch (error: Throwable) {
            if (outputBuffer == null) pixels.release()
            throw error
        }
        } }
        } catch (error: Throwable) {
            undelivered?.close()
            throw error
        }
    }
}
