package com.g95nc.controller

import kotlin.test.Test
import kotlin.test.assertEquals

/** The plain-text helpers behind the dashboard's status line and the debug panel. */
class UiTextTest {

    private fun status(layout: Layout?, remembered: Layout? = null) = MonitorStatus(
        layout = layout, layoutStatusRaw = 0, paneSources = emptyMap(), audioSource = 0,
        mainInputSource = 0, rememberedLayout = remembered
    )

    @Test
    fun describeE2_on() {
        assertEquals("on: Large-1 / Small-2", describeE2(0x3903))
    }

    @Test
    fun describeE2_offWithPipBits() {
        // Real reading: off, remembering PiP, after PiP was set to large and top-right.
        assertEquals("off, remembers PiP, PiP bits 0x50", describeE2(0x395E))
    }

    @Test
    fun describeE2_notAStatus() {
        assertEquals("not a layout status", describeE2(0x1234))
    }

    @Test
    fun statusLayoutText_offRememberingALayout() {
        assertEquals("Off (remembers Large-1 / Small-2)", statusLayoutText(status(Layout.OFF, Layout.PBP_2_LARGE_LEFT)))
    }

    @Test
    fun statusLayoutText_offWithNothingRemembered() {
        assertEquals("Off", statusLayoutText(status(Layout.OFF)))
    }

    @Test
    fun statusLayoutText_unknownLayout() {
        assertEquals("Unknown layout", statusLayoutText(status(null)))
    }

    @Test
    fun statusLayoutText_pip() {
        assertEquals("PiP", statusLayoutText(status(Layout.PIP)))
    }

    @Test
    fun statusLayoutText_pbpLayout() {
        assertEquals("3-way · Equal split 1-2-3", statusLayoutText(status(Layout.PBP_3_EQUAL)))
    }
}
