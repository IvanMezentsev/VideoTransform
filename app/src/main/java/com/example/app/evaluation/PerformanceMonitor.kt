package com.example.app.evaluation

import android.os.Debug
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.ArrayDeque

/** One monitor per sequential experiment. Counts only explicitly recorded completed frames. */
class PerformanceMonitor(
    private val nanoClock: () -> Long = System::nanoTime,
    private val cpuClockMs: () -> Long = { Process.getElapsedCpuTime() },
    private val ramBytes: () -> Long = {
        Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss.toLong() * 1024
    },
    private val heapBytes: () -> Long = {
        Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
    },
    private val cpuCount: Int = Runtime.getRuntime().availableProcessors()
) : ResourceMonitor {
    init { require(cpuCount > 0) }
    private val mutex = Mutex()
    private val frames = ArrayDeque<Long>()
    private var originNs: Long? = null
    private var cpuBaselineNs: Long? = null
    private var cpuBaselineMs = 0L
    private var cpuPercent: Double? = null
    private var lastProcessingMs: Double? = null
    private var lastRamSampleNs: Long? = null
    private var cachedRamBytes: Long? = null

    /** Establish the interval origin before accepting the first frame. */
    suspend fun start() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = nanoClock()
            originNs = now
            cpuBaselineNs = now
            cpuBaselineMs = cpuClockMs()
            cpuPercent = null
            lastProcessingMs = null
            frames.clear()
            lastRamSampleNs = null
            cachedRamBytes = null
        }
    }

    suspend fun recordFrame(processingTimeMs: Double) = withContext(Dispatchers.IO) {
        require(processingTimeMs.isFinite() && processingTimeMs >= 0)
        mutex.withLock {
            val now = nanoClock()
            if (originNs == null) originNs = now
            frames.addLast(now)
            lastProcessingMs = processingTimeMs
            trim(now)
        }
    }

    override suspend fun sample(): ResourceMetrics = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = nanoClock()
            trim(now)
            val cpuMs = cpuClockMs()
            val baseline = cpuBaselineNs
            if (baseline == null) {
                cpuBaselineNs = now
                cpuBaselineMs = cpuMs
            } else if (now - baseline >= 250_000_000L) {
                cpuPercent = ((cpuMs - cpuBaselineMs).coerceAtLeast(0).toDouble() *
                    1_000_000 / (now - baseline) / cpuCount * 100).coerceIn(0.0, 100.0)
                cpuBaselineNs = now
                cpuBaselineMs = cpuMs
            }
            // PSS walks process mappings; do not put that syscall on every frame.
            if (lastRamSampleNs == null || now - lastRamSampleNs!! >= 1_000_000_000L) {
                cachedRamBytes = ramBytes()
                lastRamSampleNs = now
            }
            val elapsed = originNs?.let { (now - it).coerceAtMost(1_000_000_000L) }
            ResourceMetrics(
                processCpuPercent = cpuPercent,
                processRamBytes = cachedRamBytes,
                fps = if (elapsed != null && elapsed >= 250_000_000L) frames.size * 1_000_000_000.0 / elapsed else null,
                processingTimeMs = lastProcessingMs,
                javaHeapBytes = heapBytes()
            )
        }
    }

    private fun trim(now: Long) {
        while (frames.isNotEmpty() && now - frames.first >= 1_000_000_000L) frames.removeFirst()
    }
}
