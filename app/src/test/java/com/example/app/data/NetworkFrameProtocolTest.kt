package com.example.app.data

import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class NetworkFrameProtocolTest {
    private val dataset = "a".repeat(24)
    private val stream = "b".repeat(32)
    private fun headers(id: Int) = mapOf(
        "x-stream-id" to stream, "x-frame-id" to id.toString(),
        "x-timestamp-us" to ((id + 1) * 33333).toString(),
        "x-linear-speed" to "0.3", "x-angular-speed" to "-0.2",
        "x-cumulative-yaw-rad" to (id * 0.1).toString()
    )

    @Test fun realtimeGapsPreserveServerIdAndCumulativeYaw() {
        val protocol = NetworkFrameProtocol(dataset, stream, "realtime", 10)
        assertEquals(0L, protocol.decode(headers(0)).network!!.skippedFrames)
        val frame = protocol.decode(headers(4))
        assertEquals(4L, frame.frameId)
        assertEquals(3L, frame.network!!.skippedFrames)
        assertEquals(0.4, frame.network!!.cumulativeYawRadians, 1e-9)
        protocol.verifyComplete()
    }

    @Test fun realtimeMayStartAfterAReportedGap() {
        val protocol = NetworkFrameProtocol(dataset, stream, "realtime", 10)
        assertEquals(3L, protocol.decode(headers(3)).network!!.skippedFrames)
    }

    @Test(expected = IOException::class)
    fun allRejectsMissingFrame() {
        val protocol = NetworkFrameProtocol(dataset, stream, "all", 10)
        protocol.decode(headers(0))
        protocol.decode(headers(2))
    }

    @Test(expected = IOException::class)
    fun rejectsRepeatedFrame() {
        val protocol = NetworkFrameProtocol(dataset, stream, "realtime", 10)
        protocol.decode(headers(0))
        protocol.decode(headers(0))
    }

    @Test(expected = IOException::class)
    fun rejectsWrongStreamId() {
        NetworkFrameProtocol(dataset, stream, "all", 10).decode(headers(0) + ("x-stream-id" to "c".repeat(32)))
    }

    @Test(expected = IOException::class)
    fun allRequiresFinalFrame() {
        val protocol = NetworkFrameProtocol(dataset, stream, "all", 2)
        protocol.decode(headers(0))
        protocol.verifyComplete()
    }

    @Test fun multipartKeepsFrameHeaders() {
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 1, 2, 0xff.toByte(), 0xd9.toByte())
        val body = Buffer().writeUtf8("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: 6\r\nX-Frame-Id: 4\r\n\r\n")
            .write(jpeg).writeUtf8("\r\n--frame--\r\n")
        val part = requireNotNull(MjpegParser(body, "frame").nextPart())
        assertEquals("4", part.headers["x-frame-id"])
        assertArrayEquals(jpeg, part.jpeg)
    }
}
