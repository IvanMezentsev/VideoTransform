package com.example.app.evaluation

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PerformanceMonitorTest {
    @Test fun measuresCpuFpsMemoryAndProcessingTime() = runBlocking<Unit> {
        var now = 0L
        var cpu = 0L
        val monitor = PerformanceMonitor({ now }, { cpu }, { 4096L }, { 1024L }, 4)
        monitor.start()
        assertNull(monitor.sample().processCpuPercent)
        assertNull(monitor.sample().fps)
        for (index in 1..10) {
            now = index * 100_000_000L
            monitor.recordFrame(2.5)
        }
        cpu = 400L
        val metrics = monitor.sample()
        assertEquals(10.0, metrics.fps!!, 0.0001)
        assertEquals(10.0, metrics.processCpuPercent!!, 0.0001)
        assertEquals(2.5, metrics.processingTimeMs!!, 0.0)
        assertEquals(4096L, metrics.processRamBytes)
        assertEquals(1024L, metrics.javaHeapBytes)
        now = 3_000_000_000L
        assertEquals(0.0, monitor.sample().fps!!, 0.0)
    }

    @Test fun rollingWindowExcludesItsLeftBoundaryAndResetClearsHistory() = runBlocking<Unit> {
        var now = 0L
        val monitor = PerformanceMonitor({ now }, { 0L }, { 0L }, { 0L }, 1)
        monitor.start()
        monitor.recordFrame(1.0)
        now = 1_000_000_000L
        monitor.recordFrame(3.0)
        assertEquals(1.0, monitor.sample().fps!!, 0.0)
        monitor.start()
        assertNull(monitor.sample().processingTimeMs)
        assertNull(monitor.sample().fps)
    }

    @Test fun pssIsSampledOncePerSecondAndResetInvalidatesCache() = runBlocking<Unit> {
        var now = 0L
        var samples = 0
        val monitor = PerformanceMonitor({ now }, { 0L }, { (++samples).toLong() }, { 0L }, 1)
        monitor.start()
        repeat(30) { now = it * 30_000_000L; monitor.sample() }
        assertEquals(1, samples)
        now = 1_000_000_000L
        assertEquals(2L, monitor.sample().processRamBytes)
        monitor.start()
        monitor.sample()
        assertEquals(3, samples)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidDuration() = runBlocking<Unit> {
        PerformanceMonitor({ 0L }, { 0L }, { 0L }, { 0L }, 1).recordFrame(Double.NaN)
    }
}
