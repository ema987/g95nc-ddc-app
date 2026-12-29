package com.g95nc.controller

import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BetterDisplayCliControllerTest {

    private val identifiersOutput = """
        {
          "UUID" : "AAA",
          "name" : "Some Other Monitor",
          "tagID" : "1"
        },{
          "UUID" : "BBB",
          "name" : "Odyssey G95NC",
          "tagID" : "6"
        },{
          "UUID" : "CCC",
          "name" : "Odyssey G95NC",
          "tagID" : "7"
        }
    """.trimIndent()

    @Test
    fun testTagDiscovery_skipsNonRespondingTagAndSelectsFirstWorkingG95NCTag() = runTest {
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> identifiersOutput
                cmd.contains("--tagID=6") -> "Failed. Request timed out."
                cmd.contains("--tagID=7") -> "0x3900"
                else -> ""
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        val result = controller.setMainSource(SourceCode.HDMI1)

        assertTrue(result)
        val setCmd = runner.invocations.first { it.contains("set") }
        assertTrue(setCmd.contains("--tagID=7"), "should have selected the tag that actually answers ddcAlt queries")
    }

    @Test
    fun testTagDiscovery_isCachedAcrossCalls() = runTest {
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> identifiersOutput
                cmd.contains("--tagID=6") -> "0x3900"
                else -> ""
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        controller.setMainSource(SourceCode.HDMI1)
        controller.setMainSource(SourceCode.HDMI2)

        assertEquals(1, runner.countInvocationsContaining("--identifiers"))
    }

    @Test
    fun testGetVcpValue_retriesOnceAfterTimeoutError() = runTest {
        // e2Calls tracks every "tagID=6, vcp=0xE2" query: #1 is the tag-discovery probe, #2 is
        // the first real status read (simulated timeout), #3+ are the retried/confirmed reads.
        var e2Calls = 0
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> identifiersOutput
                cmd.contains("--tagID=6") && cmd.any { it == "--vcp=0xE2" } -> {
                    e2Calls++
                    if (e2Calls == 2) "Failed. Request timed out. BetterDisplay might not be running." else "0x3900"
                }
                cmd.contains("--tagID=6") && cmd.any { it == "--vcp=0x60" } -> "0x0f" // DP
                cmd.contains("--tagID=6") && cmd.any { it == "--vcp=0xE8" } -> "0x00"
                else -> ""
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        val status = controller.getStatus()

        assertTrue(e2Calls >= 3, "expected discovery + a failed read + a retried read")
        assertEquals(Layout.OFF, status?.layout)
        assertEquals(SourceCode.DP, status?.paneSources?.get(PaneChannel.PANE_1))
    }

    @Test
    fun testUpdatePath_clearsCachedTag() = runTest {
        var identifierCalls = 0
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> { identifierCalls++; identifiersOutput }
                cmd.contains("--tagID=6") -> "0x3900"
                else -> ""
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        controller.setMainSource(SourceCode.HDMI1)
        controller.updatePath("/opt/homebrew/bin/betterdisplaycli")
        controller.setMainSource(SourceCode.HDMI1)

        assertEquals(2, identifierCalls, "changing the executable path should force re-discovery of the tag")
    }

    @Test
    fun testSetAudioSource_retriesTheWriteIfTheMonitorDidNotApplyItYet() = runTest {
        // Reproduces a real observed bug: a "successful" set command doesn't mean the monitor
        // actually applied it - this monitor sometimes needs the write itself retried, not just
        // the read. Here the monitor only "accepts" the write on the 2nd attempt.
        var setCalls = 0
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> identifiersOutput
                cmd.contains("--tagID=6") && cmd.any { it == "--vcp=0xE2" } -> "0x3900"
                cmd.contains("set") && cmd.any { it == "--vcp=0xE8" } -> { setCalls++; "" }
                cmd.contains("--tagID=6") && cmd.any { it == "--vcp=0xE8" } ->
                    if (setCalls >= 2) "0x01" else "0x00"
                else -> ""
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        val result = controller.setAudioSource(1)

        assertTrue(result)
        assertEquals(2, setCalls)
    }

    @Test
    fun testSetAudioSource_givesUpAfterThreeFailedAttempts() = runTest {
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> identifiersOutput
                cmd.contains("--tagID=6") && cmd.any { it == "--vcp=0xE2" } -> "0x3900"
                cmd.contains("set") && cmd.any { it == "--vcp=0xE8" } -> ""
                cmd.contains("--tagID=6") && cmd.any { it == "--vcp=0xE8" } -> "0x00" // never matches target 1
                else -> ""
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        val result = controller.setAudioSource(1)

        assertFalse(result)
    }

    @Test
    fun testNoDebugLogFileIsWrittenDuringOperation() = runTest {
        val debugLog = File("cli_debug.log")
        val existedBefore = debugLog.exists()
        val sizeBefore = if (existedBefore) debugLog.length() else 0L

        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> identifiersOutput
                cmd.contains("--tagID=6") -> "0x3900"
                else -> ""
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)
        controller.setMainSource(SourceCode.HDMI1)
        controller.getStatus()

        if (existedBefore) {
            assertEquals(sizeBefore, debugLog.length(), "cli_debug.log must not grow during normal operation")
        } else {
            assertFalse(debugLog.exists(), "cli_debug.log should not be created by normal operation")
        }
    }

    @Test
    fun testIsToolAvailable_falseWhenCommandThrows() = runTest {
        val runner = FakeCommandRunner { throw RuntimeException("command not found") }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        assertEquals(false, controller.isToolAvailable())
    }

    @Test
    fun testIsToolAvailable_recordsTheRealErrorWhenCommandThrows() = runTest {
        LastControllerError.clear()
        val runner = FakeCommandRunner { throw RuntimeException("command not found") }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        controller.isToolAvailable()

        assertEquals("command not found", LastControllerError.message)
    }

    @Test
    fun testGetRawVcp_returnsTheRawValueForAnyCode() = runTest {
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> identifiersOutput
                cmd.contains("--vcp=0xE2") -> "0x39"
                cmd.contains("--vcp=0xED") -> "0x2a"
                else -> ""
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        assertEquals(0x2a, controller.getRawVcp("ED"))
    }

    @Test
    fun testSetLayout_fromOff_writesTheLayoutThenTurnsOn() = runTest {
        // Off, remembering Large-1 / Small-2: the layout write only changes what it remembers.
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> identifiersOutput
                cmd.contains("get") && cmd.contains("--vcp=0xE2") -> "0x3902"
                else -> ""
            }
        }
        assertTrue(BetterDisplayCliController("betterdisplaycli", runner).setLayout(Layout.PBP_2_50_50))
        assertEquals(
            listOf("--value=0x03", "--value=0x01"),
            runner.invocations.filter { it.contains("set") && it.contains("--vcp=0xE2") }.map { it.last() }
        )
    }

    @Test
    fun testSetLayout_clearsCachedTagSoNewTagIdIsDiscoveredAfterModeSwitch() = runTest {
        var switched = false
        val newIdentifiersOutput = """
            {
              "UUID" : "DDD",
              "name" : "Odyssey G95NC",
              "tagID" : "100"
            }
        """.trimIndent()
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> if (switched) newIdentifiersOutput else identifiersOutput
                cmd.contains("set") && cmd.contains("--vcp=0xE2") -> { switched = true; "" }
                !switched && cmd.contains("--tagID=6") && cmd.contains("--vcp=0xE2") -> "0x3901"
                switched && cmd.contains("--tagID=100") && cmd.contains("--vcp=0xE2") -> "0x3905"
                switched && cmd.contains("--tagID=100") && cmd.contains("--vcp=0xE3") -> "0x0110"
                switched && cmd.contains("--tagID=100") && cmd.contains("--vcp=0xE8") -> "0x01"
                else -> "Failed."
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        assertTrue(controller.setLayout(Layout.PBP_2_LARGE_RIGHT))
        val status = controller.getStatus()

        assertEquals(Layout.PBP_2_LARGE_RIGHT, status?.layout)
        assertEquals(2, runner.countInvocationsContaining("--identifiers"))
    }

    @Test
    fun testGetVcpValue_refreshesStaleTagIdWhenMonitorReEnumeratesExternally() = runTest {
        var tagChanged = false
        val newIdentifiersOutput = """
            {
              "UUID" : "DDD",
              "name" : "Odyssey G95NC",
              "tagID" : "100"
            }
        """.trimIndent()
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> if (tagChanged) newIdentifiersOutput else identifiersOutput
                !tagChanged && cmd.contains("--tagID=6") && cmd.contains("--vcp=0xE2") -> "0x3901"
                tagChanged && cmd.contains("--tagID=100") && cmd.contains("--vcp=0xE2") -> "0x3905"
                tagChanged && cmd.contains("--tagID=100") && cmd.contains("--vcp=0xE3") -> "0x0110"
                tagChanged && cmd.contains("--tagID=100") && cmd.contains("--vcp=0xE8") -> "0x01"
                else -> "Failed."
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        // Prime cachedTagId = "6"
        assertEquals(0x3901, controller.getRawVcp("E2"))

        // Simulate external layout change (monitor OSD) assigning new tagID=100
        tagChanged = true
        val status = controller.getStatus()

        assertEquals(Layout.PBP_2_LARGE_RIGHT, status?.layout)
        assertEquals(2, runner.countInvocationsContaining("--identifiers"))
    }

    @Test
    fun testSetVcpValue_refreshesStaleTagIdOnCliFailure() = runTest {
        var tagChanged = false
        val newIdentifiersOutput = """
            {
              "UUID" : "DDD",
              "name" : "Odyssey G95NC",
              "tagID" : "100"
            }
        """.trimIndent()
        val runner = FakeCommandRunner { cmd ->
            when {
                cmd.contains("--identifiers") -> if (tagChanged) newIdentifiersOutput else identifiersOutput
                !tagChanged && cmd.contains("--tagID=6") && cmd.contains("get") -> "0x3901"
                tagChanged && cmd.contains("--tagID=100") && cmd.contains("get") -> "0x3905"
                tagChanged && cmd.contains("--tagID=100") && cmd.contains("set") -> ""
                else -> "Failed."
            }
        }
        val controller = BetterDisplayCliController("betterdisplaycli", runner)

        assertEquals(0x3901, controller.getRawVcp("E2"))
        tagChanged = true

        assertTrue(controller.setMainSource(SourceCode.HDMI1))
        assertTrue(runner.invocations.any { it.contains("set") && it.contains("--tagID=100") })
    }
}
