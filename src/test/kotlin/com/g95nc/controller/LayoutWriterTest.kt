package com.g95nc.controller

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * LayoutWriter against a fake monitor that behaves like the real one (measured 2026-11-30):
 * layout writes while Off only change the remembered layout, `01` turns on into it, PiP ignores
 * layout writes, and E2 carries PiP size/position bits in every layout.
 */
@OptIn(ExperimentalCoroutinesApi::class) // testScheduler.currentTime
class LayoutWriterTest {

    private class FakeMonitor(
        var on: Boolean,
        var index: Int,
        /** PiP size/position bits (0x50 = large, top-right, as on the measured monitor). They stay
         * set in every layout, so every test runs with them. */
        private val pipBits: Int = 0x50,
        /** Simulates a monitor that never acts on writes. */
        private val stuck: Boolean = false,
        /** Layout writes made while Off that the monitor misses (e.g. just after leaving PiP). */
        private var missedLayoutWritesWhileOff: Int = 0,
        /** `0x01` writes the monitor misses. */
        private var missedOnWrites: Int = 0,
        /** Writes the transport rejects first (Windows re-enumerating the displays). */
        private var rejectedWrites: Int = 0,
        /** The PBP layout `0x02` returns to from PiP. */
        private var lastPbpIndex: Int = 1
    ) {
        val writes = mutableListOf<Int>()
        var reads = 0

        fun e2(): Int {
            reads++
            return 0x3900 or pipBits or (index shl 1) or (if (on) 1 else 0)
        }

        fun write(code: Int): Boolean {
            writes += code
            if (rejectedWrites > 0) {
                rejectedWrites--
                return false
            }
            if (stuck) return true
            when (code) {
                0x00 -> on = false
                0x01 -> if (missedOnWrites > 0) missedOnWrites-- else on = true
                // PiP -> PBP, into the last PBP layout (measured in PiP; untested while off).
                0x02 -> if (on && index == 7) index = lastPbpIndex
                else -> {
                    val target = checkNotNull(Layout.fromCode(code)?.statusIndex)
                    when {
                        index == 7 && target != 7 -> Unit    // PiP (on or remembered) ignores layout writes
                        !on && missedLayoutWritesWhileOff > 0 -> missedLayoutWritesWhileOff--
                        else -> index = target               // while off: remembered only
                    }
                }
            }
            if (index != 7) lastPbpIndex = index
            return true
        }

        val shown: Layout get() = if (on) Layout.fromStatusIndex(index)!! else Layout.OFF
    }


    /** Windows timing on the test's virtual clock, so every bound is the scheduler's time. */
    private fun TestScope.confirm() = LayoutWriter.Confirm(nowMs = { testScheduler.currentTime })

    /** Linux/macOS timing on the test's virtual clock. */
    private fun TestScope.fixed() = LayoutWriter.Fixed(nowMs = { testScheduler.currentTime })

    private suspend fun FakeMonitor.set(layout: Layout, timing: LayoutWriter.Timing) =
        LayoutWriter.setLayout(layout, timing, write = { write(it) }, readE2 = { e2() })

    @Test
    fun fromOff_writesTheLayoutThenTurnsOnIntoIt() = runTest {
        val monitor = FakeMonitor(on = false, index = 1)
        assertTrue(monitor.set(Layout.PBP_2_50_50, confirm()))
        assertEquals(listOf(0x03, 0x01), monitor.writes)
        assertEquals(Layout.PBP_2_50_50, monitor.shown)
    }

    @Test
    fun whileOn_switchesDirectly() = runTest {
        val monitor = FakeMonitor(on = true, index = 1)
        assertTrue(monitor.set(Layout.PBP_3_50_25_25, confirm()))
        assertEquals(listOf(0x07), monitor.writes)
        assertEquals(Layout.PBP_3_50_25_25, monitor.shown)
    }

