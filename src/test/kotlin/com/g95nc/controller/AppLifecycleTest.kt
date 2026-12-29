package com.g95nc.controller

import kotlin.test.Test
import kotlin.test.assertEquals

class AppLifecycleTest {

    @Test
    fun secondLaunch_inTheBackground_staysQuietWithoutAsking() {
        var asked = false
        assertEquals(SecondLaunch.STAY_QUIET, secondLaunch(background = true) { asked = true; true })
        assertEquals(false, asked)
    }

    @Test
    fun secondLaunch_showsTheRunningInstancesDashboard() {
        assertEquals(SecondLaunch.SHOWN_BY_RUNNING_INSTANCE, secondLaunch(background = false) { true })
    }

    @Test
    fun secondLaunch_saysAlreadyRunningWhenTheRunningInstanceCantBeReached() {
        assertEquals(SecondLaunch.SAY_ALREADY_RUNNING, secondLaunch(background = false) { false })
    }

    @Test
    fun closingTheDashboard_withCloseToTray_hidesIt() {
        assertEquals(DashboardClose.HIDE, dashboardCloseAction(closeToTray = true, changeInProgress = true))
    }

    @Test
    fun closingTheDashboard_withoutCloseToTray_quits() {
        assertEquals(DashboardClose.QUIT, dashboardCloseAction(closeToTray = false, changeInProgress = false))
    }

    @Test
    fun closingTheDashboard_withoutCloseToTray_duringAChange_quitsOnceItEnds() {
        assertEquals(DashboardClose.HIDE_THEN_QUIT_WHEN_IDLE, dashboardCloseAction(closeToTray = false, changeInProgress = true))
    }
}
