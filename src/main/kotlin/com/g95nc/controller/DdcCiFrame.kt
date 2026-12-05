package com.g95nc.controller

object DdcCiFrame {
    const val HOST_ADDRESS = 0x51
    const val DISPLAY_ADDRESS = 0x6E
    const val VCP_REPLY_LENGTH = 11

    private const val REPLY_CHECKSUM_SEED = 0x50
    private const val GET_VCP_REQUEST = 0x01
    private const val GET_VCP_REPLY = 0x02
    private const val SET_VCP_REQUEST = 0x03

    sealed interface VcpReply {
        data class Value(val current: Int, val maximum: Int) : VcpReply
        data object Unsupported : VcpReply
        data object Invalid : VcpReply
    }

    fun getVcp(code: Int): ByteArray = encode(GET_VCP_REQUEST, code)

    fun setVcp(code: Int, value: Int): ByteArray = encode(SET_VCP_REQUEST, code, value shr 8, value)

    // The host address byte is not part of the frame: the transport sends it as the I2C register.
    fun encode(vararg message: Int): ByteArray {
        val frame = ByteArray(message.size + 2)
        frame[0] = (0x80 or message.size).toByte()
        message.forEachIndexed { i, b -> frame[i + 1] = b.toByte() }
        var checksum = DISPLAY_ADDRESS xor HOST_ADDRESS
        for (i in 0 until frame.size - 1) checksum = checksum xor (frame[i].toInt() and 0xFF)
        frame[frame.size - 1] = checksum.toByte()
        return frame
    }

    fun decodeVcpReply(reply: ByteArray, code: Int): VcpReply {
        val payload = payload(reply) ?: return VcpReply.Invalid
        if (payload.size != 8 || payload[0] != GET_VCP_REPLY || payload[2] != (code and 0xFF)) return VcpReply.Invalid
        if (payload[1] != 0) return VcpReply.Unsupported
        return VcpReply.Value(
            current = (payload[6] shl 8) or payload[7],
            maximum = (payload[4] shl 8) or payload[5]
        )
    }

    private fun payload(reply: ByteArray): List<Int>? {
        val bytes = reply.map { it.toInt() and 0xFF }
        if (bytes.size < 3 || bytes[0] != DISPLAY_ADDRESS || (bytes[1] and 0x80) == 0) return null
        val length = bytes[1] and 0x7F
        if (length + 3 > bytes.size) return null
        val checksum = (0 until length + 2).fold(REPLY_CHECKSUM_SEED) { acc, i -> acc xor bytes[i] }
        if (checksum != bytes[length + 2]) return null
        return bytes.subList(2, 2 + length)
    }
}