    @Test
    fun alreadyThere_sendsNothing() = runTest {
        val monitor = FakeMonitor(on = true, index = 0)
        assertTrue(monitor.set(Layout.PBP_2_50_50, confirm()))
        assertEquals(emptyList(), monitor.writes)
    }

    @Test
    fun off_sendsOnlyZero() = runTest {
        val monitor = FakeMonitor(on = true, index = 3)
        assertTrue(monitor.set(Layout.OFF, confirm()))
        assertEquals(listOf(0x00), monitor.writes)
        assertEquals(Layout.OFF, monitor.shown)
    }

    @Test
    fun legacyLastSplit_fromOff_turnsOn() = runTest {
        val monitor = FakeMonitor(on = false, index = 4)
        assertTrue(monitor.set(Layout.PBP_2_LAST, confirm()))
        assertEquals(listOf(0x01), monitor.writes)
    }

    @Test
    fun legacyLastSplit_whenOn_sendsNothing() = runTest {
        val monitor = FakeMonitor(on = true, index = 4)
        assertTrue(monitor.set(Layout.PBP_2_LAST, confirm()))
        assertEquals(emptyList(), monitor.writes)
    }

    // Measured 2026-11-30: PiP ignores layout writes, and so does Off with PiP remembered (E2
    // 0x395E after three tries), so going via Off stranded the monitor at Off. 0x02 in PiP switched
    // back to the last PBP layout in ~4s.

    @Test
    fun fromPip_02ReturnsToTheLastPbpLayout() = runTest {
        val monitor = FakeMonitor(on = true, index = 7, lastPbpIndex = 1)
        assertTrue(monitor.set(Layout.PBP_2_LARGE_LEFT, confirm()))
        assertEquals(listOf(0x02), monitor.writes, "one switch when the target is the last PBP layout")
        assertEquals(Layout.PBP_2_LARGE_LEFT, monitor.shown)
    }

    @Test
    fun fromPip_toAnotherLayout_02ThenTheLayout() = runTest {
        val monitor = FakeMonitor(on = true, index = 7, lastPbpIndex = 1)
        assertTrue(monitor.set(Layout.PBP_3_EQUAL, confirm()))
        assertEquals(listOf(0x02, 0x06), monitor.writes)
        assertEquals(Layout.PBP_3_EQUAL, monitor.shown)
    }

    @Test
    fun offRememberingPip_turnsOnIntoPipThenLeavesIt() = runTest {
        val monitor = FakeMonitor(on = false, index = 7, lastPbpIndex = 1)
        assertTrue(monitor.set(Layout.PBP_2_LARGE_LEFT, confirm()))
        assertEquals(listOf(0x01, 0x02), monitor.writes)
        assertEquals(Layout.PBP_2_LARGE_LEFT, monitor.shown)
    }

    @Test
    fun offRememberingPip_toPip_turnsOn() = runTest {
        val monitor = FakeMonitor(on = false, index = 7)
        assertTrue(monitor.set(Layout.PIP, confirm()))
        assertEquals(listOf(0x10, 0x01), monitor.writes)
        assertEquals(Layout.PIP, monitor.shown)
    }

    @Test
    fun offRememberingPip_reportsWhenTheMonitorDoesNotTurnOn() = runTest {
        LastControllerError.clear()
        val monitor = FakeMonitor(on = false, index = 7, missedOnWrites = 99)
        assertFalse(monitor.set(Layout.PBP_2_LARGE_LEFT, confirm()))
        assertEquals(listOf(0x01), monitor.writes)
        assertEquals(
            "The monitor didn't turn on (needed to leave PiP for Large-1 / Small-2) - it reports: Off.",
            LastControllerError.message
        )
    }

    @Test
    fun fromPip_reportsWhenTheMonitorDoesNotLeave() = runTest {
        LastControllerError.clear()
        val monitor = FakeMonitor(on = true, index = 7, stuck = true)
        assertFalse(monitor.set(Layout.PBP_2_LARGE_LEFT, confirm()))
        assertEquals(listOf(0x02), monitor.writes)
        assertEquals(
            "The monitor didn't leave PiP (needed to switch to Large-1 / Small-2) - it reports: PiP.",
            LastControllerError.message
        )
    }

