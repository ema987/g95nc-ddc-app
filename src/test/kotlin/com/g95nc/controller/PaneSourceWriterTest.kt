package com.g95nc.controller

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class) // testScheduler.currentTime
class PaneSourceWriterTest {

    // E3 readback, from real readings: 2-way/PiP 0x0110 = pane 1 HDMI 2, pane 2 DP;
    // 3-way 0x8602 = pane 1 HDMI 2, pane 2 DP, pane 3 HDMI 3;
    // 3-way 0xC022 = pane 1 DP, pane 2 HDMI 2, pane 3 HDMI 3.

    @Test
    fun readbackMatches_twoWayPane1_isTheHighByte() {
        assertTrue(PaneSourceWriter.readbackMatches(Layout.PBP_2_50_50, PaneChannel.PANE_1, SourceCode.HDMI2)!!(0x0110))
    }

    @Test
    fun readbackMatches_pipSub_isTheLowByte() {
        assertTrue(PaneSourceWriter.readbackMatches(Layout.PIP, PaneChannel.PANE_2, SourceCode.DP)!!(0x0110))
    }

    @Test
    fun readbackMatches_rejectsADifferentInput() {
        assertFalse(PaneSourceWriter.readbackMatches(Layout.PBP_2_50_50, PaneChannel.PANE_2, SourceCode.HDMI1)!!(0x0110))
    }

    @Test
    fun readbackMatches_threeWayPanes_decodePackedBitfield() {
        assertTrue(PaneSourceWriter.readbackMatches(Layout.PBP_3_EQUAL, PaneChannel.PANE_1, SourceCode.HDMI2)!!(0x8602))
        assertTrue(PaneSourceWriter.readbackMatches(Layout.PBP_3_EQUAL, PaneChannel.PANE_2, SourceCode.DP)!!(0x8602))
        assertTrue(PaneSourceWriter.readbackMatches(Layout.PBP_3_EQUAL, PaneChannel.PANE_3, SourceCode.HDMI3)!!(0x8602))
        assertTrue(PaneSourceWriter.readbackMatches(Layout.PBP_3_EQUAL, PaneChannel.PANE_1, SourceCode.DP)!!(0xC022))
        assertTrue(PaneSourceWriter.readbackMatches(Layout.PBP_3_EQUAL, PaneChannel.PANE_2, SourceCode.HDMI2)!!(0xC022))
        assertTrue(PaneSourceWriter.readbackMatches(Layout.PBP_3_EQUAL, PaneChannel.PANE_3, SourceCode.HDMI3)!!(0xC022))
    }

    @Test
    fun readbackMatches_off_isNotReported() {
        assertNull(PaneSourceWriter.readbackMatches(Layout.OFF, PaneChannel.PANE_1, SourceCode.HDMI2))
    }

    private fun TestScope.clock(): () -> Long = { testScheduler.currentTime }

    @Test
    fun setSource_writesPaneAndInput_andReturnsOnceConfirmed() = runTest {
        var e3 = 0x8600
        val writes = mutableListOf<Int>()
        val ok = PaneSourceWriter.setSource(
            PaneChannel.PANE_3, SourceCode.HDMI3,
            write = { writes += it; e3 = 0x8600 or (it and 0x1F); true },
            readE2 = { 0x3907 },
            readE3 = { e3 },
            nowMs = clock()
        )
        assertTrue(ok)
        assertEquals(listOf(0x0202), writes)
        assertEquals(2 * PaneSourceWriter.POLL_MS, testScheduler.currentTime)
    }

    @Test
    fun setSource_unreadableLayout_writesThenWaitsTheFixedTime() = runTest {
        val writes = mutableListOf<Int>()
        val ok = PaneSourceWriter.setSource(
            PaneChannel.PANE_1, SourceCode.DP,
            write = { writes += it; true },
            readE2 = { 0x3900 }, // Off: E3 does not report panes
            readE3 = { 0x8602 },
            nowMs = clock()
        )
        assertTrue(ok)
        assertEquals(listOf(0x0010), writes)
        assertEquals(PaneSourceWriter.UNCONFIRMABLE_WAIT_MS, testScheduler.currentTime)
    }

    @Test
    fun setSource_reportsWhenTheMonitorNeverShowsTheChange() = runTest {
        LastControllerError.clear()
        val ok = PaneSourceWriter.setSource(
            PaneChannel.PANE_2, SourceCode.HDMI1,
            write = { true },
            readE2 = { 0x3901 },
            readE3 = { 0x0110 },
            nowMs = clock()
        )
        assertFalse(ok)
        assertEquals("The monitor didn't confirm pane 2 switching to HDMI 1.", LastControllerError.message)
    }

    @Test
    fun setSource_aRejectedWriteIsRetriedThenReported() = runTest {
        LastControllerError.clear()
        val writes = mutableListOf<Int>()
        val ok = PaneSourceWriter.setSource(
            PaneChannel.PANE_2, SourceCode.HDMI1,
            write = { writes += it; false },
            readE2 = { 0x3901 },
            readE3 = { 0x0110 },
            nowMs = clock()
        )
        assertFalse(ok)
        // The first write, then one retry every 500ms for 3s.
        assertEquals(List(7) { 0x0100 }, writes)
        assertEquals("The monitor stopped answering while switching pane 2 to HDMI 1.", LastControllerError.message)
    }

    @Test
    fun setSource_aBusyEchoIsReadAgainSoTheChangeCanBeConfirmed() = runTest {
        // 0x0000 is the busy echo; once E2 reads properly the write is confirmed from E3.
        var e2Reads = 0
        var e3 = 0x0110
        val ok = PaneSourceWriter.setSource(
            PaneChannel.PANE_2, SourceCode.HDMI1,
            write = { e3 = 0x0100; true },
            readE2 = { if (e2Reads++ == 0) 0x0000 else 0x3901 },
            readE3 = { e3 },
            nowMs = clock()
        )
        assertTrue(ok)
        assertEquals(2, e2Reads)
        assertEquals(500L + 2 * PaneSourceWriter.POLL_MS, testScheduler.currentTime, "no fixed 4s wait")
    }
}
