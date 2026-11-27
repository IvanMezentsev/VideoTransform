package com.example.app.evaluation

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

class ExperimentArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun archiveContainsMatchingCsvAndProtocol() {
        val csv = File(temp.root, "experiment-S5.csv").apply { writeText("frame_id;fps\n0;3,5\n") }
        File(temp.root, "experiment-S5.protocol.json").writeText("{\"scenario\":\"S5\"}")
        val bytes = ByteArrayOutputStream()
        writeExperimentArchive(csv, bytes)
        val entries = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                zip.closeEntry()
            }
        }
        assertEquals(setOf("experiment-S5.csv", "experiment-S5.protocol.json"), entries.keys)
        assertEquals("frame_id;fps\n0;3,5\n", entries["experiment-S5.csv"])
        assertEquals("{\"scenario\":\"S5\"}", entries["experiment-S5.protocol.json"])
    }

    @Test(expected = IOException::class)
    fun missingProtocolIsReported() {
        val csv = File(temp.root, "missing.csv").apply { writeText("frame_id\n") }
        writeExperimentArchive(csv, ByteArrayOutputStream())
    }
}
