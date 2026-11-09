package com.example.app.data

import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class MjpegParserTest {
    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 1, 2, 0xff.toByte(), 0xd9.toByte())

    @Test fun parsesLengthAndBoundaryDelimitedParts() {
        val stream = Buffer().writeUtf8("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: 6\r\n\r\n")
            .write(jpeg).writeUtf8("\r\n--frame\r\nContent-Type: image/jpeg\r\n\r\n")
            .write(jpeg).writeUtf8("\r\n--frame--\r\n")
        val parser = MjpegParser(stream, "frame")
        assertArrayEquals(jpeg, parser.nextJpeg())
        assertArrayEquals(jpeg, parser.nextJpeg())
        assertNull(parser.nextJpeg())
    }

    @Test fun acceptsQuotedCustomBoundary() {
        assertEquals("custom", MjpegParser.boundary("multipart/x-mixed-replace; boundary=\"custom\""))
    }

    @Test(expected = IOException::class) fun rejectsOversizedPart() {
        MjpegParser(Buffer().writeUtf8("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: 999\r\n\r\n"), "frame", 8).nextJpeg()
    }

    @Test(expected = IOException::class) fun rejectsTruncatedBody() {
        MjpegParser(Buffer().writeUtf8("--frame\r\nContent-Type: image/jpeg\r\n\r\n").write(jpeg), "frame").nextJpeg()
    }

    @Test(expected = IOException::class) fun rejectsOversizedPartWithoutLength() {
        MjpegParser(Buffer().writeUtf8("--frame\r\nContent-Type: image/jpeg\r\n\r\n").write(ByteArray(20)), "frame", 8).nextJpeg()
    }

    @Test fun preservesFalseBoundaryPrefixInsidePayload() {
        val payload = byteArrayOf(0xff.toByte(), 0xd8.toByte()) +
            "\r\n--framX\r\n".toByteArray() + byteArrayOf(0xff.toByte(), 0xd9.toByte())
        val stream = Buffer().writeUtf8("--frame\r\nContent-Type: image/jpeg\r\n\r\n")
            .write(payload).writeUtf8("\r\n--frame--\r\n")
        assertArrayEquals(payload, MjpegParser(stream, "frame").nextJpeg())
    }
}
