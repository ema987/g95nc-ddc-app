package com.g95nc.controller

import kotlinx.coroutines.delay

/**
 * Shared E2 layout-switching logic for all three [MonitorController] implementations. Like
 * [AudioSourceWriter], only the algorithm is shared; each controller supplies its own transport
 * via the [write]/[readE2] lambdas, plus a [Timing].
 *
 * Behaviour measured on real hardware (Windows, firmware 1009.2, 2026-11-30; see docs/PROTOCOL.md):
 * - While Off, writing a layout doesn't turn PBP on - it only changes the remembered layout (E2
 *   bits 1-3 follow within ~0.6s). `0x01` then turns on straight into it: one mode switch.
 * - While in PiP, layout writes are ignored (also when followed by `0x01`). They're still ignored
 *   once it's Off with PiP remembered (E2 `0x39xE`), so going via Off strands the monitor at Off.
 *   `0x02` is the way out: in PiP it switches back to PBP, into the last PBP layout (see
 *   [leavePip]).
 * - Otherwise a layout write switches directly. Switches took 1.2-6s to show in the readback.
 * - During a switch Windows re-enumerates the displays and writes can fail; [Confirm] retries.
 */
object LayoutWriter {
    sealed interface Timing

    /** Poll E2 to confirm each stage (Windows, where reads are fast and this was measured). */
    data class Confirm(
        val pollMs: Long = 500,
        /** Waiting for the monitor to turn off, or to show the final layout. */
        val switchTimeoutMs: Long = 12_000,
        /** Waiting for a write made while Off to change the remembered layout. */
        val rememberTimeoutMs: Long = 3_000,
        /** How many times to send the layout while Off before giving up. Giving up beats sending
         * `0x01` anyway, which would turn on into the old remembered layout instead. */
        val rememberAttempts: Int = 3,
        /** How long to keep retrying a write the transport rejects, e.g. while Windows
         * re-enumerates the displays after a switch. */
        val writeRetryMs: Long = 8_000,
        /** How long to keep trying to read the current state before giving up without writing. */
        val unreadableTimeoutMs: Long = 3_000,
        /** Monotonic clock in ms; see [Polling]. */
        val nowMs: () -> Long = Polling.monotonicMs
    ) : Timing

    /**
     * Fixed waits, no polling (Linux/macOS). Their timing hasn't been tested on real hardware with
     * this sequence, so it only adds the waits the sequence itself needs; the caller's existing
     * settle delays after a layout change are unchanged.
     */
    data class Fixed(
        /** After a write while Off, before `0x01`. The readback followed within ~0.6s on Windows. */
        val afterRememberMs: Long = 1_000,
        /** Initial pause after a mode switch during PiP exit before checking E2, to avoid
         * unnecessary DDC traffic while the monitor/OS is still switching. */
        val initialSwitchWaitMs: Long = 3_000,
        /** Poll interval when confirming each stage of a multi-step PiP exit. */
        val stagePollMs: Long = 1_500,
        /** Max wait for each stage of a multi-step PiP exit (after [initialSwitchWaitMs]). */
        val stageTimeoutMs: Long = 15_000,
        /** Between attempts to read the current state when the first read fails. */
        val rereadDelayMs: Long = 500,
        val rereadAttempts: Int = 2,
        /** Monotonic clock in ms; see [Polling]. */
        val nowMs: () -> Long = Polling.monotonicMs
    ) : Timing

    private val PIP_INDEX = checkNotNull(Layout.PIP.statusIndex)
    private const val PBP_ON = 0x01
    /** PiP -> PBP, into the last PBP layout. In PBP it only makes the screen blink. */
    private const val PBP_MODE = 0x02

