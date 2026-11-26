package com.example.app.evaluation

import com.example.app.model.ExperimentScenario
import com.example.app.processing.Interpolation
import com.example.app.processing.AdaptiveSelector
import com.example.app.processing.MotionTelemetry
import com.example.app.processing.SelectionInputs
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
        assertTrue(lines.all { it.split(';').size == ExperimentLogger.HEADER.split(';').size })
    }

    @Test fun timingsAreMappedToTheirColumnsAndMissingStagesStayEmpty() {
        val headers = ExperimentLogger.HEADER.split(';')
        val fields = ExperimentLogger.encode(record().copy(timings = FrameTimings(
            sourceConversionMs = 1.25, geometryObservationMs = 12.5, selectionMs = 0.2,
            lanczosReferenceMs = 0.0, qualityMs = 3.5, previewMs = 4.0, callbackBeforeLogMs = 21.45,
            mapGrayscaleMs = 1.1, mapOrbMs = 2.2, mapMatchingMs = 3.3, mapFilterMs = 4.4, mapRansacMs = 5.5
        ))).split(';')
        assertEquals(headers.size, fields.size)
        fun field(name: String) = fields[headers.indexOf(name).also { assertTrue(it >= 0) }]
        assertEquals("1,25", field("source_conversion_ms"))
        assertEquals("12,5", field("geometry_observation_ms"))
        assertEquals("0,2", field("selection_ms"))
        assertEquals("", field("localization_work_ms"))
        assertEquals("0,0", field("lanczos_reference_ms"))
        assertEquals("3,5", field("quality_metrics_ms"))
        assertEquals("4,0", field("preview_ms"))
        assertEquals("21,45", field("callback_before_log_ms"))
        assertEquals("1,1", field("map_grayscale_ms"))
        assertEquals("2,2", field("map_orb_ms"))
        assertEquals("3,3", field("map_matching_ms"))
        assertEquals("4,4", field("map_filter_ms"))
        assertEquals("5,5", field("map_ransac_ms"))
        assertEquals("", field("map_index_update_ms"))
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

    @Test fun recordsDecisionInputsAndReasonEvenWithoutLocalization() {
        val telemetry = MotionTelemetry(0.3, -0.4)
        val decision = AdaptiveSelector().select(SelectionInputs.fromTelemetry(telemetry, 0.1, 0.2))
        val headers = ExperimentLogger.HEADER.split(';')
        val fields = ExperimentLogger.encode(record().copy(selectionDecision = decision)).split(';')
        fun field(name: String) = fields[headers.indexOf(name).also { assertTrue(it >= 0) }]
        assertEquals("AUTOMATIC", field("selection_mode"))
        assertEquals("NONE", field("geometry_requirement"))
        assertEquals("SIMULATOR", field("telemetry_source"))
        assertEquals("0,3", field("input_v_m_s"))
        assertEquals("-0,4", field("input_w_rad_s"))
        assertEquals("0,5", field("input_angular_normalized"))
        assertEquals("0,5", field("selection_pressure"))
        assertTrue(field("decision_reason").isNotEmpty())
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
