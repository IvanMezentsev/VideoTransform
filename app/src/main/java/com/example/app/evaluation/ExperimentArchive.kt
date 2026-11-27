package com.example.app.evaluation

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes a saved experiment and its matching protocol and closes the output stream. */
fun writeExperimentArchive(csv: File, output: OutputStream) {
    require(csv.extension.equals("csv", ignoreCase = true)) { "Expected a CSV experiment file" }
    val protocol = File(csv.parentFile, csv.nameWithoutExtension + ".protocol.json")
    if (!csv.isFile || !protocol.isFile) throw IOException("Не знайдено CSV або JSON-протокол експерименту")
    ZipOutputStream(output).use { zip ->
        for (file in listOf(csv, protocol)) {
            zip.putNextEntry(ZipEntry(file.name))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
}
