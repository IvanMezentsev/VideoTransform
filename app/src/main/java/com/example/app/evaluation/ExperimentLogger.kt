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
    fileName: String = "experiment-${UUID.randomUUID()}.csv"
) {
    init {
        require(fileName == File(fileName).name && fileName.endsWith(".csv"))
    }
    val file = File(directory, fileName)
    private val mutex = Mutex()
    private var initialized = false

    /** Writes and closes the UTF-8 writer per row. No file handles survive cancellation. */
    suspend fun append(record: ExperimentRecord) = withContext(Dispatchers.IO) {
        require(record.processingTimeMs.isFinite() && record.processingTimeMs >= 0)
        mutex.withLock {
            if (!initialized) {
                val parent = requireNotNull(file.parentFile)
                if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create $parent")
                if (!file.createNewFile()) throw IOException("Experiment file already exists: $file")
                file.bufferedWriter(Charsets.UTF_8).use { writer ->
                    writer.write(HEADER)
                    writer.write("\n")
                    writer.write(encode(record))
                    writer.write("\n")
                }
                initialized = true
            } else {
                java.io.FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use { writer ->
                    writer.write(encode(record))
                    writer.write("\n")
                }
            }
        }
    }

    companion object {
        const val HEADER = "timestamp_us,frame_id,reference_frame_id,scenario,transform,interpolation,processing_time_ms,mse,psnr_db,ssim_global,ambe,ncc_centered,ram_pss_bytes,cpu_capacity_percent,fps,java_heap_bytes"

        internal fun encode(record: ExperimentRecord): String = with(record) {
            listOf(
                timestampUs, frameId, referenceFrameId, scenario.name, transform.name, interpolation.name,
                processingTimeMs, quality.mse, quality.psnr, quality.ssim, quality.ambe, quality.ncc,
                resources.processRamBytes, resources.processCpuPercent, resources.fps, resources.javaHeapBytes
            ).joinToString(",") { it?.toString() ?: "" }
        }
    }
}