    suspend fun setLayout(
        layout: Layout,
        timing: Timing,
        write: suspend (code: Int) -> Boolean,
        readE2: suspend () -> Int?
    ): Boolean {
        val send: suspend (Int) -> Boolean = { code -> send(timing, layout, code, write) }

        if (layout == Layout.OFF) {
            if (!send(Layout.OFF.code)) return false
            return confirm(timing, layout, readE2) { !it.on }
        }

        val state = readState(timing, readE2)

        if (layout == Layout.PBP_2_LAST) {
            // Legacy preset entry: just turn on into whatever the monitor remembers.
            if (state?.on == true) return true
            if (!send(PBP_ON)) return false
            return confirm(timing, layout, readE2) { it.on }
        }

        if (state == null) {
            // Which route is right (direct, Off -> remember + `0x01`, or out of PiP) depends on
            // the state, and `0x01` was never tested while on - so don't guess.
            if (timing is Fixed) {
                // Linux/macOS: what the app always did - one layout write, nothing else.
                return send(layout.code)
            }
            LastControllerError.record(
                RuntimeException("Couldn't read the monitor's current layout, so ${layout.description} wasn't sent. Try again in a moment.")
            )
            return false
        }

        val index = checkNotNull(layout.statusIndex) { "$layout has no status index" }
        val isTarget = { s: DdcStatusReader.E2Status -> s.on && s.layoutIndex == index }
        if (isTarget(state)) return true

        if (state.layoutIndex == PIP_INDEX && layout != Layout.PIP) {
            // PiP (on, or off but remembered) ignores layout writes; `0x02` switches back to PBP.
            return when (timing) {
                is Confirm -> leavePip(layout, state.on, timing, send, readE2, isTarget)
                is Fixed -> leavePipFixed(layout, state.on, timing, send, readE2, isTarget)
            }
        }

        if (state.on) {
            if (!send(layout.code)) return false
            return confirm(timing, layout, readE2, isTarget)
        }

        // Off: make the monitor remember the target, then turn on into it.
        return when (timing) {
            is Fixed -> {
                if (!send(layout.code)) return false
                delay(timing.afterRememberMs)
                send(PBP_ON)
            }
            is Confirm -> turnOnInto(layout, index, timing, send, readE2, isTarget)
        }
    }

    /** E2, decoded. A failed or undecodable first read is retried briefly before giving up. */
    private suspend fun readState(timing: Timing, readE2: suspend () -> Int?): DdcStatusReader.E2Status? {
        val decode = { e2: Int? -> e2?.let { DdcStatusReader.decodeE2(it) } }
        decode(readE2())?.let { return it }
        return when (timing) {
            is Confirm -> {
                var state: DdcStatusReader.E2Status? = null
                Polling.until(timing.pollMs, timing.unreadableTimeoutMs, timing.nowMs, { decode(readE2()) }, hitsNeeded = 1) {
                    state = it
                    true
                }
                state
            }
            is Fixed -> {
                repeat(timing.rereadAttempts) {
                    delay(timing.rereadDelayMs)
                    decode(readE2())?.let { return it }
                }
                null
            }
        }
    }

    /** Off -> [layout] (Windows): remember it, confirmed, then `0x01`. Right after leaving another
     * mode the monitor can miss either write, so each is resent. */
    private suspend fun turnOnInto(
        layout: Layout,
        index: Int,
        timing: Confirm,
        send: suspend (Int) -> Boolean,
        readE2: suspend () -> Int?,
        isTarget: (DdcStatusReader.E2Status) -> Boolean
    ): Boolean {
        val remembers = { s: DdcStatusReader.E2Status -> !s.on && s.layoutIndex == index }
        var remembered = false
        for (attempt in 1..timing.rememberAttempts) {
            if (!send(layout.code)) return false
            if (waitFor(timing, readE2, timing.rememberTimeoutMs) { remembers(it) || isTarget(it) }) {
                remembered = true
                break
            }
        }
        val afterRemember = readE2()
        val now = afterRemember?.let { DdcStatusReader.decodeE2(it) }
        if (now != null && isTarget(now)) return true
        if (!remembered) {
            // Still off with another layout remembered: `0x01` would turn on into that one.
            return fail("The monitor didn't accept ${layout.description} while off", afterRemember)
        }

        // If it's still off with the target remembered after the wait, `0x01` was missed: resend once.
        if (!send(PBP_ON)) return false
        if (waitFor(timing, readE2, timing.switchTimeoutMs, isTarget)) return true
        val after = readE2()?.let { DdcStatusReader.decodeE2(it) }
        if (after != null && remembers(after)) {
            if (!send(PBP_ON)) return false
            return confirm(timing, layout, readE2, isTarget)
        }
        return fail("The monitor didn't switch to ${layout.description}", readE2())
    }

