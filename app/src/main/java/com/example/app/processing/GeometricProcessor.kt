package com.example.app.processing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

enum class Interpolation(val openCvFlag: Int) {
    NEAREST(Imgproc.INTER_NEAREST),
    BILINEAR(Imgproc.INTER_LINEAR),
    BICUBIC(Imgproc.INTER_CUBIC),
    LANCZOS4(Imgproc.INTER_LANCZOS4)
}

enum class TransformType { AFFINE, PERSPECTIVE }

class GeometricProcessor {
    /**
     * Matrix maps source to destination. Caller owns inputs and returned Mat.
     * Inputs must stay alive and unchanged until this call finishes.
     */
    suspend fun transform(
        source: Mat,
        matrix: Mat,
        outputSize: Size,
        type: TransformType,
        interpolation: Interpolation
    ): Mat {
        check(OpenCvRuntime.isReady) { "OpenCV is unavailable" }
        val destination = Mat()
        try {
            withContext(Dispatchers.Default) {
                check(OpenCvRuntime.isReady) { "OpenCV is unavailable" }
                require(!source.empty())
                require(outputSize.width.isFinite() && outputSize.height.isFinite())
                require(outputSize.width >= 1 && outputSize.height >= 1)
                require(matrix.cols() == 3 && matrix.rows() == if (type == TransformType.AFFINE) 2 else 3)
                require(matrix.channels() == 1 && matrix.depth() in setOf(CvType.CV_32F, CvType.CV_64F))
                when (type) {
                    TransformType.AFFINE -> Imgproc.warpAffine(source, destination, matrix, outputSize, interpolation.openCvFlag)
                    TransformType.PERSPECTIVE -> Imgproc.warpPerspective(source, destination, matrix, outputSize, interpolation.openCvFlag)
                }
            }
            return destination
        } catch (error: Throwable) {
            destination.release()
            throw error
        }
    }
}
