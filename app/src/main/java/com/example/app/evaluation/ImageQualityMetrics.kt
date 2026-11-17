package com.example.app.evaluation

import com.example.app.processing.OpenCvRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Exact full-resolution 8-bit grayscale metrics. SSIM is global, NCC is centered.
 * One reusable workspace per evaluator, serialized by a mutex. Call release() at
 * session end. Never retains input frames; native allocations resize only on format changes.
 */
class ImageQualityMetrics : QualityEvaluator {
    private val mutex = Mutex()
    private var workspace: Workspace? = null

    override suspend fun evaluate(reference: Mat, processed: Mat): QualityMetrics =
        withContext(Dispatchers.IO) {
            mutex.withLock {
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
                val work = workspace ?: Workspace().also { workspace = it }
                work.luminance(reference, work.grayA, work.a)
                Core.meanStdDev(work.a, work.mean, work.deviation)
                val meanA = work.mean.get(0, 0)[0]
                val varianceA = work.deviation.get(0, 0)[0].let { it * it }
                val same = reference === processed
                if (!same) work.luminance(processed, work.grayB, work.b)
                val meanB: Double
                val varianceB: Double
                val covariance: Double
                val mse: Double
                if (same) {
                    meanB = meanA
                    varianceB = varianceA
                    covariance = varianceA
                    mse = 0.0
                } else {
                    Core.meanStdDev(work.b, work.mean, work.deviation)
                    meanB = work.mean.get(0, 0)[0]
                    varianceB = work.deviation.get(0, 0)[0].let { it * it }
                    covariance = work.a.dot(work.b) / work.a.total() - meanA * meanB
                    mse = Core.norm(work.a, work.b, Core.NORM_L2SQR) / work.a.total()
                }
                val c1 = 6.5025
                val c2 = 58.5225
                val ssim = ((2 * meanA * meanB + c1) * (2 * covariance + c2)) /
                    ((meanA * meanA + meanB * meanB + c1) * (varianceA + varianceB + c2))
                val ncc = if (varianceA <= 0.0 || varianceB <= 0.0) null
                    else (covariance / sqrt(varianceA * varianceB)).coerceIn(-1.0, 1.0)
                currentCoroutineContext().ensureActive()
                QualityMetrics(
                    mse = mse,
                    psnr = if (mse == 0.0) Double.POSITIVE_INFINITY else 10 * log10(65025.0 / mse),
                    ssim = ssim.coerceIn(-1.0, 1.0), ambe = abs(meanA - meanB), ncc = ncc
                )
            }
        }

    suspend fun release() = withContext(Dispatchers.IO) {
        mutex.withLock { workspace?.close(); workspace = null }
    }

    private class Workspace : AutoCloseable {
        val grayA = Mat()
        val grayB = Mat()
        val a = Mat()
        val b = Mat()
        val mean = MatOfDouble()
        val deviation = MatOfDouble()
        fun luminance(image: Mat, gray: Mat, output: Mat) {
            when (image.channels()) {
                1 -> image.convertTo(output, CvType.CV_64F)
                else -> {
                    Imgproc.cvtColor(image, gray,
                        if (image.channels() == 3) Imgproc.COLOR_BGR2GRAY else Imgproc.COLOR_BGRA2GRAY)
                    gray.convertTo(output, CvType.CV_64F)
                }
            }
        }
        override fun close() {
            grayA.release(); grayB.release(); a.release(); b.release()
            mean.release(); deviation.release()
        }
    }
}
