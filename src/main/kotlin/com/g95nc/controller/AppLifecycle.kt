package com.g95nc.controller

/** What a launch does when another instance already holds the single-instance lock. */
internal enum class SecondLaunch {
    /** A login autostart (`--background`): nothing to show. */
    STAY_QUIET,

    /** The running instance was asked to show its dashboard. */
    SHOWN_BY_RUNNING_INSTANCE,

    /** It couldn't be reached (e.g. an older version without the socket): say it's already running. */
    SAY_ALREADY_RUNNING
}

internal fun secondLaunch(background: Boolean, requestShow: () -> Boolean): SecondLaunch = when {
    background -> SecondLaunch.STAY_QUIET
    requestShow() -> SecondLaunch.SHOWN_BY_RUNNING_INSTANCE
    else -> SecondLaunch.SAY_ALREADY_RUNNING
}

/** What closing the dashboard does, under Settings > "Close to system tray". */
internal enum class DashboardClose { HIDE, QUIT, HIDE_THEN_QUIT_WHEN_IDLE }

/**
 * With close to tray off, closing quits - but not in the middle of a monitor change or while the
 * safety countdown runs: quitting would cancel them, so a multi-step change could stop halfway and
 * the failsafe revert would never run. Then the window hides and the app quits once they finish.
 */
internal fun dashboardCloseAction(closeToTray: Boolean, changeInProgress: Boolean): DashboardClose = when {
    closeToTray -> DashboardClose.HIDE
    changeInProgress -> DashboardClose.HIDE_THEN_QUIT_WHEN_IDLE
    else -> DashboardClose.QUIT
}
