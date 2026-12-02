package com.example.app.data

import android.content.Context
import com.example.app.model.ExperimentScenario
import com.example.app.model.VideoFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.math.abs

/**
 * Sequential reference decoder. The producer keeps ownership of its frame until
 * releaseFrame(), so the decoder's reusable Mat is never modified during evaluation.
 */
class BaselineFrameReader(
    scope: CoroutineScope,
    context: Context,
    scenario: ExperimentScenario,
    referenceSource: VideoSource = VideoSource.Asset("${scenario.name.lowercase()}_baseline_video.mp4", realtime = false)
) {
    private val frames = Channel<VideoFrame>(Channel.RENDEZVOUS)
    private val released = Channel<Unit>(1)
    private val requests = Channel<Long>(1)
    @Volatile private var firstReferenceTimestampUs: Long? = null
    private val producer = scope.launch {
        try {
            var targetFrameId = requests.receive()
            LocalFrameSource(context).readSelected(
                referenceSource,
                shouldDeliver = { it >= targetFrameId },
                onFirstTimestamp = { firstReferenceTimestampUs = it }
            ) { frame ->
                frames.send(frame)
                released.receive()
                targetFrameId = requests.receive()
            }
            frames.close()
        } catch (cancelled: CancellationException) {
            frames.close(cancelled)
            throw cancelled
        } catch (error: Exception) {
            frames.close(error)
        } finally {
            requests.close()
        }
    }

    suspend fun frameFor(input: VideoFrame, expectedElapsedUs: Long? = null): VideoFrame {
        requests.send(input.metadata.frameId)
        run {
            val result = frames.receiveCatching()
            val frame = result.getOrNull()
                ?: throw IOException("Не вдалося отримати еталонний кадр ${input.metadata.frameId}",
                    result.exceptionOrNull())
            val actualTime = if (expectedElapsedUs == null) frame.metadata.timestampUs
                else frame.metadata.timestampUs - requireNotNull(firstReferenceTimestampUs)
            val expectedTime = expectedElapsedUs ?: input.metadata.timestampUs
            if (frame.metadata.frameId != input.metadata.frameId || abs(actualTime - expectedTime) > 5_000 ||
                frame.pixels.cols() != input.pixels.cols() || frame.pixels.rows() != input.pixels.rows() ||
                frame.pixels.type() != input.pixels.type()) {
                throw IOException("Еталонний кадр не синхронізований із кадром ${input.metadata.frameId}")
            }
            return frame
        }
    }

    fun releaseFrame() {
        check(released.trySend(Unit).isSuccess) { "Еталонний кадр уже звільнено" }
    }

    suspend fun close() {
        producer.cancelAndJoin()
        frames.cancel()
        released.cancel()
        requests.cancel()
    }

    companion object {
        /** Check that the metadata records pair each variant with the same generated source frame. */
        fun validatePair(context: Context, scenario: ExperimentScenario, variant: SimulatorVariant) {
            val assets = context.applicationContext.assets
            val metadata = assets.open("dataset_metadata.json").bufferedReader().use { JSONObject(it.readText()) }
            val scenarioData = metadata.getJSONObject("scenarios").getJSONObject(scenario.name)
            val variants = scenarioData.getJSONObject("variants")
            val baseline = variants.getJSONObject(SimulatorVariant.BASELINE.assetName)
            val selected = variants.getJSONObject(variant.assetName)
            val expectedVideo = "${scenario.name.lowercase()}_baseline_video.mp4"
            require(baseline.getString("video") == expectedVideo) { "Невідповідний еталонний відеофайл" }
            val expectedCount = selected.getInt("frame_count")
            require(baseline.getInt("frame_count") == expectedCount && expectedCount > 0) {
                "Кількість еталонних кадрів не збігається"
            }
            fun rows(name: String): JSONArray {
                require(name == java.io.File(name).name) { "Некоректний шлях до Ground Truth" }
                return assets.open(name).bufferedReader().use { JSONArray(it.readText()) }
            }
            val original = rows(baseline.getString("ground_truth"))
            val distorted = if (variant == SimulatorVariant.BASELINE) original else rows(selected.getString("ground_truth"))
            require(original.length() == expectedCount && distorted.length() == expectedCount) {
                "Кількість еталонних записів не збігається"
            }
            for (i in 0 until expectedCount) {
                val a = original.getJSONObject(i)
                val b = distorted.getJSONObject(i)
                val hash = a.optString("source_frame_sha256")
                require(a.getLong("frame_id") == i.toLong() && b.getLong("frame_id") == i.toLong() &&
                    abs(a.getDouble("timestamp_s") - b.getDouble("timestamp_s")) <= 0.000002 &&
                    hash.matches(Regex("[0-9a-f]{64}")) && hash == b.optString("source_frame_sha256")) {
                    "Еталонні дані не відповідають кадру $i"
                }
            }
        }
    }
}
