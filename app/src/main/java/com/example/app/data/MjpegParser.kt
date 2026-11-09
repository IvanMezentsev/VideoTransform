package com.example.app.data

import okio.BufferedSource
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException

/** Bounded multipart parser. Supports quoted boundaries and optional Content-Length. */
internal class MjpegParser(
    private val source: BufferedSource,
    boundary: String,
    private val maxFrameBytes: Int = 16 * 1024 * 1024
) {
    private val marker = "--$boundary"
    private val delimiter = ("\r\n" + marker).toByteArray(Charsets.US_ASCII)
    private var started = false
    private var finished = false

    init {
        require(boundary.isNotBlank() && boundary.length <= 200)
        require(boundary.all { it.code in 32..126 })
        require(maxFrameBytes > 0)
    }

    fun nextJpeg(): ByteArray? {
        if (finished) return null
        if (!started) {
            var found = false
            repeat(64) {
                if (!found) {
                    val line = line()
                    if (line == marker || line == "$marker--") {
                        finished = line == "$marker--"
                        found = true
                    }
                }
            }
            if (!found) throw IOException("Multipart boundary not found")
            started = true
            if (finished) return null
        }
        val headers = mutableMapOf<String, String>()
        var headerBytes = 0
        while (true) {
            val line = line()
            headerBytes += line.length
            if (headerBytes > 16 * 1024 || headers.size >= 64) throw IOException("Oversized headers")
            if (line.isEmpty()) break
            val split = line.indexOf(':')
            if (split <= 0) throw IOException("Malformed multipart header")
            val name = line.substring(0, split).trim().lowercase()
            if (headers.put(name, line.substring(split + 1).trim()) != null) {
                throw IOException("Duplicate multipart header: $name")
            }
        }
        if (headers["content-type"]?.substringBefore(';')?.trim()?.lowercase() != "image/jpeg") {
            throw IOException("Expected image/jpeg part")
        }
        val lengthHeader = headers["content-length"]
        val bytes = if (lengthHeader != null) {
            val length = lengthHeader.toIntOrNull()
                ?: throw IOException("Invalid Content-Length")
            if (length !in 1..maxFrameBytes) throw IOException("JPEG exceeds size limit")
            val jpeg = source.readByteArray(length.toLong())
            if (line().isNotEmpty()) throw IOException("Missing JPEG separator")
            val boundaryLine = line()
            when (boundaryLine) {
                marker -> Unit
                "$marker--" -> finished = true
                else -> throw IOException("Invalid multipart boundary")
            }
            jpeg
        } else {
            val jpeg = readUntilBoundary()
            when (line()) {
                "" -> Unit
                "--" -> finished = true
                else -> throw IOException("Invalid boundary suffix")
            }
            jpeg
        }
        if (bytes.size < 4 || bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte() ||
            bytes[bytes.lastIndex - 1] != 0xff.toByte() || bytes.last() != 0xd9.toByte()) {
            throw IOException("Invalid JPEG markers")
        }
        return bytes
    }

    private fun line(): String = source.readUtf8LineStrict(8192)

    private fun readUntilBoundary(): ByteArray {
        val output = ByteArrayOutputStream()
        // KMP avoids rescanning the full frame for each byte.
        val prefix = IntArray(delimiter.size)
        for (i in 1 until delimiter.size) {
            var j = prefix[i - 1]
            while (j > 0 && delimiter[i] != delimiter[j]) j = prefix[j - 1]
            if (delimiter[i] == delimiter[j]) j++
            prefix[i] = j
        }
        var matched = 0
        while (true) {
            if (source.exhausted()) throw EOFException("Truncated MJPEG part")
            val byte = source.readByte()
            output.write(byte.toInt())
            while (matched > 0 && byte != delimiter[matched]) matched = prefix[matched - 1]
            if (byte == delimiter[matched]) matched++
            if (matched == delimiter.size) {
                return output.toByteArray().copyOf(output.size() - delimiter.size)
            }
            if (output.size() - matched > maxFrameBytes) throw IOException("JPEG exceeds size limit")
        }
    }

    companion object {
        fun boundary(contentType: String?): String {
            if (contentType?.substringBefore(';')?.trim()?.lowercase() != "multipart/x-mixed-replace") {
                throw IOException("Expected multipart/x-mixed-replace")
            }
            return contentType.split(';').drop(1)
                .map { it.trim().split('=', limit = 2) }
                .firstOrNull { it.size == 2 && it[0].equals("boundary", ignoreCase = true) }
                ?.get(1)?.trim()?.removeSurrounding("\"")
                ?: throw IOException("Multipart boundary is missing")
        }
    }
}