    /**
     * PiP -> another layout (Windows only). Measured 2026-11-30: in PiP, `0x02` switches back to
     * PBP, into the last PBP layout (~4s, one mode switch); layout writes are ignored. If the
     * target is a different PBP layout, it's written once PBP is on (a second switch). Off with PiP
     * remembered ignores layout writes too, so it's turned on into PiP first with `0x01` (measured);
     * whether `0x02` works while off hasn't been tested.
     */
    private suspend fun leavePip(
        layout: Layout,
        isOn: Boolean,
        timing: Confirm,
        send: suspend (Int) -> Boolean,
        readE2: suspend () -> Int?,
        isTarget: (DdcStatusReader.E2Status) -> Boolean
    ): Boolean {
        if (!isOn) {
            if (!send(PBP_ON)) return false
            if (!waitFor(timing, readE2, timing.switchTimeoutMs) { it.on }) {
                return fail("The monitor didn't turn on (needed to leave PiP for ${layout.description})", readE2())
            }
        }
        if (!send(PBP_MODE)) return false
        if (!waitFor(timing, readE2, timing.switchTimeoutMs) { it.on && it.layoutIndex != PIP_INDEX }) {
            return fail("The monitor didn't leave PiP (needed to switch to ${layout.description})", readE2())
        }
        val now = readE2()?.let { DdcStatusReader.decodeE2(it) }
        if (now != null && isTarget(now)) return true
        if (!send(layout.code)) return false
        return confirm(timing, layout, readE2, isTarget)
    }

    /**
     * PiP -> another layout on Linux/macOS ([Fixed]): uses the same command sequence as [leavePip],
     * confirming each mode switch with gentle polling ([waitForStage]) so macOS/Linux display
     * re-enumeration finishes before the next command is sent, and retrying once if a write is
     * missed while the monitor is still settling.
     */
    private suspend fun leavePipFixed(
        layout: Layout,
        isOn: Boolean,
        timing: Fixed,
        send: suspend (Int) -> Boolean,
        readE2: suspend () -> Int?,
        isTarget: (DdcStatusReader.E2Status) -> Boolean
    ): Boolean {
        if (!isOn) {
            if (!send(PBP_ON)) return false
            val turnedOn = waitForStage(timing, readE2) { it.on }
                ?: return fail("The monitor didn't turn on (needed to leave PiP for ${layout.description})", readE2())
            if (turnedOn.layoutIndex != PIP_INDEX) {
                if (isTarget(turnedOn)) return true
                return finishTargetFromPbpFixed(layout, turnedOn, timing, send, readE2, isTarget)
            }
        }

        if (!send(PBP_MODE)) return false
        var leftPip = waitForStage(timing, readE2) { it.on && it.layoutIndex != PIP_INDEX }
        if (leftPip == null) {
            // Monitor may still have been finishing turning on and missed the first 0x02: retry once.
            val current = readE2()?.let { DdcStatusReader.decodeE2(it) }
            if (current != null && current.on && current.layoutIndex == PIP_INDEX) {
                if (!send(PBP_MODE)) return false
                leftPip = waitForStage(timing, readE2) { it.on && it.layoutIndex != PIP_INDEX }
            }
        }
        if (leftPip == null) {
            return fail("The monitor didn't leave PiP (needed to switch to ${layout.description})", readE2())
        }
        if (isTarget(leftPip)) return true
        return finishTargetFromPbpFixed(layout, leftPip, timing, send, readE2, isTarget)
    }

