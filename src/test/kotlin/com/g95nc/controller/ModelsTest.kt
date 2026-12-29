package com.g95nc.controller

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class ModelsTest {

    @Test
    fun testLayoutFromCode() {
        val layout = Layout.fromCode(0x08)
        assertEquals(Layout.PBP_3_25_50_25, layout)
    }

    @Test
    fun testSourceCodeFromE3() {
        val src = SourceCode.fromE3Code(0x10)
        assertEquals(SourceCode.DP, src)
    }

    @Test
    fun layoutHoverTextShowsWidthsAndForumRatios() {
        assertEquals("7680 px — 32:9", Layout.OFF.hoverText)
        assertEquals("3840 + 3840 px — 16:9 + 16:9", Layout.PBP_2_50_50.hoverText)
        assertEquals("5120 + 2560 px — 21:9 + 11:9", Layout.PBP_2_LARGE_LEFT.hoverText)
        assertEquals("2560 + 2560 + 2560 px — 11:9 + 11:9 + 11:9", Layout.PBP_3_EQUAL.hoverText)
        assertEquals("1920 + 3840 + 1920 px — 8:9 + 16:9 + 8:9", Layout.PBP_3_25_50_25.hoverText)
        assertEquals("7680 px — 32:9 + sub picture", Layout.PIP.hoverText)
    }

    // Presets store the layout by name, so names older versions wrote must keep loading.

    @Test
    fun layoutNamesSavedByOlderVersions_loadAsTheMeasuredLayouts() {
        // "PBP_2_LARGE_LEFT" (code 0x02) and "PBP_2_21_9_LEFT" (0x04) both mean Large-1 / Small-2
        // on the real monitor.
        val oldNames = listOf("PBP_2_LARGE_LEFT", "PBP_2_21_9_LEFT", "PBP_2_UNEVEN", "PBP_3_SQUARE_CENTER", "PBP_2_LAST")
        assertEquals(
            listOf(Layout.PBP_2_LARGE_LEFT, Layout.PBP_2_LARGE_LEFT, Layout.PBP_2_LARGE_RIGHT, Layout.PBP_3_EQUAL, Layout.PBP_2_LAST),
            oldNames.map { Json.decodeFromString(Layout.serializer(), "\"$it\"") }
        )
    }

    @Test
    fun layoutsAreSavedUnderNamesOlderVersionsCanRead() {
        assertEquals(
            listOf("\"PBP_2_LARGE_LEFT\"", "\"PBP_2_UNEVEN\"", "\"PBP_3_SQUARE_CENTER\"", "\"PBP_2_LAST\""),
            listOf(Layout.PBP_2_LARGE_LEFT, Layout.PBP_2_LARGE_RIGHT, Layout.PBP_3_EQUAL, Layout.PBP_2_LAST)
                .map { Json.encodeToString(Layout.serializer(), it) }
        )
    }
}