    @Test
    fun fixedTiming_fromPip_02ReturnsToLastPbpWithoutSecondSwitchIfAlreadyTarget() = runTest {
        val monitor = FakeMonitor(on = true, index = 7, lastPbpIndex = 1)
        assertTrue(monitor.set(Layout.PBP_2_LARGE_LEFT, fixed()))
        assertEquals(listOf(0x02), monitor.writes)
        assertEquals(Layout.PBP_2_LARGE_LEFT, monitor.shown)
        // 3s initial wait + 2 confirming polls at 1.5s each
        assertEquals(6_000L, testScheduler.currentTime)
    }

    @Test
    fun fixedTiming_fromPip_toAnotherLayout_sends02ConfirmsThenSendsTarget() = runTest {
        val monitor = FakeMonitor(on = true, index = 7, lastPbpIndex = 1)
        assertTrue(monitor.set(Layout.PBP_3_EQUAL, fixed()))
        assertEquals(listOf(0x02, 0x06), monitor.writes)
        assertEquals(Layout.PBP_3_EQUAL, monitor.shown)
        assertEquals(12_000L, testScheduler.currentTime)
    }

    @Test
    fun fixedTiming_offRememberingPip_turnsOnConfirmsLeavesPipThenSwitchesToTarget() = runTest {
        val monitor = FakeMonitor(on = false, index = 7, lastPbpIndex = 1)
        assertTrue(monitor.set(Layout.PBP_3_EQUAL, fixed()))
        assertEquals(listOf(0x01, 0x02, 0x06), monitor.writes)
        assertEquals(Layout.PBP_3_EQUAL, monitor.shown)
        assertEquals(18_000L, testScheduler.currentTime)
    }

    @Test
    fun fixedTiming_fromPip_resends02OnceIfMissed() = runTest {
        var missedFirst02 = true
        val monitor = FakeMonitor(on = true, index = 7, lastPbpIndex = 1)
        val ok = LayoutWriter.setLayout(
            Layout.PBP_2_LARGE_LEFT, fixed(),
            write = { code ->
                if (code == 0x02 && missedFirst02) {
                    missedFirst02 = false
                    monitor.writes += code
                    true // monitor ignored it while still settling
                } else {
                    monitor.write(code)
                }
            },
            readE2 = { monitor.e2() }
        )
        assertTrue(ok)
        assertEquals(listOf(0x02, 0x02), monitor.writes)
        assertEquals(Layout.PBP_2_LARGE_LEFT, monitor.shown)
    }

    @Test
    fun fixedTiming_fromPip_resendsTargetLayoutOnceIfMissedAfterLeavingPip() = runTest {
        var missedFirstTarget = true
        val monitor = FakeMonitor(on = true, index = 7, lastPbpIndex = 1)
        val ok = LayoutWriter.setLayout(
            Layout.PBP_3_EQUAL, fixed(),
            write = { code ->
                if (code == 0x06 && missedFirstTarget) {
                    missedFirstTarget = false
                    monitor.writes += code
                    true // monitor ignored it right after leaving PiP
                } else {
                    monitor.write(code)
                }
            },
            readE2 = { monitor.e2() }
        )
        assertTrue(ok)
        assertEquals(listOf(0x02, 0x06, 0x06), monitor.writes)
        assertEquals(Layout.PBP_3_EQUAL, monitor.shown)
    }

    @Test
    fun confirm_waitsOnlyAsLongAsTheMonitorNeeds() = runTest {
        val monitor = FakeMonitor(on = false, index = 1)
        monitor.set(Layout.PBP_2_50_50, confirm())
        // Two matching polls (500ms apart) for the remembered layout, then two for "on".
        assertEquals(4 * 500L, testScheduler.currentTime)
    }

