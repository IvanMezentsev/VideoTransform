package com.example.app.data

import android.content.Context
import com.example.app.model.ExperimentScenario
import com.example.app.model.RobotPose
import com.example.app.model.SimulatorTruth
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

enum class SimulatorVariant(val assetName: String) {
    BASELINE("baseline"), AFFINE("affine"), PERSPECTIVE("perspective"), DYNAMIC("dynamic")
}

/** Dataset is loaded only for the matching bundled scenario, never for a user file or MJPEG. */
class SimulatorDataset private constructor(
    val mapAsset: String,
    val mapWidth: Int,
    val mapHeight: Int,
    val frameWidth: Int,
    val frameHeight: Int,
    val metersPerPixel: Double,
    val initialPose: RobotPose,
    private val frames: List<SimulatorTruth>,
    val mapBytes: ByteArray? = null,
    val datasetId: String? = null
) {
    val frameCount: Int get() = frames.size
    fun truthFor(frameId: Long): SimulatorTruth? = if (frameId < 0 || frameId >= frames.size) null else frames.getOrNull(frameId.toInt())
        ?.takeIf { frameId >= 0 && it.frameId == frameId }

    companion object {
        /** Server data are kept separate from operational telemetry and used for evaluation/ideal heading. */
        fun fromNetwork(metadata: JSONObject, truth: JSONArray, map: ByteArray,
            scenario: ExperimentScenario, variant: SimulatorVariant): SimulatorDataset {
            require(metadata.getString("scenario") == scenario.name && metadata.getString("variant") == variant.assetName)
            val id = metadata.getString("dataset_id")
            require(id.matches(Regex("[0-9a-f]{24}")))
            val fps = metadata.getDouble("fps")
            val count = metadata.getInt("frame_count")
            require(fps.isFinite() && fps > 0 && count > 0 && truth.length() == count)
            val coordinates = metadata.getJSONObject("coordinate_system")
            val scale = coordinates.getDouble("world_scale_m_per_px")
            require(scale.isFinite() && scale > 0)
            val world = metadata.getJSONObject("world_size_px")
            val camera = metadata.getJSONObject("resolution_px")
            val initial = metadata.getJSONObject("initial_pose_gt")
            val pose = RobotPose(initial.getDouble("x"), initial.getDouble("y"), initial.getDouble("theta"))
            require(listOf(pose.x, pose.y, pose.theta).all { it.isFinite() })
            val frames = (0 until count).map { index ->
                val row = truth.getJSONObject(index)
                val frameId = row.getLong("frame_id")
                val timestamp = row.getDouble("timestamp_s")
                val framePose = RobotPose(row.getDouble("x"), row.getDouble("y"), row.getDouble("theta"))
                val v = row.getDouble("v")
                val w = row.getDouble("w")
                val lighting = row.getDouble("lighting")
                require(frameId == index.toLong() && kotlin.math.abs(timestamp - (index + 1) / fps) < 1e-6 &&
                    listOf(timestamp, framePose.x, framePose.y, framePose.theta, v, w, lighting).all { it.isFinite() })
                require(row.getString("variant") == variant.assetName)
                val type = row.getString("distortion_type")
                require(type in setOf("none", "affine", "perspective"))
                val matrix = row.getJSONArray("correction_matrix")
                require(matrix.length() == 3)
                val coefficients = (0 until 3).flatMap { y ->
                    val line = matrix.getJSONArray(y)
                    require(line.length() == 3)
                    (0 until 3).map { x -> line.getDouble(x) }
                }
                require(coefficients.all { it.isFinite() })
                SimulatorTruth(frameId, timestamp, framePose, v, w, lighting, type, coefficients)
            }
            val width = world.getInt("width")
            val height = world.getInt("height")
            val frameWidth = camera.getInt("width")
            val frameHeight = camera.getInt("height")
            require(width > 0 && height > 0 && frameWidth > 0 && frameHeight > 0)
            metadata.optJSONObject("camera_view_size_world_px")?.let { view ->
                require(view.getInt("width") == frameWidth && view.getInt("height") == frameHeight) {
                    "Camera scale is not supported by the current localizer"
                }
            }
            metadata.optJSONObject("camera_content_rect_px")?.let { rect ->
                require(rect.getInt("x") == 0 && rect.getInt("y") == 0 &&
                    rect.getInt("width") == frameWidth && rect.getInt("height") == frameHeight) {
                    "Camera padding is not supported by the current localizer"
                }
            }
            return SimulatorDataset("", width, height, frameWidth, frameHeight, scale, pose, frames, map, id)
        }

        fun load(context: Context, scenario: ExperimentScenario, variant: SimulatorVariant = SimulatorVariant.BASELINE): SimulatorDataset {
            val assets = context.applicationContext.assets
            val metadata = assets.open("dataset_metadata.json").bufferedReader().use { JSONObject(it.readText()) }
            val entry = metadata.getJSONObject("scenarios").getJSONObject(scenario.name)
            val variantEntry = entry.getJSONObject("variants").getJSONObject(variant.assetName)
            val expectedVideo = "${scenario.name.lowercase()}_${variant.assetName}_video.mp4"
            require(variantEntry.getString("video") == expectedVideo) { "Scenario video does not match metadata" }
            val world = metadata.getJSONObject("world_size_px")
            val camera = metadata.getJSONObject("camera_size_px")
            val coordinates = metadata.getJSONObject("coordinate_system")
            val scale = coordinates.getDouble("world_scale_m_per_px")
            require(scale.isFinite() && scale > 0)
            val fps = entry.getDouble("fps")
            require(fps.isFinite() && fps > 0)
            val array = assets.open(variantEntry.getString("ground_truth")).bufferedReader().use { JSONArray(it.readText()) }
            val expected = variantEntry.getInt("frame_count")
            require(array.length() == expected && expected > 0) { "Ground truth count does not match metadata" }
            val frames = (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val id = item.getLong("frame_id")
                val timestamp = item.getDouble("timestamp_s")
                val pose = RobotPose(item.getDouble("x"), item.getDouble("y"), item.getDouble("theta"))
                val speed = item.getDouble("v")
                val angular = item.getDouble("w")
                val lighting = item.getDouble("lighting")
                require(id == index.toLong() && kotlin.math.abs(timestamp - (index + 1) / fps) < 1e-6 &&
                    listOf(timestamp, pose.x, pose.y, pose.theta, speed, angular, lighting).all { it.isFinite() }) {
                    "Invalid ground truth for frame $index"
                }
                val distortion = item.getString("distortion_type")
                require(distortion in setOf("none", "affine", "perspective")) { "Invalid distortion type for frame $index" }
                val correction = item.getJSONArray("correction_matrix")
                require(correction.length() == 3)
                val coefficients = (0 until 3).flatMap { row ->
                    val values = correction.getJSONArray(row)
                    require(values.length() == 3)
                    (0 until 3).map { col -> values.getDouble(col) }
                }
                require(coefficients.all { it.isFinite() }) { "Invalid correction matrix for frame $index" }
                SimulatorTruth(id, timestamp, pose, speed, angular, lighting, distortion, coefficients)
            }
            val initial = metadata.getJSONObject("motion_model").getJSONObject("initial_pose")
            val initialPose = RobotPose(initial.getDouble("x"), initial.getDouble("y"), initial.getDouble("theta"))
            require(listOf(initialPose.x, initialPose.y, initialPose.theta).all { it.isFinite() })
            val mapAsset = metadata.getString("world_map")
            if (entry.getString("world_map") != mapAsset) throw IOException("Scenario map does not match metadata")
            return SimulatorDataset(mapAsset, world.getInt("width"), world.getInt("height"),
                camera.getInt("width"), camera.getInt("height"), scale, initialPose, frames)
        }
    }
}
