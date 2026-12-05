package com.g95nc.controller

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreLightingTest {
    @Test
    fun decodesLightingSource() {
        assertEquals(LightingSource.OFF, CoreLighting.sourceFrom(0x00))
        assertEquals(LightingSource.MANUAL, CoreLighting.sourceFrom(0x01))
        assertEquals(LightingSource.CORE_SYNC, CoreLighting.sourceFrom(0x03))
        assertEquals(LightingSource.UNKNOWN, CoreLighting.sourceFrom(0x02))
        assertEquals(LightingSource.UNKNOWN, CoreLighting.sourceFrom(null))
    }

    @Test
    fun notApplicableSentinelDecodesToNull() {
        assertNull(CoreLighting.effectFrom(0xFD))
        assertNull(CoreLighting.colourFrom(0xFD))
        assertEquals(LightingEffect.BREATHING, CoreLighting.effectFrom(0x05))
        assertEquals(24, CoreLighting.colourFrom(0x18))
    }

    @Test
    fun paletteIsRowMajorThirteenWide() {
        assertEquals(8, CoreLighting.paletteIndex(0, 8))
        assertEquals(15, CoreLighting.paletteIndex(1, 2))
        assertEquals(24, CoreLighting.paletteIndex(1, 11))
        assertEquals(51, CoreLighting.paletteIndex(3, 12))
    }

    @Test
    fun readsLightingAndBrightness() = runTest {
        val controller = FakeMonitorController(
            rawVcpValues = mapOf("F8" to 0x01, "F9" to 0x02, "FA" to 0x02, "10" to 0x0C)
        )
        val extras = CoreLighting.read(controller)
        assertEquals(12, extras.brightness)
        assertEquals(LightingStatus(LightingSource.MANUAL, LightingEffect.COMET, 2), extras.lighting)
    }

    @Test
    fun unreadableLightingIsNull() = runTest {
        assertNull(CoreLighting.read(FakeMonitorController()).lighting)
    }

    @Test
    fun writesExpectedCodes() = runTest {
        val controller = FakeMonitorController()
        CoreLighting.setOn(controller, false)
        CoreLighting.setEffect(controller, LightingEffect.STATIC)
        CoreLighting.setColour(controller, 24)
        CoreLighting.setBrightness(controller, 80)
        assertEquals(
            listOf<FakeMonitorController.Call>(
                FakeMonitorController.Call.SetRawVcp("F8", 0x00),
                FakeMonitorController.Call.SetRawVcp("F9", 0x03),
                FakeMonitorController.Call.SetRawVcp("FA", 24),
                FakeMonitorController.Call.SetRawVcp("10", 50)
            ),
            controller.calls
        )
    }

    @Test
    fun rejectsColourOutsidePalette() = runTest {
        val result = runCatching { CoreLighting.setColour(FakeMonitorController(), 52) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }
}