    @Test
    fun confirm_reportsAClearErrorWhenTheMonitorDoesNotSwitch() = runTest {
        LastControllerError.clear()
        val monitor = FakeMonitor(on = true, index = 1, stuck = true)
        assertFalse(monitor.set(Layout.PBP_3_EQUAL, confirm()))
        assertEquals(
            "The monitor didn't switch to Equal split 1-2-3 - it reports: Large-1 / Small-2.",
            LastControllerError.message
        )
        assertEquals(12_000L, testScheduler.currentTime)
    }

    @Test
    fun confirm_aBusyEchoIsReportedAsUnreadable_notAsOff() = runTest {
        // The bus can echo 0x0000 while the monitor is busy; that isn't "Off".
        LastControllerError.clear()
        var reads = 0
        val ok = LayoutWriter.setLayout(
            Layout.PBP_3_EQUAL, confirm(),
            write = { true },
            readE2 = { if (reads++ == 0) 0x3953 else 0x0000 }
        )
        assertFalse(ok)
        assertEquals(
            "The monitor didn't switch to Equal split 1-2-3 - it reports: an unreadable value (0x0000).",
            LastControllerError.message
        )
    }

    @Test
    fun confirm_noAnswerAtTheEnd_isReportedAsNoAnswer() = runTest {
        LastControllerError.clear()
        var reads = 0
        val ok = LayoutWriter.setLayout(
            Layout.PBP_3_EQUAL, confirm(),
            write = { true },
            readE2 = { if (reads++ == 0) 0x3953 else null }
        )
        assertFalse(ok)
        assertEquals("The monitor didn't switch to Equal split 1-2-3 - it reports: no answer.", LastControllerError.message)
    }

    // An unreadable state can't pick the route (direct, via remember + 0x01, or out of PiP).

    @Test
    fun confirm_unreadableFirstRead_isReadAgain() = runTest {
        val monitor = FakeMonitor(on = false, index = 1)
        var first = true
        val ok = LayoutWriter.setLayout(
            Layout.PBP_2_50_50, confirm(),
            write = { monitor.write(it) },
            readE2 = { if (first) { first = false; null } else monitor.e2() }
        )
        assertTrue(ok)
        assertEquals(listOf(0x03, 0x01), monitor.writes)
    }

    @Test
    fun confirm_neverReadable_sendsNothing() = runTest {
        LastControllerError.clear()
        val writes = mutableListOf<Int>()
        val ok = LayoutWriter.setLayout(Layout.PBP_2_50_50, confirm(), write = { writes += it; true }, readE2 = { null })
        assertFalse(ok)
        assertEquals(emptyList(), writes)
        assertEquals(3_000L, testScheduler.currentTime)
        assertEquals(
            "Couldn't read the monitor's current layout, so 50/50 wasn't sent. Try again in a moment.",
            LastControllerError.message
        )
    }

    @Test
    fun fixedTiming_neverReadable_sendsOnlyTheLayout() = runTest {
        // Linux/macOS: what the app always did; no 0x01, which was never tested while on.
        val writes = mutableListOf<Int>()
        var reads = 0
        val ok = LayoutWriter.setLayout(
            Layout.PBP_2_50_50, LayoutWriter.Fixed(),
            write = { writes += it; true },
            readE2 = { reads++; null }
        )
        assertTrue(ok)
        assertEquals(listOf(0x03), writes)
        assertEquals(3, reads, "the first read and two more")
    }

    @Test
    fun fixedTiming_usesFixedWaitsAndNeverPolls() = runTest {
        val fromOff = FakeMonitor(on = false, index = 1)
        assertTrue(fromOff.set(Layout.PBP_2_50_50, LayoutWriter.Fixed()))
        assertEquals(listOf(0x03, 0x01), fromOff.writes)
        assertEquals(1, fromOff.reads, "only the initial state read")
        assertEquals(1_000L, testScheduler.currentTime)
    }

