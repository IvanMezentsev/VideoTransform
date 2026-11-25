package com.example.app.data

import com.example.app.model.ExperimentScenario
import kotlinx.coroutines.Dispatchers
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
import java.security.MessageDigest

/** Fetches dataset metadata and evaluation-only GT from the same origin as the video. */
class NetworkDatasetClient(private val client: OkHttpClient = StreamingClient.create()) {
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
