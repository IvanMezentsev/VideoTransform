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
    private val frames: List<SimulatorTruth>
) {
    val frameCount: Int get() = frames.size
    fun truthFor(frameId: Long): SimulatorTruth? = if (frameId < 0 || frameId >= frames.size) null else frames.getOrNull(frameId.toInt())
        ?.takeIf { frameId >= 0 && it.frameId == frameId }

    companion object {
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
