package com.example.app.evaluation

import com.example.app.processing.OpenCvRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Aligned CV_8U images, grayscale/BGR/BGRA, equal dimensions. Inputs are borrowed.
 * All metrics use 8-bit grayscale luminance (alpha ignored), peak=255.
 * SSIM is GLOBAL population-statistic SSIM, not Gaussian-window MSSIM.
 * NCC is centered Pearson correlation, undefined (null) when either variance is zero.
 */
class ImageQualityMetrics : QualityEvaluator {
    override suspend fun evaluate(reference: Mat, processed: Mat): QualityMetrics =
        withContext(Dispatchers.Default) {
            currentCoroutineContext().ensureActive()
            check(OpenCvRuntime.isReady) { "OpenCV is unavailable" }
            require(!reference.empty() && !processed.empty())
            require(reference.dims() == 2 && processed.dims() == 2 && reference.size() == processed.size()) {
                "Frames must have equal, aligned dimensions"
            }
            require(reference.type() == processed.type()) { "Frames must use the same pixel format" }
            require(reference.depth() == CvType.CV_8U && reference.channels() in setOf(1, 3, 4)) {
                "Expected 8-bit grayscale, BGR or BGRA"
            }
            val owned = mutableListOf<Mat>()
            fun mat() = Mat().also { owned.add(it) }
            try {
                fun luminance(image: Mat): Mat {
                    val gray = mat()
                    when (image.channels()) {
                        1 -> image.copyTo(gray)
                        3 -> Imgproc.cvtColor(image, gray, Imgproc.COLOR_BGR2GRAY)
                        4 -> Imgproc.cvtColor(image, gray, Imgproc.COLOR_BGRA2GRAY)
                    }
                    return mat().also { gray.convertTo(it, CvType.CV_64F) }
                }
                val a = luminance(reference)
                val b = luminance(processed)
                currentCoroutineContext().ensureActive()
                val count = a.total().toDouble()
                val meanA = Core.mean(a).`val`[0]
                val meanB = Core.mean(b).`val`[0]
                val centeredA = mat()
                val centeredB = mat()
                Core.subtract(a, Scalar.all(meanA), centeredA)
                Core.subtract(b, Scalar.all(meanB), centeredB)
                val sumVarA = centeredA.dot(centeredA)
                val sumVarB = centeredB.dot(centeredB)
                val sumCovariance = centeredA.dot(centeredB)
                val varianceA = sumVarA / count
                val varianceB = sumVarB / count
                val covariance = sumCovariance / count
                val mse = Core.norm(a, b, Core.NORM_L2SQR) / count
                val c1 = (0.01 * 255) * (0.01 * 255)
                val c2 = (0.03 * 255) * (0.03 * 255)
                val ssim = ((2 * meanA * meanB + c1) * (2 * covariance + c2)) /
                    ((meanA * meanA + meanB * meanB + c1) * (varianceA + varianceB + c2))
                val ncc = if (sumVarA <= 0.0 || sumVarB <= 0.0) null
                    else (sumCovariance / sqrt(sumVarA * sumVarB)).coerceIn(-1.0, 1.0)
                currentCoroutineContext().ensureActive()
                QualityMetrics(
                    mse = mse,
                    psnr = if (mse == 0.0) Double.POSITIVE_INFINITY else 10 * log10(255.0 * 255.0 / mse),
                    ssim = ssim.coerceIn(-1.0, 1.0),
                    ambe = abs(meanA - meanB),
                    ncc = ncc
                )
            } finally {
                owned.asReversed().forEach { it.release() }
            }
        }
}
