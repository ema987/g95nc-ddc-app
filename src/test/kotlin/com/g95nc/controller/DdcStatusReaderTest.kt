package com.g95nc.controller

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DdcStatusReaderTest {

    private val fastConfig = DdcStatusReader.PollingConfig(maxAttempts = 10, pollDelayMs = 10, zeroConfirmations = 2)

    @Test
    fun testSingleSourceMode_resolvesOnceZeroIsConfirmedTwice() = runTest {
        var e2Calls = 0
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> { e2Calls++; 0 }
                "60" -> 0x11 // HDMI1
                "E8" -> 0x01
                else -> null
            }
        }

        assertEquals(2, e2Calls, "should wait for zeroConfirmations before trusting Single Source mode")
        assertEquals(Layout.OFF, status?.layout)
        assertEquals(SourceCode.HDMI1, status?.paneSources?.get(PaneChannel.PANE_1))
        assertEquals(0x11, status?.mainInputSource)
        assertEquals(0x01, status?.audioSource)
    }

    @Test
    fun testSingleSourceMode_transientZeroDoesNotResetOnNonZeroBusyValue() = runTest {
        // First read is a genuine transient busy 0, second read is 0x3900 (also "off"), which
        // must still count towards confirming Single Source rather than being treated as new info.
        var attempt = 0
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> { attempt++; if (attempt == 1) 0 else 0x3900 }
                "60" -> 0x0F // DP
                "E8" -> 0
                else -> null
            }
        }

        assertEquals(Layout.OFF, status?.layout)
        assertEquals(SourceCode.DP, status?.paneSources?.get(PaneChannel.PANE_1))
    }

    @Test
    fun testSingleSourceMode_observed0x3902IsTreatedAsOff() = runTest {
        // Real-hardware off reading (Windows, 2026-11-30): must take the single-source path and
        // read the main input from 0x60, not decode E3 pane sources.
        var e3Reads = 0
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3902
                "E3" -> { e3Reads++; 0x0001 }
                "60" -> 0x0F // DP
                "E8" -> 0
                else -> null
            }
        }

        assertEquals(Layout.OFF, status?.layout)
        assertEquals(mapOf(PaneChannel.PANE_1 to SourceCode.DP), status?.paneSources)
        assertEquals(0x0F, status?.mainInputSource)
        assertEquals(Layout.PBP_2_LARGE_LEFT, status?.rememberedLayout)
        assertEquals(0, e3Reads)
    }

    @Test
    fun testPbp2Way_decodesLeftAndRightPanes() = runTest {
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3901
                "E3" -> 0x0001 // left=HDMI1(0x00), right=HDMI2(0x01)
                "E8" -> 0x02
                else -> null
            }
        }

        assertEquals(Layout.PBP_2_50_50, status?.layout)
        assertEquals(SourceCode.HDMI1, status?.paneSources?.get(PaneChannel.PANE_1))
        assertEquals(SourceCode.HDMI2, status?.paneSources?.get(PaneChannel.PANE_2))
        assertEquals(0, status?.mainInputSource, "mainInputSource is not meaningful in PBP mode")
    }

    @Test
    fun testPbp3Way_mapsRawE2CodesToLayout() = runTest {
        // Real hardware capture (Linux/ddcutil, firmware 1009.2):
        // E2 = 0x3907 (equal 3-way), E3 = 0xC022 (DP | HDMI2 | HDMI3)
        val statusEqual = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3907
                "E3" -> 0xC022
                "E8" -> 0
                else -> null
            }
        }
        assertEquals(Layout.PBP_3_EQUAL, statusEqual?.layout)
        assertEquals(SourceCode.DP, statusEqual?.paneSources?.get(PaneChannel.PANE_1))
        assertEquals(SourceCode.HDMI2, statusEqual?.paneSources?.get(PaneChannel.PANE_2))
        assertEquals(SourceCode.HDMI3, statusEqual?.paneSources?.get(PaneChannel.PANE_3))

        // Real hardware capture reported in PR #11 (Windows/DXVA2, firmware 1009.2):
        // E3 = 0x8602 (HDMI2 | DP | HDMI3)
        val statusLeft = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3909
                "E3" -> 0x8602
                "E8" -> 0
                else -> null
            }
        }
        assertEquals(Layout.PBP_3_50_25_25, statusLeft?.layout)
        assertEquals(SourceCode.HDMI2, statusLeft?.paneSources?.get(PaneChannel.PANE_1))
        assertEquals(SourceCode.DP, statusLeft?.paneSources?.get(PaneChannel.PANE_2))
        assertEquals(SourceCode.HDMI3, statusLeft?.paneSources?.get(PaneChannel.PANE_3))

        // Real hardware capture (Linux/ddcutil, firmware 1009.2):
        // E3 = 0xC020 (DP | HDMI2 | HDMI1)
        val statusMiddle = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x390b
                "E3" -> 0xC020
                "E8" -> 0
                else -> null
            }
        }
        assertEquals(Layout.PBP_3_25_50_25, statusMiddle?.layout)
        assertEquals(SourceCode.DP, statusMiddle?.paneSources?.get(PaneChannel.PANE_1))
        assertEquals(SourceCode.HDMI2, statusMiddle?.paneSources?.get(PaneChannel.PANE_2))
        assertEquals(SourceCode.HDMI1, statusMiddle?.paneSources?.get(PaneChannel.PANE_3))

        val statusRight = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x390d
                "E3" -> 0x8002 // HDMI1 | HDMI1 | HDMI3
                "E8" -> 0
                else -> null
            }
        }
        assertEquals(Layout.PBP_3_25_25_50, statusRight?.layout)
        assertEquals(SourceCode.HDMI1, statusRight?.paneSources?.get(PaneChannel.PANE_1))
        assertEquals(SourceCode.HDMI1, statusRight?.paneSources?.get(PaneChannel.PANE_2))
        assertEquals(SourceCode.HDMI3, statusRight?.paneSources?.get(PaneChannel.PANE_3))

        val statusPip = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x390f
                "E3" -> 0x0100 // left=HDMI2, right=HDMI1
                "E8" -> 0
                else -> null
            }
        }
        assertEquals(Layout.PIP, statusPip?.layout)
    }

    @Test
    fun testPbp3Way_decodesAllSourceCodesInEveryPaneSlot() {
        for (p1 in SourceCode.entries) {
            for (p2 in SourceCode.entries) {
                for (p3 in SourceCode.entries) {
                    val packed = 0x8000 or (p1.e3Code shl 10) or (p2.e3Code shl 5) or p3.e3Code
                    val decoded = DdcStatusReader.panesFromE3(Layout.PBP_3_EQUAL, packed)
                    assertEquals(
                        mapOf(
                            PaneChannel.PANE_1 to p1,
                            PaneChannel.PANE_2 to p2,
                            PaneChannel.PANE_3 to p3
                        ),
                        decoded
                    )
                }
            }
        }
    }

    @Test
    fun testPbp3Way_garbageOrNon3WayE3_retriesUntilValidPackedValue() = runTest {
        val e3Sequence = listOf(0x0001, 0x3907, 0x801F, 0xC022)
        var e3Calls = 0
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3907
                "E3" -> e3Sequence[e3Calls++]
                "E8" -> 0
                else -> null
            }
        }

        assertEquals(4, e3Calls)
        assertEquals(Layout.PBP_3_EQUAL, status?.layout)
        assertEquals(SourceCode.DP, status?.paneSources?.get(PaneChannel.PANE_1))
        assertEquals(SourceCode.HDMI2, status?.paneSources?.get(PaneChannel.PANE_2))
        assertEquals(SourceCode.HDMI3, status?.paneSources?.get(PaneChannel.PANE_3))
    }

    @Test
    fun testPbp3Way_presetMatchesDecodedStatus() = runTest {
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3907
                "E3" -> 0xC022
                "E8" -> 0x00
                else -> null
            }
        }
        val preset = Preset(
            id = "work",
            name = "Work",
            layout = Layout.PBP_3_EQUAL,
            paneSources = mapOf(
                PaneChannel.PANE_1 to SourceCode.DP,
                PaneChannel.PANE_2 to SourceCode.HDMI2,
                PaneChannel.PANE_3 to SourceCode.HDMI3
            ),
            audioSource = 0x00
        )

        assertTrue(status != null && preset.matchesStatus(status))
    }

    @Test
    fun testGarbageE3_retriesUntilPaneCodesAreValid() = runTest {
        var e3Calls = 0
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3901
                "E3" -> {
                    e3Calls++
                    if (e3Calls == 1) 0x3901 // garbage echo of E2, not a valid pane pair
                    else 0x0001
                }
                "E8" -> 0
                else -> null
            }
        }

        assertEquals(2, e3Calls)
        assertEquals(Layout.PBP_2_50_50, status?.layout)
    }

    @Test
    fun testGarbageE2_retriesUntilRecognized() = runTest {
        // attempt 1: unrecognized garbage, attempt 2 & 3: two confirmations of Single Source mode.
        val e2Sequence = listOf(0x1234, 0, 0x3900)
        var e2Calls = 0
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> e2Sequence[e2Calls++]
                "60" -> 0x12 // HDMI2
                "E8" -> 0
                else -> null
            }
        }

        assertEquals(3, e2Calls)
        assertEquals(Layout.OFF, status?.layout)
        assertEquals(SourceCode.HDMI2, status?.paneSources?.get(PaneChannel.PANE_1))
    }

    @Test
    fun testNullE2_givesUpAfterMaxAttempts() = runTest {
        var calls = 0
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            if (vcp == "E2") { calls++; null } else null
        }

        assertNull(status)
        assertEquals(fastConfig.maxAttempts, calls)
    }

    @Test
    fun testAudioSourceReadback_masksOffTheNonZeroHighByte() = runTest {
        // Observed on real hardware: E8's readback carries a non-zero high byte (0x1002) even
        // though the documented value range is a single byte (max 0x02) - only the low byte is
        // the actual "which pane" value.
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3901
                "E3" -> 0x0001
                "E8" -> 0x1002
                else -> null
            }
        }

        assertEquals(0x02, status?.audioSource)
    }

    @Test
    fun testAudioSourceReadback_doesNotTrustASingleUnconfirmedRead() = runTest {
        // Reproduces the real bug: switching the audio pane writes fine, but a single unguarded
        // read right after can still echo the pane that was active *before* the switch - E8 needs
        // the same "don't trust an unconfirmed read" treatment E2/E3 already get. The bus settles
        // on the new value starting with the 2nd read here, so two agreeing reads (2nd and 3rd)
        // is what actually confirms it.
        var e8Calls = 0
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3901
                "E3" -> 0x0001
                "E8" -> { e8Calls++; if (e8Calls == 1) 0x01 else 0x00 }
                else -> null
            }
        }

        assertEquals(3, e8Calls)
        assertEquals(0x00, status?.audioSource)
    }

    @Test
    fun testAudioSourceReadback_keepsPollingUntilTwoReadsAgree() = runTest {
        // The real bug this reproduces: right -> left kept showing right even after the earlier
        // "read twice, trust the second" fix, because the bus was still mid-transition (through an
        // intermediate stale value) on that second read specifically. Needs a third read that
        // actually agrees with the second before it's trustworthy.
        var e8Calls = 0
        val sequence = listOf(0x01, 0x00, 0x00) // right, left, left (confirmed)
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3901
                "E3" -> 0x0001
                "E8" -> { val v = sequence[e8Calls]; e8Calls++; v }
                else -> null
            }
        }

        assertEquals(3, e8Calls)
        assertEquals(0x00, status?.audioSource)
    }

    @Test
    fun testAudioSourceReadback_neverSettling_fallsBackToTheLastReadingInstead() = runTest {
        var e8Calls = 0
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3901
                "E3" -> 0x0001
                "E8" -> { e8Calls++; e8Calls } // never repeats - never "settles"
                else -> null
            }
        }

        assertEquals(3, e8Calls) // 1 initial read + 2 retries (repeat(2)), then gives up
        assertEquals(3, status?.audioSource)
    }

    @Test
    fun testAudioSourceReadback_masksOffTheNonZeroHighByteInSingleSourceModeToo() = runTest {
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0
                "60" -> 0x11
                "E8" -> 0x1001
                else -> null
            }
        }

        assertEquals(0x01, status?.audioSource)
    }

    @Test
    fun testUnknownSourceCodeInSinglePane_yieldsEmptyPaneMap() = runTest {
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3900
                "60" -> 0x99 // not a known SourceCode
                "E8" -> 0
                else -> null
            }
        }

        assertEquals(Layout.OFF, status?.layout)
        assertEquals(emptyMap(), status?.paneSources)
    }

    // --- Decoding against readings from a real G95NC (firmware 1009.2, Windows, 2026-11-30) ---

    @Test
    fun testLayoutFromE2_everyMeasuredOnReading() {
        val measured = mapOf(
            0x3901 to Layout.PBP_2_50_50,
            0x3903 to Layout.PBP_2_LARGE_LEFT,
            0x3905 to Layout.PBP_2_LARGE_RIGHT,
            0x3907 to Layout.PBP_3_EQUAL,
            0x3909 to Layout.PBP_3_50_25_25,
            0x390B to Layout.PBP_3_25_50_25,
            0x390D to Layout.PBP_3_25_25_50,
            0x390F to Layout.PIP
        )
        measured.forEach { (e2, layout) ->
            assertEquals(layout, DdcStatusReader.layoutFromE2(e2), "0x${e2.toString(16)}")
        }
    }

    @Test
    fun testOffReadings_rememberTheLastLayout() {
        val measured = mapOf(
            0x3900 to Layout.PBP_2_50_50,
            0x3902 to Layout.PBP_2_LARGE_LEFT,
            0x3904 to Layout.PBP_2_LARGE_RIGHT,
            0x3906 to Layout.PBP_3_EQUAL,
            0x3908 to Layout.PBP_3_50_25_25,
            0x390E to Layout.PIP
        )
        measured.forEach { (e2, remembered) ->
            assertEquals(true, DdcStatusReader.isSingleSourceE2(e2), "0x${e2.toString(16)}")
            assertEquals(Layout.OFF, DdcStatusReader.layoutFromE2(e2))
            assertEquals(remembered, DdcStatusReader.rememberedLayoutFromE2(e2))
        }
    }

    @Test
    fun testPipSizePositionBits_areIgnoredInEveryLayout() {
        // After setting PiP to top-right + large, these bits stayed set in every layout.
        assertEquals(Layout.PIP, DdcStatusReader.layoutFromE2(0x394F))
        assertEquals(Layout.PIP, DdcStatusReader.layoutFromE2(0x395F))
        assertEquals(Layout.PBP_2_LARGE_LEFT, DdcStatusReader.layoutFromE2(0x3953))
        assertEquals(Layout.PBP_3_EQUAL, DdcStatusReader.layoutFromE2(0x3957))
        assertEquals(true, DdcStatusReader.isSingleSourceE2(0x395E))
        assertEquals(Layout.PIP, DdcStatusReader.rememberedLayoutFromE2(0x395E))
    }

    @Test
    fun testReadStatus_threeWay_reportsAllThreePanes() = runTest {
        // Real reading with 1 = HDMI2, 2 = DP, 3 = HDMI3.
        val status = DdcStatusReader.readStatus(fastConfig) { vcp ->
            when (vcp) {
                "E2" -> 0x3907
                "E3" -> 0x8602
                "E8" -> 0
                else -> null
            }
        }
        assertEquals(Layout.PBP_3_EQUAL, status?.layout)
        assertEquals(
            mapOf(
                PaneChannel.PANE_1 to SourceCode.HDMI2,
                PaneChannel.PANE_2 to SourceCode.DP,
                PaneChannel.PANE_3 to SourceCode.HDMI3
            ),
            status?.paneSources
        )
    }


    @Test
    fun testPanesFromE3_threeWayWithAnUnknownPane3Code_isUnreadable() {
        // 0x03 is no input code, so the read counts as garbage and readStatus retries.
        assertNull(DdcStatusReader.panesFromE3(Layout.PBP_3_EQUAL, 0x8603))
    }

    @Test
    fun testUnreportedPanes_isEmptyForAllLayouts() {
        assertEquals(emptySet(), DdcStatusReader.unreportedPanes(Layout.PBP_3_25_50_25))
        assertEquals(emptySet(), DdcStatusReader.unreportedPanes(Layout.PBP_2_LARGE_LEFT))
        assertEquals(emptySet(), DdcStatusReader.unreportedPanes(Layout.PIP))
        assertEquals(emptySet(), DdcStatusReader.unreportedPanes(Layout.OFF))
    }
}