    private suspend fun finishTargetFromPbpFixed(
        layout: Layout,
        previousPbp: DdcStatusReader.E2Status,
        timing: Fixed,
        send: suspend (Int) -> Boolean,
        readE2: suspend () -> Int?,
        isTarget: (DdcStatusReader.E2Status) -> Boolean
    ): Boolean {
        if (!send(layout.code)) return false
        if (waitForStage(timing, readE2, isTarget) != null) return true
        // If still on the previous PBP layout (monitor missed the write right after leaving PiP), retry once.
        val current = readE2()?.let { DdcStatusReader.decodeE2(it) }
        if (current != null && current.on && current.layoutIndex == previousPbp.layoutIndex) {
            if (!send(layout.code)) return false
            if (waitForStage(timing, readE2, isTarget) != null) return true
        }
        return fail("The monitor didn't switch to ${layout.description}", readE2())
    }

    /** Waits [Fixed.initialSwitchWaitMs], then gently polls E2 every [Fixed.stagePollMs] until
     * [done] holds for two decoded reads in a row. Returns the confirmed status, or null on timeout. */
    private suspend fun waitForStage(
        timing: Fixed,
        readE2: suspend () -> Int?,
        done: (DdcStatusReader.E2Status) -> Boolean
    ): DdcStatusReader.E2Status? {
        delay(timing.initialSwitchWaitMs)
        var confirmed: DdcStatusReader.E2Status? = null
        val ok = Polling.until(
            pollMs = timing.stagePollMs,
            timeoutMs = timing.stageTimeoutMs,
            nowMs = timing.nowMs,
            read = { readE2()?.let { DdcStatusReader.decodeE2(it) } },
            hitsNeeded = 2
        ) { status ->
            if (done(status)) {
                confirmed = status
                true
            } else {
                false
            }
        }
        return if (ok) confirmed else null
    }

    /** One write. With [Confirm], a write the transport rejects is retried for up to
     * [Confirm.writeRetryMs]; with [Fixed], a failure ends the sequence straight away, as before. */
    private suspend fun send(timing: Timing, layout: Layout, code: Int, write: suspend (Int) -> Boolean): Boolean {
        if (write(code)) return true
        if (timing !is Confirm) return false
        if (Polling.repeatUntil(timing.pollMs, timing.writeRetryMs, timing.nowMs) { write(code) }) return true
        LastControllerError.record(RuntimeException("The monitor stopped answering while switching to ${targetName(layout)}."))
        return false
    }

    /** Final stage: with [Confirm], poll until the readback matches (recording a clear error if it
     * never does); with [Fixed], return immediately as before - the caller's own delays apply. */
    private suspend fun confirm(
        timing: Timing,
        layout: Layout,
        readE2: suspend () -> Int?,
        done: (DdcStatusReader.E2Status) -> Boolean
    ): Boolean {
        if (timing !is Confirm) return true
        if (waitFor(timing, readE2, timing.switchTimeoutMs, done)) return true
        return fail("The monitor didn't switch to ${targetName(layout)}", readE2())
    }

    /** Polls E2 until [done] holds for two decoded reads in a row, up to [timeoutMs]. */
    private suspend fun waitFor(
        timing: Confirm,
        readE2: suspend () -> Int?,
        timeoutMs: Long,
        done: (DdcStatusReader.E2Status) -> Boolean
    ): Boolean = Polling.until(timing.pollMs, timeoutMs, timing.nowMs, { readE2()?.let { DdcStatusReader.decodeE2(it) } }, done = done)

    private fun targetName(layout: Layout) = if (layout == Layout.OFF) "Off" else layout.description

    private fun fail(message: String, lastE2: Int?): Boolean {
        val now = when {
            lastE2 == null -> "no answer"
            DdcStatusReader.decodeE2(lastE2) == null -> "an unreadable value (0x${lastE2.toString(16).uppercase().padStart(4, '0')})"
            else -> targetName(DdcStatusReader.layoutFromE2(lastE2))
        }
        LastControllerError.record(RuntimeException("$message - it reports: $now."))
        return false
    }
}
