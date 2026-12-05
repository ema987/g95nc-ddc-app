package com.g95nc.controller

/** DDC/CI over NVAPI's raw I2C access to one display output. */
class NvApiChannel(private val nvApi: NvApi, private val output: NvApi.Output) {
    private var lastCommandAt = 0L

    @Synchronized
    fun get(code: Int): Int? {
        repeat(READ_ATTEMPTS) {
            if (!send(DdcCiFrame.getVcp(code))) return@repeat
            val reply = ByteArray(DdcCiFrame.VCP_REPLY_LENGTH)
            if (!nvApi.ddcRead(output, reply)) return@repeat
            when (val decoded = DdcCiFrame.decodeVcpReply(reply, code)) {
                is DdcCiFrame.VcpReply.Value -> return decoded.current
                DdcCiFrame.VcpReply.Unsupported -> return null
                DdcCiFrame.VcpReply.Invalid -> Unit
            }
        }
        return null
    }

    @Synchronized
    fun set(code: Int, value: Int): Boolean = send(DdcCiFrame.setVcp(code, value))

    private fun send(frame: ByteArray): Boolean {
        val wait = lastCommandAt + COMMAND_INTERVAL_MS - System.currentTimeMillis()
        if (wait > 0) Thread.sleep(wait)
        val ok = nvApi.ddcWrite(output, frame)
        lastCommandAt = System.currentTimeMillis()
        Thread.sleep(COMMAND_INTERVAL_MS)
        return ok
    }

    companion object {
        // DDC/CI requires the host to wait this long after each message before the next one.
        private const val COMMAND_INTERVAL_MS = 50L
        private const val READ_ATTEMPTS = 2
    }
}
