package com.g95nc.controller

import kotlinx.coroutines.delay

/**
 * Shared VCP polling/decoding state machine used by every [MonitorController] implementation.
 *
 * The Odyssey G9's DDC bus can echo stale/busy values (0x00 or 0x3900) for a while after a
 * source or layout switch, so a single read is not trustworthy. This reads E2 repeatedly until
 * it settles, then decodes E3 (pane sources) and E8 (audio) only once the readback looks sane.
 */
object DdcStatusReader {
    data class PollingConfig(
        val maxAttempts: Int = 12,
        val pollDelayMs: Long = 500,
        val zeroConfirmations: Int = 2
    )

    fun layoutFromE2(e2: Int): Layout = when (e2) {
        0x3901, 0x3903 -> Layout.PBP_2_50_50
        0x3907 -> Layout.PBP_3_SQUARE_CENTER
        0x3909 -> Layout.PBP_3_50_25_25
        0x390b -> Layout.PBP_3_25_50_25
        0x390d -> Layout.PBP_3_25_25_50
        0x390f -> Layout.PIP
        else -> Layout.OFF
    }

    /**
     * Decodes pane sources from a 16-bit VCP `0xE3` readback.
     *
     * - 3-way PBP (`PBP_3_*`): empirically verified on real hardware (firmware 1009.2) as a packed
     *   bitfield with bit 15 (`0x8000`) set as the 3-way marker and three 5-bit [SourceCode.e3Code]
     *   fields left-to-right:
     *   - bits 14..10: [PaneChannel.PANE_1] (Left)
     *   - bits 9..5: [PaneChannel.PANE_2] (Middle)
     *   - bits 4..0: [PaneChannel.PANE_3] (Right)
     *   Example: `0xC022` = DP (`0x10`) / HDMI 2 (`0x01`) / HDMI 3 (`0x02`).
     * - 2-way PBP / PIP: high byte = [PaneChannel.PANE_1], low byte = [PaneChannel.PANE_2].
     *
     * Returns null if the readback does not match the expected format or any field is not a valid
     * [SourceCode], indicating a stale/garbage bus echo.
     */
    internal fun decodePanesFromE3(layout: Layout, e3: Int): Map<PaneChannel, SourceCode>? {
        return if (layout.name.startsWith("PBP_3")) {
            if ((e3 and 0x8000) == 0) return null
            val left = SourceCode.fromE3Code((e3 shr 10) and 0x1F) ?: return null
            val middle = SourceCode.fromE3Code((e3 shr 5) and 0x1F) ?: return null
            val right = SourceCode.fromE3Code(e3 and 0x1F) ?: return null
            mapOf(
                PaneChannel.PANE_1 to left,
                PaneChannel.PANE_2 to middle,
                PaneChannel.PANE_3 to right
            )
        } else {
            val left = SourceCode.fromE3Code((e3 shr 8) and 0xFF) ?: return null
            val right = SourceCode.fromE3Code(e3 and 0xFF) ?: return null
            mapOf(
                PaneChannel.PANE_1 to left,
                PaneChannel.PANE_2 to right
            )
        }
    }

    /**
     * @param readVcp reads a single VCP feature by its canonical hex code ("E2", "60", "E3", "E8"),
     * returning null on failure. Bus/tag discovery and CLI-specific formatting stay in the caller.
     */
    suspend fun readStatus(
        config: PollingConfig = PollingConfig(),
        readVcp: suspend (vcp: String) -> Int?
    ): MonitorStatus? {
        var consecutiveZeros = 0

        repeat(config.maxAttempts) {
            val e2 = readVcp("E2")

            if (e2 == null) {
                consecutiveZeros = 0
                delay(config.pollDelayMs)
                return@repeat
            }

            if (e2 == 0 || e2 == 0x3900) {
                consecutiveZeros++
                if (consecutiveZeros < config.zeroConfirmations) {
                    delay(config.pollDelayMs)
                    return@repeat
                }

                // Confirmed Single Source mode - only now is it safe to read 0x60.
                val v60 = readVcp("60") ?: 0
                val mainSource = SourceCode.entries.find { it.mccsCode == v60 }
                return MonitorStatus(
                    layout = Layout.OFF,
                    layoutStatusRaw = e2,
                    paneSources = mainSource?.let { mapOf(PaneChannel.PANE_1 to it) } ?: emptyMap(),
                    audioSource = readSettledAudioSource(config.pollDelayMs, readVcp),
                    mainInputSource = v60
                )
            }

            consecutiveZeros = 0

            if ((e2 and 0xFF00) == 0x3900) {
                val layout = layoutFromE2(e2)
                val e3 = readVcp("E3")
                val panes = e3?.let { decodePanesFromE3(layout, it) }
                if (panes == null) {
                    // Unreadable, or bus is still echoing garbage - retry the whole E2 fetch.
                    delay(config.pollDelayMs)
                    return@repeat
                }

                return MonitorStatus(
                    layout = layout,
                    layoutStatusRaw = e2,
                    paneSources = panes,
                    audioSource = readSettledAudioSource(config.pollDelayMs, readVcp),
                    mainInputSource = 0
                )
            }

            // E2 is neither 0/0x3900 nor 0x39xx - garbage readback, keep waiting.
            delay(config.pollDelayMs)
        }

        return null
    }

    /**
     * A single E8 read taken right after switching the audio pane can echo the pre-switch value
     * for a bit - the same class of DDC-bus lag this file already retries E2/E3 for, just without
     * E8 ever getting the same treatment (that gap was the actual cause of "I switched the audio
     * pane and the UI still shows the old one" - the write worked, but the very next status fetch
     * read the bus before it had settled).
     *
     * An earlier version of this fix just read twice and trusted the second read unconditionally -
     * that covered switching *to* some values but not reliably all of them (e.g. right -> left kept
     * showing right), because a fixed single retry has no way to tell "settled" from "still
     * mid-transition, just to a different stale value." This instead polls (bounded) until two
     * consecutive reads actually agree, the same "don't trust a lone reading" principle E2 already
     * uses via [PollingConfig.zeroConfirmations] - and falls back to the last reading if it never
     * stabilizes within the attempt budget, rather than blocking the whole status fetch forever.
     *
     * The retry budget is kept deliberately small (2 extra reads, 3 total max) rather than matching
     * E2's own generous attempt count: this runs on *every* status fetch, not just ones following an
     * audio switch, and this monitor's DDC/CI bus is documented elsewhere in this file as capable of
     * real instability under heavy polling - piling on more GET traffic than necessary, especially
     * right after a write while the bus may still be settling, isn't free.
     *
     * E8 is also documented as a single-byte value (max 0x02, three options), but this monitor's
     * readback carries a non-zero high byte too (observed: 0x1002) - the same "extra byte" pattern
     * as E2/E3's status reads, just not called out in the protocol notes for E8. Masking to the
     * low byte is what actually matches the three documented options.
     */
    private suspend fun readSettledAudioSource(pollDelayMs: Long, readVcp: suspend (vcp: String) -> Int?): Int {
        var previous = (readVcp("E8") ?: 0) and 0xFF
        repeat(2) {
            delay(pollDelayMs)
            val current = (readVcp("E8") ?: 0) and 0xFF
            if (current == previous) return current
            previous = current
        }
        return previous
    }
}
