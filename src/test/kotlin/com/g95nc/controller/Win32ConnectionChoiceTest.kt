package com.g95nc.controller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The pure monitor-choosing rule of [Win32Dxva2Controller]; doesn't touch dxva2.dll. */
class Win32ConnectionChoiceTest {

    @Test
    fun prefersTheMoreReliableG95ncConnection() {
        // Real hardware: the G95NC shows up once per cable, and one answered less reliably.
        assertEquals(1, Win32Dxva2Controller.chooseConnection(listOf("SAM747C" to 2, "SAM73D4" to 3)))
    }

    @Test
    fun tiesGoToTheFirstListed() {
        assertEquals(0, Win32Dxva2Controller.chooseConnection(listOf("SAM747C" to 3, "SAM73D4" to 3)))
    }

    @Test
    fun neverPicksANonSamsungMonitor_evenIfItAnswers() {
        assertEquals(1, Win32Dxva2Controller.chooseConnection(listOf("DEL4321" to 3, "SAM73D4" to 1)))
        assertNull(Win32Dxva2Controller.chooseConnection(listOf("DEL4321" to 3)))
    }

    @Test
    fun neverFallsBackToTheFirstMonitor() {
        assertNull(Win32Dxva2Controller.chooseConnection(listOf("SAM747C" to 0, null to 0)))
        assertNull(Win32Dxva2Controller.chooseConnection(emptyList()))
    }

    @Test
    fun anUnidentifiedMonitorCanStillBeChosenIfItAnswersLikeAG95nc() {
        assertEquals(0, Win32Dxva2Controller.chooseConnection(listOf(null to 3)))
    }

    @Test
    fun aLowercaseSamsungIdCounts() {
        assertEquals(0, Win32Dxva2Controller.chooseConnection(listOf("sam73d4" to 2)))
    }
}
