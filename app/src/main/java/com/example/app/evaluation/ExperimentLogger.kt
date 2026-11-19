package com.example.app.evaluation

import com.example.app.model.ExperimentScenario
import com.example.app.processing.Interpolation
import com.example.app.processing.TransformType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

data class ExperimentRecord(
    val timestampUs: Long,
    val frameId: Long,
    val scenario: ExperimentScenario,
    val transform: TransformType,
    val interpolation: Interpolation,
    val processingTimeMs: Double,
    val quality: QualityMetrics,
    val resources: ResourceMetrics,
    val referenceFrameId: Long? = null
)

/** Use File(context.filesDir, "experiments"). One new CSV per logger/experiment. */
class ExperimentLogger(
    directory: File,
    fileName: String = "experiment-${UUID.randomUUID()}.csv",
    private val flushEachRow: Boolean = true
) {
    init {
        require(fileName == File(fileName).name && fileName.endsWith(".csv"))
    }
    val file = File(directory, fileName)
    private val mutex = Mutex()
    private var initialized = false

    private var writer: java.io.BufferedWriter? = null
    private var closed = false

    /** Buffered sessions flush on snapshot/stop, or at least once per second. */
    private var lastFlushNs = 0L
    suspend fun append(record: ExperimentRecord) = withContext(Dispatchers.IO) {
        require(record.processingTimeMs.isFinite() && record.processingTimeMs >= 0)
        mutex.withLock {
            check(!closed) { "Experiment logger is closed" }
            if (!initialized) {
                val parent = requireNotNull(file.parentFile)
                if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create $parent")
                if (!file.createNewFile()) throw IOException("Experiment file already exists: $file")
                writer = file.bufferedWriter(Charsets.UTF_8)
                writer!!.write(HEADER)
                writer!!.newLine()
                initialized = true
            }
            val output = if (flushEachRow) {
                writer ?: java.io.FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8)
            } else requireNotNull(writer)
            try {
                output.write(encode(record))
                output.newLine()
                val now = System.nanoTime()
                if (flushEachRow || now - lastFlushNs >= 1_000_000_000L) {
                    output.flush()
                    lastFlushNs = now
                }
            } finally {
                if (flushEachRow) { output.close(); writer = null }
            }
        }
    }

    suspend fun flush() = withContext(Dispatchers.IO) {
        mutex.withLock { writer?.flush() }
    }

    /** Session owner calls in a NonCancellable finally, including decoder/network failures. */
    suspend fun close() = withContext(Dispatchers.IO) {
        mutex.withLock {
            try { writer?.close() } finally { writer = null; closed = true }
        }
    }

    companion object {
        const val HEADER = "timestamp_us;frame_id;reference_frame_id;scenario;transform;interpolation;processing_time_ms;mse;psnr_db;ssim_global;ambe;ncc_centered;ram_pss_bytes;cpu_capacity_percent;fps;java_heap_bytes"

        internal fun encode(record: ExperimentRecord): String = with(record) {
            listOf(
                timestampUs, frameId, referenceFrameId, scenario.name, transform.name, interpolation.name,
                processingTimeMs, quality.mse, quality.psnr, quality.ssim, quality.ambe, quality.ncc,
                resources.processRamBytes, resources.processCpuPercent, resources.fps, resources.javaHeapBytes
            ).joinToString(";") { value ->
                // Spreadsheet-friendly numbers for locales using comma decimals.
                when (value) {
                    null -> ""
                    is Double -> value.toString().replace('.', ',')
                    else -> value.toString()
                }
            }
        }
    }
}
