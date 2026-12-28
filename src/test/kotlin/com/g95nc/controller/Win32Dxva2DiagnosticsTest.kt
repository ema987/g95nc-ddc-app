package com.g95nc.controller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Win32Dxva2DiagnosticsTest {

    @Test
    fun formatWin32Error_formatsUnsigned32BitHex() {
        assertEquals("0xC0262589", Win32Dxva2Controller.formatWin32Error(Win32Dxva2Controller.ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_COMMAND))
        assertEquals("0xC0262582", Win32Dxva2Controller.formatWin32Error(Win32Dxva2Controller.ERROR_GRAPHICS_I2C_ERROR_TRANSMITTING_DATA))
        assertEquals("0xC0262585", Win32Dxva2Controller.formatWin32Error(Win32Dxva2Controller.ERROR_GRAPHICS_DDCCI_INVALID_DATA))
    }

    @Test
    fun isTransientReadError_retriesDataGlitchesButNotInvalidCommandOrTransmitFailure() {
        assertTrue(Win32Dxva2Controller.isTransientReadError(Win32Dxva2Controller.ERROR_GRAPHICS_DDCCI_INVALID_DATA))
        assertTrue(Win32Dxva2Controller.isTransientReadError(Win32Dxva2Controller.ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_CHECKSUM))
        assertTrue(Win32Dxva2Controller.isTransientReadError(Win32Dxva2Controller.ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_LENGTH))
        assertTrue(Win32Dxva2Controller.isTransientReadError(Win32Dxva2Controller.ERROR_GRAPHICS_I2C_ERROR_RECEIVING_DATA))

        assertFalse(Win32Dxva2Controller.isTransientReadError(Win32Dxva2Controller.ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_COMMAND))
        assertFalse(Win32Dxva2Controller.isTransientReadError(Win32Dxva2Controller.ERROR_GRAPHICS_I2C_ERROR_TRANSMITTING_DATA))
        assertFalse(Win32Dxva2Controller.isTransientReadError(0))
    }

    @Test
    fun formatDiscoveryFailure_invalidMessageCommand_mentionsDp21AndIntelHdmi() {
        val probes = listOf(
            Win32Dxva2Controller.ProbeOutcome("LGD04D4", 0, 0),
            Win32Dxva2Controller.ProbeOutcome("SAM73D0", 0, Win32Dxva2Controller.ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_COMMAND)
        )
        val msg = Win32Dxva2Controller.formatDiscoveryFailure(probes, everFound = false)
        assertTrue(msg.contains("SAM73D0"))
        assertTrue(msg.contains("0xC0262589"))
        assertTrue(msg.contains("DisplayPort 2.1"))
        assertTrue(msg.contains("Intel"))
    }

    @Test
    fun formatDiscoveryFailure_i2cTransmitError_includesCodeAndMonitorId() {
        val probes = listOf(
            Win32Dxva2Controller.ProbeOutcome("SAM73D3", 0, Win32Dxva2Controller.ERROR_GRAPHICS_I2C_ERROR_TRANSMITTING_DATA)
        )
        val initial = Win32Dxva2Controller.formatDiscoveryFailure(probes, everFound = false)
        assertTrue(initial.contains("SAM73D3"))
        assertTrue(initial.contains("0xC0262582"))

        val midSession = Win32Dxva2Controller.formatDiscoveryFailure(probes, everFound = true)
        assertTrue(midSession.contains("SAM73D3"))
        assertTrue(midSession.contains("0xC0262582"))
        assertTrue(midSession.contains("switching"))
    }

    @Test
    fun formatDiscoveryFailure_noSamsungMonitor_usesGenericNotFoundMessage() {
        val probes = listOf(
            Win32Dxva2Controller.ProbeOutcome("LGD04D4", 0, 0)
        )
        val msg = Win32Dxva2Controller.formatDiscoveryFailure(probes, everFound = false)
        assertTrue(msg.contains("G95NC not found"))
    }
}
