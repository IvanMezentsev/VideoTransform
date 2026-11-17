package com.example.app.processing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs

enum class Interpolation(val openCvFlag: Int) {
    NEAREST(Imgproc.INTER_NEAREST),
    BILINEAR(Imgproc.INTER_LINEAR),
    BICUBIC(Imgproc.INTER_CUBIC),
    LANCZOS4(Imgproc.INTER_LANCZOS4)
}

enum class TransformType { AFFINE, PERSPECTIVE }

data class TimedTransformResult(val pixels: Mat, val processingTimeMs: Double)

class GeometricProcessor {
    /**
     * Matrix maps source to destination, 2x3 affine or 3x3 homography.
     * All native work runs on IO. Inputs remain caller-owned and must not be changed
     * or released until completion. Caller releases the returned Mat.
     * Validation/OpenCV exceptions propagate; cancellation releases undelivered output.
     */
    suspend fun transform(
        source: Mat,
        matrix: Mat,
        outputSize: Size,
        type: TransformType,
        interpolation: Interpolation
    ): Mat = transformMeasured(source, matrix, outputSize, type, interpolation).pixels

    /** processingTimeMs includes only the native warp call, excluding validation and dispatch. */
    suspend fun transformMeasured(
        source: Mat,
        matrix: Mat,
        outputSize: Size,
        type: TransformType,
        interpolation: Interpolation,
        destinationBuffer: Mat? = null
    ): TimedTransformResult {
        var destination: Mat? = null
        try {
            return withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                check(OpenCvRuntime.isReady) { "OpenCV is unavailable" }
                require(!source.empty() && source.dims() == 2) { "Expected a nonempty image" }
                require(source.depth() in setOf(CvType.CV_8U, CvType.CV_16U, CvType.CV_16S, CvType.CV_32F, CvType.CV_64F)) {
                    "Unsupported image depth"
                }
                require(listOf(outputSize.width, outputSize.height).all {
                    it.isFinite() && it >= 1 && it <= Int.MAX_VALUE && it % 1.0 == 0.0
                }) { "Output dimensions must be positive integers" }
                validateMatrix(matrix, type)
                require(destinationBuffer !== source && destinationBuffer !== matrix) { "Output must not alias inputs" }
                val output = destinationBuffer ?: Mat().also { destination = it }
                val startedNs = System.nanoTime()
                when (type) {
                    TransformType.AFFINE -> Imgproc.warpAffine(
                        source, output, matrix, outputSize, interpolation.openCvFlag,
                        Core.BORDER_CONSTANT, Scalar.all(0.0)
                    )
                    TransformType.PERSPECTIVE -> Imgproc.warpPerspective(
                        source, output, matrix, outputSize, interpolation.openCvFlag,
                        Core.BORDER_CONSTANT, Scalar.all(0.0)
                    )
                }
                val durationMs = (System.nanoTime() - startedNs) / 1_000_000.0
                currentCoroutineContext().ensureActive()
                TimedTransformResult(output, durationMs)
            }
        } catch (error: Throwable) {
            destination?.release()
            throw error
        }
    }

    private fun validateMatrix(matrix: Mat, type: TransformType) {
        val rows = if (type == TransformType.AFFINE) 2 else 3
        require(matrix.dims() == 2 && matrix.cols() == 3 && matrix.rows() == rows) {
            "Expected ${rows}x3 transform matrix"
        }
        require(matrix.channels() == 1 && matrix.depth() in setOf(CvType.CV_32F, CvType.CV_64F)) {
            "Transform matrix must be single-channel float or double"
        }
        require(Core.checkRange(matrix)) { "Transform matrix contains non-finite values" }
        val values = Array(rows) { r -> DoubleArray(3) { c -> matrix.get(r, c)[0] } }
        val determinant = if (rows == 2) {
            values[0][0] * values[1][1] - values[0][1] * values[1][0]
        } else {
            val a = values[0]; val b = values[1]; val c = values[2]
            a[0] * (b[1] * c[2] - b[2] * c[1]) -
                a[1] * (b[0] * c[2] - b[2] * c[0]) +
                a[2] * (b[0] * c[1] - b[1] * c[0])
        }
        require(determinant.isFinite() && abs(determinant) > 0.0) { "Singular transform matrix" }
    }
}
