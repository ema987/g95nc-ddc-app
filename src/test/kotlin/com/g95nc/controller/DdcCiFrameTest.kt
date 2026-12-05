package com.g95nc.controller

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class DdcCiFrameTest {
    private fun bytes(hex: String): ByteArray =
        hex.split(" ", "-").filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun getVcpFrameMatchesMccsExample() {
        assertContentEquals(bytes("82 01 10 AC"), DdcCiFrame.getVcp(0x10))
    }

    @Test
    fun setVcpFrameCarriesValueBigEndianWithChecksum() {
        val frame = DdcCiFrame.setVcp(0xF8, 0x0001)
        assertContentEquals(bytes("84 03 F8 00 01"), frame.copyOfRange(0, 5))
        val checksum = frame.dropLast(1).fold(0x6E xor 0x51) { acc, b -> acc xor (b.toInt() and 0xFF) }
        assertEquals(checksum, frame.last().toInt() and 0xFF)
    }

    @Test
    fun decodesRealG95ncBrightnessReply() {
        val reply = bytes("6E 88 02 00 10 00 00 32 00 17 81")
        assertEquals(DdcCiFrame.VcpReply.Value(current = 23, maximum = 50), DdcCiFrame.decodeVcpReply(reply, 0x10))
    }

    @Test
    fun ignoresTrailingBytesAfterTheChecksum() {
        val reply = bytes("6E 88 02 00 10 00 00 32 00 17 81 28")
        assertEquals(DdcCiFrame.VcpReply.Value(current = 23, maximum = 50), DdcCiFrame.decodeVcpReply(reply, 0x10))
    }

    @Test
    fun rejectsBadChecksum() {
        val reply = bytes("6E 88 02 00 10 00 00 32 00 17 80")
        assertEquals(DdcCiFrame.VcpReply.Invalid, DdcCiFrame.decodeVcpReply(reply, 0x10))
    }

    @Test
    fun rejectsReplyForAnotherCode() {
        val reply = bytes("6E 88 02 00 10 00 00 32 00 17 81")
        assertEquals(DdcCiFrame.VcpReply.Invalid, DdcCiFrame.decodeVcpReply(reply, 0x12))
    }

    @Test
    fun reportsUnsupportedCode() {
        val body = bytes("6E 88 02 01 E0 00 00 00 00 00")
        val checksum = body.fold(0x50) { acc, b -> acc xor (b.toInt() and 0xFF) }
        val reply = body + checksum.toByte()
        assertEquals(DdcCiFrame.VcpReply.Unsupported, DdcCiFrame.decodeVcpReply(reply, 0xE0))
    }

    @Test
    fun rejectsEmptyOrTruncatedReplies() {
        assertEquals(DdcCiFrame.VcpReply.Invalid, DdcCiFrame.decodeVcpReply(ByteArray(11), 0x10))
        assertEquals(DdcCiFrame.VcpReply.Invalid, DdcCiFrame.decodeVcpReply(bytes("6E 88 02 00 10"), 0x10))
    }
}
