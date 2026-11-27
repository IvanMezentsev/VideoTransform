package com.example.app.processing

import android.content.Context
import android.graphics.BitmapFactory
import com.example.app.data.SimulatorDataset
import com.example.app.model.LocalizationResult
import com.example.app.model.LocalizationStatus
import com.example.app.model.RobotPose
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvException
import org.opencv.core.KeyPoint
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Experimental visual localization: ORB features matched against a local region of the known map.
 * An optional external heading may be supplied for geometric correction; its origin
 * is declared by the session, including the explicit ideal Ground Truth mode.
 * The caller owns processed pixels and the source->processed matrix.
 */
data class MapMatchingTimings(
    val grayscaleMs: Double? = null,
    val orbMs: Double? = null,
    val matchingMs: Double? = null,
    val filterMs: Double? = null,
    val ransacMs: Double? = null,
    val indexUpdateMs: Double? = null
)

class MapLocalizer private constructor(
    private val mapGray: Mat,
    private val mapWidth: Int,
    private val mapHeight: Int,
    initialPose: RobotPose,
    mapFeatureLimit: Int
) : AutoCloseable {
    private var mapPoints: Array<out KeyPoint> = emptyArray()
    private val mapDescriptors = Mat()
    private val mapOrb = ORB.create(mapFeatureLimit, 1.2f, 8, 31, 0, 2, ORB.HARRIS_SCORE, 31, 8)
    val indexedDescriptorCount: Int get() = mapDescriptors.rows()
    private var indexX = initialPose.x
    private var indexY = initialPose.y
    private var lastPose = initialPose
    private var failures = 0
    private val orb = ORB.create(1500, 1.2f, 8, 31, 0, 2, ORB.HARRIS_SCORE, 31, 8)
    private val matcher = BFMatcher.create(Core.NORM_HAMMING, false)
    private val gray = Mat()
    private val descriptors = Mat()
    private val keypoints = MatOfKeyPoint()
    private val emptyMask = Mat()
    private var lastObservedMapping: List<Double>? = null
    var lastMatchingTimings: MapMatchingTimings = MapMatchingTimings()
        private set
    var lastObservationResult: LocalizationResult? = null
        private set

    /** Estimates only observable geometric residuals using frame-to-map matches. */
    fun observeGeometry(frame: Mat, referenceTheta: Double? = null): ObservedGeometry? {
        lastObservationResult = null
        val identity = Mat.eye(2, 3, org.opencv.core.CvType.CV_64F)
        try {
            lastObservationResult = estimate(frame, identity, frame.cols(), frame.rows())
            return lastObservedMapping?.let { ObservedGeometryEstimator.estimate(it, frame.cols(), frame.rows(), referenceTheta) }
        } finally { identity.release() }
    }

    /**
     * Reuses the latest source-to-map observation. In corrected-axis mode the
     * output center and axis are mapped through inverse correction into the source.
     * A failed source observation remains failed; it is not replaced with GT.
     */
    fun reuseObservation(sourceToProcessed: Mat, width: Int, height: Int, correctedAxes: Boolean): LocalizationResult {
        val result = requireNotNull(lastObservationResult) { "No observation for this frame" }
        if (!correctedAxes || result.status != LocalizationStatus.SUCCESS) return result
        val mapping = lastObservedMapping ?: return result.copy(status = LocalizationStatus.UNRELIABLE, pose = null)
        val transform = Mat.eye(3, 3, org.opencv.core.CvType.CV_64F)
        val inverse = Mat()
        val sourceToWorld = Mat(3, 3, org.opencv.core.CvType.CV_64F)
        try {
            for (row in 0 until sourceToProcessed.rows()) {
                for (col in 0..2) transform.put(row, col, sourceToProcessed.get(row, col)[0])
            }
            sourceToWorld.put(0, 0, *mapping.toDoubleArray())
            if (Core.invert(transform, inverse) == 0.0)
                return result.copy(status = LocalizationStatus.UNRELIABLE, pose = null)
            val centerPixel = Point((width - 1) / 2.0, (height - 1) / 2.0)
            fun world(p: Point): Point? = project(inverse, p)?.let { project(sourceToWorld, it) }
            val center = world(centerPixel) ?: return result.copy(status = LocalizationStatus.UNRELIABLE, pose = null)
            val xAxis = world(Point(centerPixel.x + 30.0, centerPixel.y))
                ?: return result.copy(status = LocalizationStatus.UNRELIABLE, pose = null)
            val yAxis = world(Point(centerPixel.x, centerPixel.y + 30.0))
                ?: return result.copy(status = LocalizationStatus.UNRELIABLE, pose = null)
            val xx = (xAxis.x - center.x) / 30.0
            val xy = (xAxis.y - center.y) / 30.0
            val yx = (yAxis.x - center.x) / 30.0
            val yy = (yAxis.y - center.y) / 30.0
            val sx = hypot(xx, xy)
            val sy = hypot(yx, yy)
            val orthogonality = if (sx > 0 && sy > 0) kotlin.math.abs((xx * yx + xy * yy) / (sx * sy)) else 1.0
            if (center.x !in 0.0..mapWidth.toDouble() || center.y !in 0.0..mapHeight.toDouble() ||
                sx !in 0.75..1.25 || sy !in 0.75..1.25 || xx * yy - xy * yx <= 0.0 ||
                orthogonality > 0.25 || hypot(center.x - lastPose.x, center.y - lastPose.y) > minOf(700.0, 150.0 + failures * 8.0))
                return result.copy(status = LocalizationStatus.UNRELIABLE, pose = null)
            return result.copy(pose = RobotPose(center.x, center.y, atan2(xy, xx)))
        } finally {
            transform.release(); inverse.release(); sourceToWorld.release()
        }
    }

    fun estimate(processed: Mat, sourceToProcessed: Mat, sourceWidth: Int, sourceHeight: Int): LocalizationResult {
        val started = System.nanoTime()
        lastObservedMapping = null
        lastMatchingTimings = MapMatchingTimings()
        val result = estimateFrame(processed, sourceToProcessed, sourceWidth, sourceHeight)
        if (result.pose != null) {
            lastPose = result.pose
            failures = 0
            if (hypot(lastPose.x - indexX, lastPose.y - indexY) > 250.0) {
                val indexStarted = System.nanoTime()
                updateIndex(lastPose.x, lastPose.y)
                lastMatchingTimings = lastMatchingTimings.copy(indexUpdateMs = (System.nanoTime() - indexStarted) / 1_000_000.0)
            }
        } else failures++
        return result.copy(durationMs = (System.nanoTime() - started) / 1_000_000.0)
    }

    private fun estimateFrame(processed: Mat, sourceToProcessed: Mat, sourceWidth: Int, sourceHeight: Int): LocalizationResult {
        val started = System.nanoTime()
        fun outcome(status: LocalizationStatus, pose: RobotPose? = null, matches: Int = 0, inliers: Int = 0) =
            LocalizationResult(status, pose, matches, inliers, (System.nanoTime() - started) / 1_000_000.0)
        val pairs = ArrayList<MatOfDMatch>()
        val src = MatOfPoint2f()
        val dst = MatOfPoint2f()
        val mask = Mat()
        var homography: Mat? = null
        try {
            var stageStarted = System.nanoTime()
            Imgproc.cvtColor(processed, gray, Imgproc.COLOR_BGR2GRAY)
            lastMatchingTimings = lastMatchingTimings.copy(grayscaleMs = (System.nanoTime() - stageStarted) / 1_000_000.0)
            stageStarted = System.nanoTime()
            orb.detectAndCompute(gray, emptyMask, keypoints, descriptors)
            lastMatchingTimings = lastMatchingTimings.copy(orbMs = (System.nanoTime() - stageStarted) / 1_000_000.0)
            if (descriptors.empty() || mapDescriptors.rows() < 2) return outcome(LocalizationStatus.NO_FEATURES)
            val points = keypoints.toArray()
            stageStarted = System.nanoTime()
            matcher.knnMatch(descriptors, mapDescriptors, pairs, 2)
            lastMatchingTimings = lastMatchingTimings.copy(matchingMs = (System.nanoTime() - stageStarted) / 1_000_000.0)
            stageStarted = System.nanoTime()
            val bestByMapIndex = HashMap<Int, org.opencv.core.DMatch>()
            for (pair in pairs) {
                val matches = pair.toArray()
                if (matches.size < 2 || matches[0].distance >= 0.75f * matches[1].distance) continue
                val match = matches[0]
                val existing = bestByMapIndex[match.trainIdx]
                if (existing == null || match.distance < existing.distance) bestByMapIndex[match.trainIdx] = match
            }
            val matches = bestByMapIndex.values.toList()
            lastMatchingTimings = lastMatchingTimings.copy(filterMs = (System.nanoTime() - stageStarted) / 1_000_000.0)
            if (matches.size < 8) return outcome(LocalizationStatus.INSUFFICIENT_MATCHES, matches = matches.size)
            src.fromList(matches.map { points[it.queryIdx].pt })
            dst.fromList(matches.map { mapPoints[it.trainIdx].pt })
            stageStarted = System.nanoTime()
            homography = Calib3d.findHomography(src, dst, Calib3d.RANSAC, 4.0, mask, 1500, 0.995)
            lastMatchingTimings = lastMatchingTimings.copy(ransacMs = (System.nanoTime() - stageStarted) / 1_000_000.0)
            if (homography.empty()) return outcome(LocalizationStatus.UNRELIABLE, matches = matches.size)
            val accepted = matches.indices.filter { mask.get(it, 0)?.get(0) == 1.0 }
            if (accepted.size < 8 || accepted.size.toDouble() / matches.size < 0.4)
                return outcome(LocalizationStatus.UNRELIABLE, matches = matches.size, inliers = accepted.size)
            val inlierPoints = accepted.map { points[matches[it].queryIdx].pt }
            val extentX = inlierPoints.maxOf { it.x } - inlierPoints.minOf { it.x }
            val extentY = inlierPoints.maxOf { it.y } - inlierPoints.minOf { it.y }
            if (extentX < processed.cols() * 0.12 || extentY < processed.rows() * 0.12)
                return outcome(LocalizationStatus.UNRELIABLE, matches = matches.size, inliers = accepted.size)

            lastObservedMapping = (0 until 3).flatMap { row ->
                (0 until 3).map { col -> homography.get(row, col)[0] }
            }

            // H maps processed pixels -> world. Compose it with source -> processed to
            // recover the original camera center and axis, including projective settings.
            val cameraCenter = Point((sourceWidth - 1) / 2.0, (sourceHeight - 1) / 2.0)
            fun world(p: Point): Point? = project(sourceToProcessed, p)?.let { project(homography, it) }
            val center = world(cameraCenter) ?: return outcome(LocalizationStatus.UNRELIABLE, matches = matches.size, inliers = accepted.size)
            val xAxis = world(Point(cameraCenter.x + 30.0, cameraCenter.y))
                ?: return outcome(LocalizationStatus.UNRELIABLE, matches = matches.size, inliers = accepted.size)
            val yAxis = world(Point(cameraCenter.x, cameraCenter.y + 30.0))
                ?: return outcome(LocalizationStatus.UNRELIABLE, matches = matches.size, inliers = accepted.size)
            val xx = (xAxis.x - center.x) / 30.0
            val xy = (xAxis.y - center.y) / 30.0
            val yx = (yAxis.x - center.x) / 30.0
            val yy = (yAxis.y - center.y) / 30.0
            val sx = hypot(xx, xy)
            val sy = hypot(yx, yy)
            val orthogonality = if (sx > 0 && sy > 0) kotlin.math.abs((xx * yx + xy * yy) / (sx * sy)) else 1.0
            if (center.x !in 0.0..mapWidth.toDouble() || center.y !in 0.0..mapHeight.toDouble() ||
                sx !in 0.75..1.25 || sy !in 0.75..1.25 || xx * yy - xy * yx <= 0.0 || orthogonality > 0.25 ||
                hypot(center.x - lastPose.x, center.y - lastPose.y) > minOf(700.0, 150.0 + failures * 8.0))
                return outcome(LocalizationStatus.UNRELIABLE, matches = matches.size, inliers = accepted.size)
            return outcome(LocalizationStatus.SUCCESS, RobotPose(center.x, center.y, atan2(xy, xx)),
                matches.size, accepted.size)
        } catch (_: CvException) {
            return outcome(LocalizationStatus.UNRELIABLE)
        } finally {
            pairs.forEach { it.release() }
            src.release(); dst.release(); mask.release(); homography?.release()
        }
    }

    private fun updateIndex(centerX: Double, centerY: Double) {
        val left = (centerX.toInt() - 700).coerceIn(0, mapWidth - 1)
        val top = (centerY.toInt() - 700).coerceIn(0, mapHeight - 1)
        val right = (centerX.toInt() + 700).coerceIn(left + 1, mapWidth)
        val bottom = (centerY.toInt() + 700).coerceIn(top + 1, mapHeight)
        val roi = mapGray.submat(Rect(left, top, right - left, bottom - top))
        val keys = MatOfKeyPoint()
        try {
            mapOrb.detectAndCompute(roi, emptyMask, keys, mapDescriptors)
            mapPoints = keys.toArray().onEach { point ->
                point.pt = Point(point.pt.x + left, point.pt.y + top)
            }
            check(!mapDescriptors.empty()) { "Map region has no usable features" }
            indexX = centerX
            indexY = centerY
        } finally { roi.release(); keys.release() }
    }

    override fun close() {
        gray.release(); descriptors.release(); keypoints.release(); emptyMask.release()
        mapDescriptors.release(); mapGray.release(); mapOrb.clear(); orb.clear(); matcher.clear()
    }

    companion object {
        fun create(context: Context, dataset: SimulatorDataset, mapFeatureLimit: Int = 9000): MapLocalizer {
            require(mapFeatureLimit >= 8) { "Map feature limit must be at least 8" }
            val bitmap = dataset.mapBytes?.let { bytes ->
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } ?: if (dataset.mapBytes != null) error("Cannot decode network map") else
                context.assets.open(dataset.mapAsset).use { BitmapFactory.decodeStream(it) }
                    ?: error("Cannot decode world map")
            val rgba = Mat()
            val gray = Mat()
            try {
                require(bitmap.width == dataset.mapWidth && bitmap.height == dataset.mapHeight) {
                    "Map dimensions do not match dataset metadata"
                }
                Utils.bitmapToMat(bitmap, rgba)
                Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
                val localizer = MapLocalizer(gray, dataset.mapWidth, dataset.mapHeight, dataset.initialPose, mapFeatureLimit)
                try {
                    localizer.updateIndex(dataset.initialPose.x, dataset.initialPose.y)
                    return localizer
                } catch (error: Throwable) {
                    localizer.close()
                    throw error
                }
            } catch (error: Throwable) {
                gray.release()
                throw error
            } finally {
                bitmap.recycle(); rgba.release()
            }
        }

        private fun project(matrix: Mat, point: Point): Point? {
            val a = matrix.get(0, 0)[0] * point.x + matrix.get(0, 1)[0] * point.y + matrix.get(0, 2)[0]
            val b = matrix.get(1, 0)[0] * point.x + matrix.get(1, 1)[0] * point.y + matrix.get(1, 2)[0]
            val w = if (matrix.rows() == 2) 1.0 else
                matrix.get(2, 0)[0] * point.x + matrix.get(2, 1)[0] * point.y + matrix.get(2, 2)[0]
            if (!w.isFinite() || kotlin.math.abs(w) < 1e-9) return null
            val x = a / w
            val y = b / w
            return if (x.isFinite() && y.isFinite()) Point(x, y) else null
        }
    }
}
