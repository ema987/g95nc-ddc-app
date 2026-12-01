package com.g95nc.controller

import com.sun.jna.platform.win32.WinUser.HMONITOR
import com.sun.jna.Pointer
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * With PBP off, Windows can put both of the G95NC's cables on one display, so
 * GetPhysicalMonitorsFromHMONITOR is asked for 2 monitors at once. JNA only accepts a structure
 * array in one contiguous block of memory; separately allocated structures (what the app used to
 * pass) are rejected, which stopped monitor discovery and showed "G95NC not found".
 */
class Win32PhysicalMonitorArrayTest {

    @Test
    fun theArrayIsOneContiguousBlock() {
        val array = Win32Dxva2Controller.physicalMonitorArray(3)
        assertEquals(3, array.size)
        val size = array[0].size()
        for (i in 1 until array.size) {
            assertEquals(Pointer.nativeValue(array[0].pointer) + i * size, Pointer.nativeValue(array[i].pointer))
        }
    }

    @Test
    fun dxva2AcceptsItForTwoMonitors_butRejectsSeparatelyAllocatedStructures() {
        assumeTrue("needs dxva2.dll", Platform.detect() == Platform.WINDOWS)
        // A made-up display handle: JNA checks the array while converting the arguments, before
        // the call, and Windows then just reports failure for the unknown handle.
        val noSuchDisplay = HMONITOR(Pointer.createConstant(0x1234))

        assertFalse(Dxva2.INSTANCE.GetPhysicalMonitorsFromHMONITOR(noSuchDisplay, 2, Win32Dxva2Controller.physicalMonitorArray(2)))

        val separate = Array(2) { Dxva2.PHYSICAL_MONITOR() }
        assertFailsWith<IllegalArgumentException> {
            Dxva2.INSTANCE.GetPhysicalMonitorsFromHMONITOR(noSuchDisplay, 2, separate)
        }
    }
}
