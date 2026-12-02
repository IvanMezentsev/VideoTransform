package com.example.app.data

import com.example.app.model.ExperimentScenario
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.File
import java.security.MessageDigest

/** Fetches dataset metadata and evaluation-only GT from the same origin as the video. */
class NetworkDatasetClient(private val client: OkHttpClient = StreamingClient.create()) {
    /** Downloads and validates a paired baseline MP4 into a session-owned cache file. */
    suspend fun downloadBaseline(source: VideoSource.HttpMjpeg, scenario: ExperimentScenario,
        variant: SimulatorVariant, dataset: SimulatorDataset, destination: File) = withContext(Dispatchers.IO) {
        val datasetId = requireNotNull(dataset.datasetId) { "Мережевий набір не має ідентифікатора" }
        val path = "/api/scenarios/${scenario.name}/${variant.assetName}/baseline_video"
        val url = source.url.toHttpUrl().newBuilder().encodedPath(path).query(null).build()
        coroutineScope {
            val call = client.newCall(Request.Builder().url(url).build())
            val cancellation = launch(Dispatchers.Unconfined) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Не вдалося отримати еталонне відео: HTTP ${response.code}")
                    if (response.header("X-Dataset-Id") != datasetId ||
                        response.header("X-Scenario") != scenario.name ||
                        response.header("X-Source-Variant") != variant.assetName ||
                        response.header("X-Frame-Count")?.toIntOrNull() != dataset.frameCount)
                        throw IOException("Еталонне відео не відповідає мережевому набору")
                    val expectedHash = response.header("X-Video-SHA256")
                    if (expectedHash == null || !expectedHash.matches(Regex("[0-9a-f]{64}")))
                        throw IOException("Сервер не надав контрольну суму еталонного відео")
                    val body = response.body ?: throw IOException("Порожня відповідь з еталонним відео")
                    val maxBytes = 256L * 1024 * 1024
                    val declaredSize = body.contentLength()
                    if (declaredSize <= 0 || declaredSize > maxBytes) throw IOException("Недопустимий розмір еталонного відео")
                    val digest = MessageDigest.getInstance("SHA-256")
                    var total = 0L
                    body.byteStream().use { input ->
                        destination.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val size = input.read(buffer)
                                if (size < 0) break
                                total += size
                                if (total > maxBytes || total > declaredSize) throw IOException("Еталонне відео завелике")
                                digest.update(buffer, 0, size)
                                output.write(buffer, 0, size)
                            }
                        }
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    if (total != declaredSize || actual != expectedHash) throw IOException("Еталонне відео пошкоджено")
                }
            } catch (error: Throwable) {
                destination.delete()
                throw error
            } finally {
                cancellation.cancel()
                call.cancel()
            }
        }
    }

    suspend fun load(source: VideoSource.HttpMjpeg, scenario: ExperimentScenario,
        variant: SimulatorVariant): SimulatorDataset = withContext(Dispatchers.IO) {
        val base = source.url.toHttpUrl()
        suspend fun fetch(path: String, limit: Long): ByteArray = coroutineScope {
            val url = base.newBuilder().encodedPath(path).query(null).build()
            val call = client.newCall(Request.Builder().url(url).build())
            val cancellation = launch(Dispatchers.Unconfined) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code} for ${url.encodedPath}")
                    val body = response.body ?: throw IOException("Empty dataset response")
                    val input = body.source()
                    if (input.request(limit + 1)) throw IOException("Dataset response exceeds size limit")
                    ensureActive()
                    input.readByteArray()
                }
            } finally { cancellation.cancel(); call.cancel() }
        }
        val path = "/api/scenarios/${scenario.name}/${variant.assetName}"
        val metadata = JSONObject(fetch("$path/metadata", 1_048_576).toString(Charsets.UTF_8))
        val map = fetch("/api/world_map.png", 32L * 1024 * 1024)
        val expectedHash = metadata.getJSONObject("resources").getJSONObject("map").getString("sha256")
        val actualHash = MessageDigest.getInstance("SHA-256").digest(map)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        if (!actualHash.equals(expectedHash, ignoreCase = true)) throw IOException("Map checksum mismatch")
        // Downloaded for per-frame evaluation and the explicitly selected ideal GT mode only.
        val truth = JSONArray(fetch("$path/ground_truth", 16L * 1024 * 1024).toString(Charsets.UTF_8))
        SimulatorDataset.fromNetwork(metadata, truth, map, scenario, variant)
    }
}
