package com.example.app.evaluation

import com.example.app.model.ExperimentScenario
import com.example.app.processing.Interpolation
import com.example.app.processing.TransformType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.Locale

class ExperimentLoggerTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun record(id: Long = 1) = ExperimentRecord(
        123L, id, ExperimentScenario.S2, TransformType.PERSPECTIVE,
        Interpolation.LANCZOS4, 2.5,
        QualityMetrics(0.0, Double.POSITIVE_INFINITY, 1.0, 0.0, null),
        ResourceMetrics(processRamBytes = 2048L)
    )

    @Test fun appendsConcurrentRowsWithoutLosingHeaderOrEarlierFrames() = runBlocking<Unit> {
        val logger = ExperimentLogger(temporary.newFolder(), "test.csv")
        (1L..20L).map { id -> launch(Dispatchers.Default) { logger.append(record(id)) } }.joinAll()
        val lines = logger.file.readLines()
        assertEquals(21, lines.size)
        assertEquals(ExperimentLogger.HEADER, lines.first())
        assertEquals((1L..20L).toSet(), lines.drop(1).map { it.split(';')[1].toLong() }.toSet())
        assertTrue(lines.all { it.split(';').size == 16 })
    }

    @Test fun bufferedSnapshotAndCloseKeepAllRows() = runBlocking<Unit> {
        val logger = ExperimentLogger(temporary.newFolder(), "buffered.csv", flushEachRow = false)
        try {
            for (id in 1L..10L) logger.append(record(id))
            logger.flush()
            assertEquals(11, logger.file.readLines().size)
            logger.append(record(11))
        } finally { logger.close() }
        assertEquals(12, logger.file.readLines().size)
        try {
            logger.append(record(12))
            fail("Closed logger accepted another frame")
        } catch (_: IllegalStateException) { }
    }

    @Test fun csvUsesSemicolonsAndDecimalCommasRegardlessOfDeviceLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val fields = ExperimentLogger.encode(record()).split(';')
            assertEquals("2,5", fields[6])
            assertEquals("0,0", fields[7])
            assertEquals("1,0", fields[9])
            assertEquals("Infinity", fields[8])
            assertEquals("", fields[11])
            assertEquals("", fields[13])
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test(expected = IOException::class)
    fun refusesToOverwriteAnotherExperiment() = runBlocking<Unit> {
        val directory = temporary.newFolder()
        ExperimentLogger(directory, "same.csv").append(record())
        ExperimentLogger(directory, "same.csv").append(record())
    }
}