    @Test
    fun fixedTiming_aFailedWriteStopsTheSequence() = runTest {
        val writes = mutableListOf<Int>()
        val ok = LayoutWriter.setLayout(
            Layout.PBP_2_50_50, LayoutWriter.Fixed(),
            write = { writes += it; false },
            readE2 = { 0x3902 }
        )
        assertFalse(ok)
        assertEquals(listOf(0x03), writes)
    }

    // A switch makes Windows re-enumerate the displays, so writes can fail or be missed.

    @Test
    fun confirm_aWriteThatKeepsFailingIsRetriedThenReported() = runTest {
        LastControllerError.clear()
        val writes = mutableListOf<Int>()
        val ok = LayoutWriter.setLayout(
            Layout.PBP_2_50_50, confirm(),
            write = { writes += it; false },
            readE2 = { 0x3902 }
        )
        assertFalse(ok)
        // The first write, then one retry every 500ms for 8s.
        assertEquals(List(17) { 0x03 }, writes)
        assertEquals(8_000L, testScheduler.currentTime)
        assertEquals("The monitor stopped answering while switching to 50/50.", LastControllerError.message)
    }

    @Test
    fun confirm_retriesWritesTheTransportRejects() = runTest {
        val monitor = FakeMonitor(on = false, index = 0, rejectedWrites = 3)
        assertTrue(monitor.set(Layout.PBP_2_LARGE_LEFT, confirm()))
        assertEquals(listOf(0x04, 0x04, 0x04, 0x04, 0x01), monitor.writes)
        assertEquals(Layout.PBP_2_LARGE_LEFT, monitor.shown)
    }

    @Test
    fun fromOff_resendsAMissedLayout() = runTest {
        val monitor = FakeMonitor(on = false, index = 0, missedLayoutWritesWhileOff = 1)
        assertTrue(monitor.set(Layout.PBP_2_LARGE_LEFT, confirm()))
        assertEquals(listOf(0x04, 0x04, 0x01), monitor.writes)
        assertEquals(Layout.PBP_2_LARGE_LEFT, monitor.shown)
    }

    @Test
    fun fromOff_neverTurnsOnIntoTheOldLayoutWhenTheNewOneIsNotTaken() = runTest {
        LastControllerError.clear()
        val monitor = FakeMonitor(on = false, index = 0, missedLayoutWritesWhileOff = 99)
        assertFalse(monitor.set(Layout.PBP_2_LARGE_LEFT, confirm()))
        assertEquals(listOf(0x04, 0x04, 0x04), monitor.writes, "no 0x01")
        assertEquals(Layout.OFF, monitor.shown)
        assertEquals(
            "The monitor didn't accept Large-1 / Small-2 while off - it reports: Off.",
            LastControllerError.message
        )
    }

    @Test
    fun fromOff_resendsAMissedTurnOn() = runTest {
        val monitor = FakeMonitor(on = false, index = 1, missedOnWrites = 1)
        assertTrue(monitor.set(Layout.PBP_3_EQUAL, confirm()))
        assertEquals(listOf(0x06, 0x01, 0x01), monitor.writes)
        assertEquals(Layout.PBP_3_EQUAL, monitor.shown)
    }

    @Test
    fun confirm_slowReadsCannotStretchTheTimeout() = runTest {
        // Each read takes 2s of real time (as when Windows is re-enumerating the displays).
        var clock = 0L
        val monitor = FakeMonitor(on = true, index = 1, stuck = true)
        val ok = LayoutWriter.setLayout(
            Layout.PBP_3_EQUAL, LayoutWriter.Confirm(nowMs = { clock }),
            write = { monitor.write(it) },
            readE2 = { clock += 2_000; monitor.e2() }
        )
        assertFalse(ok)
        // The state read, then polls at 4s..14s on the read clock (the 12s timeout counts from
        // 2s), then the read for the error message: 8, where 24 polls would fit the 500ms intervals.
        assertEquals(8, monitor.reads)
    }
}
