package com.g95nc.controller

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MonitorActionsTest {

    private fun status(
        layout: Layout,
        panes: Map<PaneChannel, SourceCode> = emptyMap(),
        audio: Int = 0
    ) = MonitorStatus(layout = layout, layoutStatusRaw = 0, paneSources = panes, audioSource = audio, mainInputSource = 0)

    @Test
    fun testApplyTarget_noopWhenTargetAlreadyMatchesCurrentStatus() = runTest {
        val fake = FakeMonitorController()
        val current = status(Layout.PBP_2_50_50, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1, PaneChannel.PANE_2 to SourceCode.HDMI2), audio = 1)

        MonitorActions.applyTarget(
            controller = fake,
            currentStatus = current,
            targetLayout = Layout.PBP_2_50_50,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1, PaneChannel.PANE_2 to SourceCode.HDMI2),
            targetAudioSource = 1
        )

        assertEquals(emptyList<FakeMonitorController.Call>(), fake.calls)
    }

    @Test
    fun testApplyTarget_changesLayoutThenSourcesInOrder() = runTest {
        val fake = FakeMonitorController()
        val current = status(Layout.OFF, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1))

        MonitorActions.applyTarget(
            controller = fake,
            currentStatus = current,
            targetLayout = Layout.PBP_2_50_50,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI2, PaneChannel.PANE_2 to SourceCode.DP)
        )

        assertEquals(
            listOf(
                FakeMonitorController.Call.SetLayout(Layout.PBP_2_50_50),
                FakeMonitorController.Call.SetSource(PaneChannel.PANE_1, SourceCode.HDMI2),
                FakeMonitorController.Call.SetSource(PaneChannel.PANE_2, SourceCode.DP)
            ),
            fake.calls
        )
    }

    @Test
    fun testApplyTarget_skipsSettleDelayAfterFinalWriteOnly() = runTest {
        val fake = FakeMonitorController()
        val current = status(Layout.OFF, emptyMap())

        MonitorActions.applyTarget(
            controller = fake,
            currentStatus = current,
            targetLayout = Layout.PBP_2_50_50,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1, PaneChannel.PANE_2 to SourceCode.HDMI2)
        )

        // 1 layout-settle delay + 1 inter-source delay (between pane 1 and pane 2), but none
        // after the final write - getStatus()'s own retry loop absorbs that settle time instead.
        val expectedElapsed = MonitorActions.LAYOUT_SETTLE_DELAY_MS + MonitorActions.SOURCE_SETTLE_DELAY_MS
        assertEquals(expectedElapsed, testScheduler.currentTime)
    }

    @Test
    fun testApplyTarget_usesSetMainSourceWhenTargetLayoutIsOff() = runTest {
        val fake = FakeMonitorController()
        val current = status(Layout.PBP_2_50_50, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1, PaneChannel.PANE_2 to SourceCode.HDMI2))

        MonitorActions.applyTarget(
            controller = fake,
            currentStatus = current,
            targetLayout = Layout.OFF,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.DP)
        )

        assertEquals(
            listOf(
                FakeMonitorController.Call.SetLayout(Layout.OFF),
                FakeMonitorController.Call.SetMainSource(SourceCode.DP)
            ),
            fake.calls
        )
    }

    @Test
    fun testApplyTarget_revertRestoresAudioSource() = runTest {
        // Regression test: the original revert/preset-apply code paths never restored audio on
        // revert, silently leaving it changed even though MonitorStatus already carries it.
        val fake = FakeMonitorController()
        val current = status(Layout.OFF, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1), audio = 2)
        val previous = status(Layout.OFF, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1), audio = 1)

        MonitorActions.applyTarget(
            controller = fake,
            currentStatus = current,
            targetLayout = previous.layout,
            targetPaneSources = previous.paneSources,
            targetAudioSource = previous.audioSource
        )

        assertEquals(listOf<FakeMonitorController.Call>(FakeMonitorController.Call.SetAudioSource(1)), fake.calls)
    }

    @Test
    fun testApplyTarget_doesNotWriteAudioWhenTargetIsNull() = runTest {
        val fake = FakeMonitorController()
        val current = status(Layout.OFF, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1), audio = 2)

        MonitorActions.applyTarget(
            controller = fake,
            currentStatus = current,
            targetLayout = Layout.OFF,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1),
            targetAudioSource = null
        )

        assertEquals(emptyList<FakeMonitorController.Call>(), fake.calls)
    }

    @Test
    fun testApplyTarget_returnsTrueWhenEveryAttemptedWriteSucceeds() = runTest {
        val fake = FakeMonitorController()
        val current = status(Layout.OFF, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1))

        val result = MonitorActions.applyTarget(
            controller = fake,
            currentStatus = current,
            targetLayout = Layout.PBP_2_50_50,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI2, PaneChannel.PANE_2 to SourceCode.DP)
        )

        assertTrue(result)
    }

    @Test
    fun testApplyTarget_returnsFalseWhenAWriteFails_butStillAttemptsTheRest() = runTest {
        val fake = FakeMonitorController(shouldSucceed = false)
        val current = status(Layout.OFF, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1))

        val result = MonitorActions.applyTarget(
            controller = fake,
            currentStatus = current,
            targetLayout = Layout.PBP_2_50_50,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI2, PaneChannel.PANE_2 to SourceCode.DP),
            targetAudioSource = 1
        )

        assertFalse(result)
        assertEquals(
            listOf(
                FakeMonitorController.Call.SetLayout(Layout.PBP_2_50_50),
                FakeMonitorController.Call.SetSource(PaneChannel.PANE_1, SourceCode.HDMI2),
                FakeMonitorController.Call.SetSource(PaneChannel.PANE_2, SourceCode.DP),
                FakeMonitorController.Call.SetAudioSource(1)
            ),
            fake.calls
        )
    }

    @Test
    fun testApplyTarget_confirmingController_skipsFixedDelays() = runTest {
        // Windows: setLayout/setSource only return once the monitor confirms, so no blind waits.
        val fake = FakeMonitorController(statusToReturn = status(Layout.PBP_2_50_50, emptyMap()), confirmsWrites = true)
        MonitorActions.applyTarget(
            controller = fake,
            currentStatus = status(Layout.OFF, emptyMap()),
            targetLayout = Layout.PBP_2_50_50,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1, PaneChannel.PANE_2 to SourceCode.HDMI2)
        )
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun testApplyTarget_confirmingController_skipsPanesAlreadyShowingTheTarget() = runTest {
        // After switching from Off, the re-read status shows pane 1 already on HDMI2.
        val afterSwitch = status(Layout.PBP_2_50_50, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI2, PaneChannel.PANE_2 to SourceCode.DP))
        val fake = FakeMonitorController(statusToReturn = afterSwitch, confirmsWrites = true)
        MonitorActions.applyTarget(
            controller = fake,
            currentStatus = status(Layout.OFF, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI2)),
            targetLayout = Layout.PBP_2_50_50,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI2, PaneChannel.PANE_2 to SourceCode.HDMI1)
        )
        assertEquals(
            listOf(
                FakeMonitorController.Call.SetLayout(Layout.PBP_2_50_50),
                FakeMonitorController.Call.SetSource(PaneChannel.PANE_2, SourceCode.HDMI1)
            ),
            fake.calls
        )
    }

    @Test
    fun testApplyTarget_confirmingController_keepsTheLayoutFailureReason() = runTest {
        // The status re-read clears LastControllerError; the layout failure's reason must survive it.
        val failing = object : MonitorController by FakeMonitorController(confirmsWrites = true) {
            override suspend fun setLayout(layout: Layout): Boolean {
                LastControllerError.record(RuntimeException("The monitor didn't switch to 50/50 - it reports: Off."))
                return false
            }
            override suspend fun getStatus(): MonitorStatus? {
                LastControllerError.clear()
                return null
            }
        }
        val ok = MonitorActions.applyTarget(
            controller = failing,
            currentStatus = status(Layout.OFF),
            targetLayout = Layout.PBP_2_50_50,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1)
        )
        assertFalse(ok)
        assertEquals("The monitor didn't switch to 50/50 - it reports: Off.", LastControllerError.message)
    }

    // Real hardware, PiP -> Large-1 / Small-2 (2026-11-30): E2 confirmed the switch while every
    // other code failed for a while, and the DP pane stayed black.

    @Test
    fun testApplyTarget_confirmingController_waitsForTheMonitorBeforeWritingInputs() = runTest {
        val afterSwitch = status(Layout.PBP_2_LARGE_LEFT, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI2, PaneChannel.PANE_2 to SourceCode.DP))
        var reads = 0
        val busyAtFirst = object : MonitorController by FakeMonitorController(confirmsWrites = true) {
            val writes = mutableListOf<PaneChannel>()
            override suspend fun getStatus(): MonitorStatus? = if (++reads < 3) null else afterSwitch
            override suspend fun setSource(channel: PaneChannel, sourceCode: SourceCode): Boolean { writes += channel; return true }
        }
        val ok = MonitorActions.applyTarget(
            controller = busyAtFirst,
            currentStatus = status(Layout.PIP, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI2, PaneChannel.PANE_2 to SourceCode.DP)),
            targetLayout = Layout.PBP_2_LARGE_LEFT,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI2, PaneChannel.PANE_2 to SourceCode.HDMI1)
        )
        assertTrue(ok)
        assertEquals(3, reads)
        assertEquals(listOf(PaneChannel.PANE_2), busyAtFirst.writes, "only the pane the fresh status shows is wrong")
    }

    @Test
    fun testApplyTarget_confirmingController_leavesInputsAloneIfTheMonitorNeverAnswers() = runTest {
        LastControllerError.clear()
        val fake = FakeMonitorController(statusToReturn = null, confirmsWrites = true)
        val ok = MonitorActions.applyTarget(
            controller = fake,
            currentStatus = status(Layout.PIP, mapOf(PaneChannel.PANE_1 to SourceCode.HDMI2)),
            targetLayout = Layout.PBP_2_LARGE_LEFT,
            targetPaneSources = mapOf(PaneChannel.PANE_1 to SourceCode.HDMI1, PaneChannel.PANE_2 to SourceCode.DP)
        )
        assertFalse(ok)
        assertEquals(listOf<FakeMonitorController.Call>(FakeMonitorController.Call.SetLayout(Layout.PBP_2_LARGE_LEFT)), fake.calls)
        assertEquals(
            "The layout changed, but the monitor stopped answering afterwards, so the inputs and audio weren't changed. Apply it again once the picture is back.",
            LastControllerError.message
        )
    }

    @Test
    fun testApplyTarget_confirmingController_waitsForTheMonitorBeforeWritingAudioToo() = runTest {
        // A preset with audio but no pane sources: E8 mustn't be written into a monitor still busy.
        var reads = 0
        val calls = mutableListOf<String>()
        val busyAtFirst = object : MonitorController by FakeMonitorController(confirmsWrites = true) {
            override suspend fun getStatus(): MonitorStatus? { calls += "status"; return if (++reads < 2) null else status(Layout.PBP_2_50_50) }
            override suspend fun setAudioSource(audioCode: Int): Boolean { calls += "audio"; return true }
        }
        val ok = MonitorActions.applyTarget(
            controller = busyAtFirst,
            currentStatus = status(Layout.OFF),
            targetLayout = Layout.PBP_2_50_50,
            targetPaneSources = emptyMap(),
            targetAudioSource = 1
        )
        assertTrue(ok)
        assertEquals(listOf("status", "status", "audio"), calls)
    }

    @Test
    fun testApplyTarget_confirmingController_leavesAudioAloneIfTheMonitorNeverAnswers() = runTest {
        val fake = FakeMonitorController(statusToReturn = null, confirmsWrites = true)
        val ok = MonitorActions.applyTarget(
            controller = fake,
            currentStatus = status(Layout.OFF),
            targetLayout = Layout.PBP_2_50_50,
            targetPaneSources = emptyMap(),
            targetAudioSource = 1
        )
        assertFalse(ok)
        assertEquals(listOf<FakeMonitorController.Call>(FakeMonitorController.Call.SetLayout(Layout.PBP_2_50_50)), fake.calls)
    }
}
