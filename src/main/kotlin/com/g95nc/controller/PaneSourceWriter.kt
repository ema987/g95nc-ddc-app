package com.g95nc.controller

import kotlinx.coroutines.delay

/**
 * Pane-source (VCP 0xE3) writes that wait for the monitor's readback to confirm them, used by
 * the Windows controller ([MonitorController.confirmsWrites]). Write format `(pane << 8) | input`
 * was confirmed on real hardware for pane 3 in 3-way (2026-11-30).
 */
object PaneSourceWriter {
    const val POLL_MS = 500L
    const val TIMEOUT_MS = 8_000L
    /** Retrying a write the transport rejects, and trying to read the layout first. */
    const val RETRY_MS = 3_000L

    /** Used when the readback can't show this pane (e.g. if E2 couldn't be read): the fixed delay
     * the other platforms use after a source write. */
    const val UNCONFIRMABLE_WAIT_MS = 4_000L

    /** How E3 shows [channel]'s source in [layout] (see [DdcStatusReader.panesFromE3]), or null
     * where the readback doesn't include it. */
    fun readbackMatches(layout: Layout, channel: PaneChannel, source: SourceCode): ((Int) -> Boolean)? =
        if (channel in DdcStatusReader.reportedPanes(layout)) {
            { e3 -> DdcStatusReader.panesFromE3(layout, e3)?.get(channel) == source }
        } else {
            null
        }

    suspend fun setSource(
        channel: PaneChannel,
        source: SourceCode,
        write: suspend (value: Int) -> Boolean,
        readE2: suspend () -> Int?,
        readE3: suspend () -> Int?,
        nowMs: () -> Long = Polling.monotonicMs
    ): Boolean {
        val layout = readLayout(readE2, nowMs)
        val value = (channel.channel shl 8) or source.e3Code
        if (!write(value) && !Polling.repeatUntil(POLL_MS, RETRY_MS, nowMs) { write(value) }) {
            LastControllerError.record(
                RuntimeException("The monitor stopped answering while switching pane ${channel.channel + 1} to ${source.description}.")
            )
            return false
        }

        val matches = layout?.let { readbackMatches(it, channel, source) }
        if (matches == null) {
            delay(UNCONFIRMABLE_WAIT_MS)
            return true
        }
        if (Polling.until(POLL_MS, TIMEOUT_MS, nowMs, readE3) { matches(it) }) return true
        LastControllerError.record(
            RuntimeException("The monitor didn't confirm pane ${channel.channel + 1} switching to ${source.description}.")
        )
        return false
    }

    /** The layout shown, from E2; a failed or undecodable read (e.g. the busy echo `0x0000`) is
     * retried briefly, since it decides whether the change can be confirmed. */
    private suspend fun readLayout(readE2: suspend () -> Int?, nowMs: () -> Long): Layout? {
        val decode = { e2: Int? -> e2?.takeIf { DdcStatusReader.decodeE2(it) != null }?.let { DdcStatusReader.layoutFromE2(it) } }
        decode(readE2())?.let { return it }
        var layout: Layout? = null
        Polling.until(POLL_MS, RETRY_MS, nowMs, { decode(readE2()) }, hitsNeeded = 1) { layout = it; true }
        return layout
    }
}
