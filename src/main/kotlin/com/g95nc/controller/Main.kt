package com.g95nc.controller

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.system.exitProcess

private val singleInstanceLock = SingleInstanceLock(
    java.io.File(System.getProperty("user.home"), ".config/g95nc-controller/app.lock")
)
private val instanceSocket = InstanceSocket(
    java.io.File(singleInstanceLock.lockFilePath.parentFile, "app.sock").toPath()
)
private val crashLogger = CrashLogger(
    java.io.File(singleInstanceLock.lockFilePath.parentFile, "crash.log")
)

// Bumped (on the UI thread) each time something outside the app asks to see the dashboard: a
// second launch via [instanceSocket], or macOS reopening the app. See runMainApplication().
private var outsideShowRequests by mutableStateOf(0)

/** Listens for those requests from right after the lock is taken, so a launch that comes in while
 * the UI is still starting isn't told "Already running". */
private fun listenForShowRequests() {
    val request = { javax.swing.SwingUtilities.invokeLater { outsideShowRequests++ } }
    instanceSocket.listen { request() }?.let { listening ->
        Runtime.getRuntime().addShutdownHook(Thread { listening.close() })
    }
    // macOS normally doesn't start a second process at all: opening the app again sends the
    // running one a "reopen" event instead.
    try {
        val desktop = java.awt.Desktop.getDesktop()
        if (desktop.isSupported(java.awt.Desktop.Action.APP_EVENT_REOPENED)) {
            desktop.addAppEventListener(java.awt.desktop.AppReopenedListener { request() })
        }
    } catch (e: Exception) {
        // Best effort.
    }
}

/** Windows only lets the foreground process hand focus to another one. The launch the user just
 * clicked is in the foreground, so it lets the running instance - that process only, by the ID it
 * recorded - raise its dashboard (otherwise it can open behind other windows, with only a flashing
 * taskbar button). With no recorded ID, nothing is granted. */
private fun allowRunningInstanceToComeForward() {
    if (Platform.detect() != Platform.WINDOWS) return
    val pid = singleInstanceLock.lockHolderPid() ?: return
    try {
        User32Ext.INSTANCE.AllowSetForegroundWindow(pid.toInt())
    } catch (e: Throwable) {
        // Best effort.
    }
}

// Set by the tray / menu bar menu's "About" item - the only way to reach it on every OS, since the
// app has no macOS app menu (it runs as a menu-bar-only accessory app there, see main()).
private var showAboutDialog by mutableStateOf(false)
// Bumped on every About click, like the dashboard/settings request counters in
// runMainApplication(), so clicking About again brings an already-open About window forward.
private var aboutRequests by mutableStateOf(0)

private fun openAbout() {
    showAboutDialog = true
    aboutRequests++
}

/** Caps a desired window height to the actual screen so it's never taller than the viewport on a
 * small display; anything beyond that is still reachable via the window's scrollable content. */
private fun capToScreenHeight(desired: Dp): Dp {
    val usableScreenHeight = try {
        java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds.height.dp
    } catch (e: Exception) {
        return desired
    }
    return minOf(desired, usableScreenHeight - 40.dp)
}

/** A height that comfortably fits the dashboard's content (diagram + layout picker + a couple of
 * presets) without the large empty margin a fixed tall default leaves once the diagram is small.
 * Anything beyond this (many presets, the rename/save-preset fields) is still reachable via the
 * existing scrollable content area. Audio source selection lives on the pane cells themselves
 * now, not a separate section, so this doesn't need to budget extra height for it. */
private fun preferredDashboardHeight(): Dp = capToScreenHeight(700.dp)

/** A height that comfortably fits the Settings content (path field(s) + appearance + safety
 * countdown checkbox + macOS's start-at-login checkbox + collapsed debug toggle + Save button -
 * ~496dp of content on macOS, the tallest case) with a little breathing room below
 * the Save button - tuned by hand against the actual UI, not measured at runtime (an
 * intrinsic-measurement-based auto-size was tried and worked on the dev machine but not on
 * another, so this is a plain constant instead). Bump this if Settings grows a new field/section;
 * anything beyond it is still reachable via the window's scrollable content. */
private fun preferredSettingsHeight(): Dp = capToScreenHeight(610.dp)

/** macOS draws each window's title bar chrome itself, entirely outside Compose - without this
 * hint it just follows the OS's own current appearance regardless of what [AppTheme] resolved to,
 * which reads as broken the moment the two disagree (Dark/Light forced explicitly, or Follow
 * System resolving differently than whatever the OS's setting is when the window happens to
 * open). `ComposeWindow` is a `JFrame` under the hood, so this is the same Swing/AWT client
 * property JetBrains' own IDEs use for the same purpose. */
@Composable
private fun WindowScope.syncTitleBarAppearance(isDark: Boolean) {
    if (Platform.detect() != Platform.MAC) return
    SideEffect {
        (window as? javax.swing.JFrame)?.rootPane?.putClientProperty(
            "apple.awt.windowAppearance",
            if (isDark) "NSAppearanceNameDarkAqua" else "NSAppearanceNameAqua"
        )
    }
}

/** On macOS the app is a menu-bar-only "accessory" app (no Dock icon, see main()), so it isn't the
 * active app when one of its windows opens from the menu bar - without this, the window can open
 * behind whatever app is in front. Harmless elsewhere. Runs when the window opens, and again each
 * time [requests] changes - so asking for an already-open window brings it forward too.
 *
 * Activating the app is asynchronous, and when it lands macOS raises the app's main window (e.g.
 * the dashboard) - so raising this window right away would get covered again. If the app isn't
 * active yet, wait for macOS to report it raised (or give up after a second), then raise this one. */
@Composable
private fun WindowScope.bringToFrontOnOpen(requests: Int = 0) {
    LaunchedEffect(requests) {
        try {
            val desktop = java.awt.Desktop.getDesktop()
            val appIsActive = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow != null
            if (!appIsActive && desktop.isSupported(java.awt.Desktop.Action.APP_REQUEST_FOREGROUND)) {
                val raised = CompletableDeferred<Unit>()
                val listener = object : java.awt.desktop.AppForegroundListener {
                    override fun appRaisedToForeground(e: java.awt.desktop.AppForegroundEvent) { raised.complete(Unit) }
                    override fun appMovedToBackground(e: java.awt.desktop.AppForegroundEvent) {}
                }
                val canListen = desktop.isSupported(java.awt.Desktop.Action.APP_EVENT_FOREGROUND)
                if (canListen) desktop.addAppEventListener(listener)
                try {
                    desktop.requestForeground(true)
                    if (canListen) withTimeoutOrNull(1000) { raised.await() }
                } finally {
                    if (canListen) desktop.removeAppEventListener(listener)
                }
            }
        } catch (e: Exception) {
            // Best effort - toFront() below still covers most cases.
        }
        window.toFront()
        window.requestFocus()
    }
}

/**
 * Re-lays out the window when the display under it changes mode. The G95NC changes resolution
 * with every PBP layout and Windows then re-detects the displays; seen on real hardware
 * (2026-11-30), the window kept its size but its contents stayed cut off until it was resized by
 * hand. Nudging the size by a pixel and back forces a fresh layout.
 *
 * Done when AWT reports a new display configuration on the same display (dragging the window to
 * another monitor is left to Windows' own DPI handling), and after a layout change the app sees -
 * several times, since Windows can finish its mode change after E2 already reports the new
 * layout. The first status load, and a reload after the status was briefly unknown, aren't changes.
 *
 * Windows only: the problem was only seen there, and Linux/macOS stay as they were until tested.
 */
@Composable
private fun WindowScope.relayoutOnDisplayChange(layout: Layout?) {
    if (Platform.detect() != Platform.WINDOWS) return // constant for the whole run
    val awtWindow = window
    DisposableEffect(awtWindow) {
        var displayId = awtWindow.graphicsConfiguration?.device?.iDstring
        val listener = java.beans.PropertyChangeListener {
            val now = awtWindow.graphicsConfiguration?.device?.iDstring
            if (now != null && now == displayId) nudgeWindowSize(awtWindow)
            displayId = now
        }
        awtWindow.addPropertyChangeListener("graphicsConfiguration", listener)
        onDispose { awtWindow.removePropertyChangeListener("graphicsConfiguration", listener) }
    }
    var lastKnownLayout by remember { mutableStateOf<Layout?>(null) }
    LaunchedEffect(layout) {
        if (layout == null) return@LaunchedEffect
        val previous = lastKnownLayout
        lastKnownLayout = layout
        if (previous == null || previous == layout) return@LaunchedEffect
        for (waitMs in listOf(0L, 1_500L, 3_000L)) {
            delay(waitMs)
            nudgeWindowSize(awtWindow)
        }
    }
}

private fun nudgeWindowSize(window: java.awt.Window) {
    javax.swing.SwingUtilities.invokeLater {
        if (!window.isDisplayable || (window as? java.awt.Frame)?.extendedState == java.awt.Frame.MAXIMIZED_BOTH) {
            window.validate()
            window.repaint()
            return@invokeLater
        }
        val size = window.size
        window.setSize(size.width, size.height + 1)
        window.setSize(size.width, size.height)
    }
}

/** Command-line flag to start in the tray without opening the dashboard - used by Linux autostart
 * (start-on-login.sh), so logging in doesn't pop a window up. */
private const val BACKGROUND_FLAG = "--background"

fun main(args: Array<String>) {
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
        crashLogger.record(thread.name, throwable)
        System.err.println("Uncaught exception on thread ${thread.name}:")
        throwable.printStackTrace()
    }
    try {
        runMain(args)
    } catch (t: Throwable) {
        val savedTo = crashLogger.record(Thread.currentThread().name, t)
        System.err.println("Fatal error in ${AppInfo.NAME}:")
        t.printStackTrace()
        try {
            val detail = t.message?.takeIf { it.isNotBlank() } ?: t::class.simpleName ?: "Unknown error"
            val logHint = savedTo?.let { "\n\nCrash details saved to:\n${it.absolutePath}" } ?: ""
            javax.swing.JOptionPane.showMessageDialog(
                null,
                "${AppInfo.NAME} encountered an unexpected error:\n$detail$logHint",
                "${AppInfo.NAME} Error",
                javax.swing.JOptionPane.ERROR_MESSAGE
            )
        } catch (_: Throwable) {
            // Headless or AWT unavailable - crash.log and stderr already captured it.
        }
        exitProcess(1)
    }
}

private fun runMain(args: Array<String>) {
    // Must be set (and the Dock icon applied) before any AWT/Swing/Compose window is created -
    // macOS otherwise shows the JVM's main class name ("MainKt") and the default Java icon for a
    // plain, unpackaged java process.
    System.setProperty("apple.awt.application.name", AppInfo.NAME)
    // macOS: run as a menu-bar-only accessory app (LSUIElement) - no Dock icon or Cmd+Tab entry,
    // since the menu bar icon already gives access to everything, About and Quit included.
    if (Platform.detect() == Platform.MAC) {
        System.setProperty("apple.awt.UIElement", "true")
        System.setProperty("apple.awt.enableTemplateImages", "true")
    }
    applyRuntimeDockIcon()

    // Two instances polling the same ddcutil/betterdisplaycli channel contend with each other
    // and produce the exact DDC/IPC timeouts this app exists to avoid - so only one may run.
    if (!singleInstanceLock.acquire()) {
        val outcome = secondLaunch(background = BACKGROUND_FLAG in args) {
            allowRunningInstanceToComeForward()
            instanceSocket.requestShow()
        }
        // AWT (and on macOS AppKit) may already be running, so end the process explicitly.
        if (outcome != SecondLaunch.SAY_ALREADY_RUNNING) exitProcess(0)
        singleWindowApplication(
            title = AppInfo.NAME,
            icon = AppIconPainter,
            state = WindowState(width = 420.dp, height = 220.dp),
            resizable = false
        ) {
            AppTheme(themeMode = ConfigManager.config.themeMode) { isDark ->
                syncTitleBarAppearance(isDark)
                bringToFrontOnOpen()
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("Already Running", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "${AppInfo.NAME} is already running. Check your menu bar / system tray.",
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(20.dp))
                        Button(onClick = {
                            window.dispatchEvent(java.awt.event.WindowEvent(window, java.awt.event.WindowEvent.WINDOW_CLOSING))
                        }) {
                            Text("OK")
                        }
                    }
                }
            }
        }
        return
    }
    listenForShowRequests()

    application {
        runMainApplication(startInBackground = BACKGROUND_FLAG in args)
    }
}

@Composable
private fun AboutDialog(onDismiss: () -> Unit, themeMode: ThemeMode, requests: Int) {
    val scope = rememberCoroutineScope()
    var isChecking by remember { mutableStateOf(false) }
    var checkResult by remember { mutableStateOf<UpdateCheckResult?>(null) }

    fun runCheck() {
        scope.launch {
            isChecking = true
            checkResult = UpdateChecker.checkForUpdate()
            isChecking = false
        }
    }

    Window(
        onCloseRequest = onDismiss,
        title = "About ${AppInfo.NAME}",
        icon = AppIconPainter,
        state = rememberWindowState(width = 360.dp, height = 340.dp),
        resizable = false
    ) {
        AppTheme(themeMode = themeMode) { isDark ->
            syncTitleBarAppearance(isDark)
            bringToFrontOnOpen(requests)
            Surface(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Image(painter = AppIconPainter, contentDescription = null, modifier = Modifier.size(68.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(AppInfo.NAME, style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Version ${AppInfo.VERSION}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 68.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            when {
                                isChecking -> {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Text("Checking for updates...", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                checkResult == null -> {
                                    TextButton(onClick = ::runCheck) {
                                        Text("Check for Updates")
                                    }
                                }
                                checkResult is UpdateCheckResult.UpToDate -> {
                                    Text(
                                        "You're up to date.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = AppColors.signalActive
                                    )
                                }
                                checkResult is UpdateCheckResult.UpdateAvailable -> {
                                    val release = (checkResult as UpdateCheckResult.UpdateAvailable).release
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            "Update available: v${release.version}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        TextButton(onClick = { UpdateChecker.openReleasePage(release.url) }) {
                                            Text("Open Release Page")
                                        }
                                    }
                                }
                                checkResult is UpdateCheckResult.DevBuild -> {
                                    val release = (checkResult as UpdateCheckResult.DevBuild).latestRelease
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            "Latest release: v${release.version}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        TextButton(onClick = { UpdateChecker.openReleasePage(release.url) }) {
                                            Text("Open Release Page")
                                        }
                                    }
                                }
                                checkResult is UpdateCheckResult.Error -> {
                                    val msg = (checkResult as UpdateCheckResult.Error).message
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            "Update check failed: $msg",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                            textAlign = TextAlign.Center
                                        )
                                        TextButton(onClick = ::runCheck) {
                                            Text("Retry")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Button(onClick = onDismiss) {
                        Text("OK")
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigWarningDialog(message: String, onDismiss: () -> Unit, themeMode: ThemeMode) {
    Window(
        onCloseRequest = onDismiss,
        title = "Configuration Warning",
        icon = AppIconPainter,
        state = rememberWindowState(width = 420.dp, height = 240.dp),
        resizable = false
    ) {
        AppTheme(themeMode = themeMode) { isDark ->
            syncTitleBarAppearance(isDark)
            bringToFrontOnOpen()
            Surface(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Configuration Warning", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(12.dp))
                    Text(message, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(20.dp))
                    Button(onClick = onDismiss) {
                        Text("OK")
                    }
                }
            }
        }
    }
}

@Composable
private fun FirmwareNoticeDialog(onDismiss: () -> Unit, themeMode: ThemeMode) {
    Window(
        onCloseRequest = onDismiss,
        title = "Monitor Firmware Requirement",
        icon = AppIconPainter,
        state = rememberWindowState(width = 460.dp, height = 280.dp),
        resizable = false
    ) {
        AppTheme(themeMode = themeMode) { isDark ->
            syncTitleBarAppearance(isDark)
            bringToFrontOnOpen()
            Surface(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Firmware 1009.2 Required", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "This app relies on vendor-specific DDC/CI commands that require Samsung Odyssey G95NC firmware 1009.2 (M-C9557GGPA-1009.2).\n\n" +
                            "Earlier versions (1007.0, 1008.2) do not support PBP/PIP or per-pane source switching. You can check your version in the monitor's OSD under Support → Information.",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(onClick = onDismiss) {
                        Text("Got it")
                    }
                }
            }
        }
    }
}

@Composable
private fun ApplicationScope.runMainApplication(startInBackground: Boolean = false) {
    val macLoginItem = remember { if (Platform.detect() == Platform.MAC) MacLoginItem() else null }
    // If start-at-login is on but the app was moved since, point it at the new location.
    LaunchedEffect(macLoginItem) {
        try {
            macLoginItem?.refresh()
        } catch (e: Exception) {
            // Best effort - the Settings toggle surfaces real write failures.
        }
    }
    var isSettingsOpen by remember { mutableStateOf(false) }
    var isDashboardOpen by remember { mutableStateOf(!startInBackground) }
    // Set when the dashboard was closed (close to tray off) during a change or the safety
    // countdown: the app quits once both are over (see dashboardCloseAction), unless the user
    // reopens the dashboard or turns close-to-tray back on in the meantime.
    var quitWhenIdle by remember { mutableStateOf(false) }
    // Bumped on every request to show a window, even one that's already open (where flipping
    // isXOpen to true changes nothing) - bringToFrontOnOpen() keys on these to bring it forward.
    var dashboardRequests by remember { mutableStateOf(0) }
    var settingsRequests by remember { mutableStateOf(0) }
    fun openDashboard() { quitWhenIdle = false; isDashboardOpen = true; dashboardRequests++ }
    fun openSettings() { isSettingsOpen = true; settingsRequests++ }

    // Opening the app again while it runs shows the dashboard instead of "Already running" (see
    // listenForShowRequests). Requests that arrived while the UI was starting are served here too.
    LaunchedEffect(outsideShowRequests) {
        if (outsideShowRequests > 0) openDashboard()
    }

    val config = ConfigManager.config
    var controller by remember { mutableStateOf(MonitorController.create(config)) }
    var isToolAvailable by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf<MonitorStatus?>(null) }
    var pendingChange by remember { mutableStateOf<PendingChange?>(null) }
    var recoveryExhausted by remember { mutableStateOf(false) }
    // True while a monitor action is in flight. The dashboard stays showing the last known
    // status during this (instead of blanking to a full-page spinner) and disables its controls.
    var isBusy by remember { mutableStateOf(false) }
    // A write that reported failure even though a subsequent status read still succeeded (so
    // recoveryExhausted never fires) would otherwise be completely silent - see Dashboard's banner.
    var actionFailureMessage by remember { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()
    val trayState = rememberTrayState()

    LaunchedEffect(quitWhenIdle, isBusy, pendingChange) {
        if (quitWhenIdle && !isBusy && pendingChange == null) exitApplication()
    }

    // The failure banner stays until it's closed or the next action starts: the reasons can be long
    // (e.g. what to do in the monitor's menu), and a banner that vanished after 6s couldn't be read
    // or copied in time.
    suspend fun runBusy(block: suspend () -> Unit) {
        actionFailureMessage = null
        isBusy = true
        try {
            block()
        } finally {
            isBusy = false
        }
    }

    LaunchedEffect(controller) {
        isToolAvailable = controller.isToolAvailable()
        if (!isToolAvailable) {
            isSettingsOpen = true // Force onboarding
        }
    }


    // Failsafe Timer Loop
    LaunchedEffect(pendingChange) {
        if (pendingChange != null && pendingChange!!.countdown > 0) {
            delay(1000)
            pendingChange = pendingChange!!.copy(countdown = pendingChange!!.countdown - 1)
        } else if (pendingChange != null && pendingChange!!.countdown == 0) {
            // Auto revert!
            val change = pendingChange!!
            
            // LAUNCH IN SCOPE SO IT SURVIVES PENDINGCHANGE=NULL
            scope.launch {
                val currentStatus = status
                pendingChange = null

                runBusy {
                    // Audio is deliberately left out here - it no longer goes through this
                    // pendingChange/Safe Mode machinery at all (see onExecuteAudioAction), so
                    // reverting a layout/source change must not also stomp on an audio switch the
                    // user made in the meantime, which previously-recorded previousStatus knows
                    // nothing about.
                    val succeeded = MonitorActions.applyTarget(
                        controller = controller,
                        currentStatus = currentStatus,
                        targetLayout = change.previousStatus.layout,
                        targetPaneSources = change.previousStatus.paneSources
                    )
                    if (!succeeded) {
                        actionFailureMessage = LastControllerError.message ?: "reverting to the previous layout may not have applied."
                    }

                    status = controller.getStatus()
                }
            }
        }
    }

    // Recovery Polling: if status is null (e.g. after a failed DDC read during a monitor reboot)
    // we poll to recover the connection, but give up after a bounded number of attempts instead
    // of retrying forever - the user can still hit Refresh manually (see onRefresh below).
    LaunchedEffect(status, isDashboardOpen, isToolAvailable) {
        if (isDashboardOpen && isToolAvailable && status == null && pendingChange == null) {
            recoveryExhausted = false
            val recovered = RecoveryPoller.pollUntilRecovered { controller.getStatus() }
            if (recovered != null) {
                status = recovered
            } else {
                recoveryExhausted = true
            }
        }
    }

    val applyPreset: (Preset) -> Unit = { preset ->
        if (!isBusy) {
            scope.launch {
                val currentStatus = status
                runBusy {
                    val applied = MonitorActions.applyTarget(
                        controller = controller,
                        currentStatus = currentStatus,
                        targetLayout = preset.layout,
                        targetPaneSources = preset.paneSources,
                        targetAudioSource = preset.audioSource
                    )
                    // Read before getStatus(), which clears it.
                    val failureReason = if (applied) null else LastControllerError.message

                    val newStatus = controller.getStatus()
                    status = newStatus

                    // Applying from the tray has no window open to show the result in,
                    // so confirm it via a system notification instead - the same
                    // matchesStatus() check that drives the "Active" badge decides
                    // whether the readback actually landed on the target.
                    trayState.sendNotification(
                        if (newStatus != null && preset.matchesStatus(newStatus)) {
                            Notification(AppInfo.NAME, "Applied preset \"${preset.name}\"", Notification.Type.Info)
                        } else {
                            Notification(
                                AppInfo.NAME,
                                "Couldn't confirm preset \"${preset.name}\" was applied" + (failureReason?.let { ": $it" } ?: ""),
                                Notification.Type.Warning
                            )
                        }
                    )

                    if (currentStatus != null && ConfigManager.config.enableSafetyCountdown) {
                        pendingChange = PendingChange(currentStatus, 10)
                    }
                }
            }
        }
    }

    var systemIsDark by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        SystemTheme.observeTrayDark { systemIsDark = it }
    }

    var availableUpdate by remember { mutableStateOf<ReleaseInfo?>(null) }
    LaunchedEffect(Unit) {
        if (config.checkUpdatesAtLaunch) {
            val result = UpdateChecker.checkForUpdate()
            if (result is UpdateCheckResult.UpdateAvailable &&
                result.release.version != config.dismissedUpdateVersion
            ) {
                availableUpdate = result.release
            }
        }
    }

    if (Platform.detect() == Platform.LINUX) {
        LinuxTray(
            isDark = systemIsDark,
            onDashboardOpenChange = { if (it) openDashboard() else isDashboardOpen = false },
            onSettingsOpenChange = { if (it) openSettings() else isSettingsOpen = false },
            presets = config.presets,
            isBusy = isBusy,
            onApplyPreset = applyPreset,
            onAboutClick = { openAbout() },
            onQuit = ::exitApplication
        )
    } else {
        val trayIcon = remember(systemIsDark) { trayIconPainter(isDark = systemIsDark) }
        Tray(
            icon = trayIcon,
            state = trayState,
            onAction = { openDashboard() },
            menu = {
                Item("Open Dashboard", onClick = { openDashboard() })
                Item("Settings", onClick = { openSettings() })
                Separator()
                // Presets
                config.presets.forEach { preset ->
                    Item("Preset: ${preset.name}", onClick = { applyPreset(preset) })
                }
                Separator()
                Item("About", onClick = { openAbout() })
                Item("Quit", onClick = ::exitApplication)
            }
        )
    }

    if (isDashboardOpen) {
        val dashboardWindowState = rememberWindowState(
            size = DpSize(
                config.dashboardWindowWidth?.dp ?: 680.dp,
                config.dashboardWindowHeight?.dp ?: preferredDashboardHeight()
            ),
            position = if (config.dashboardWindowX != null && config.dashboardWindowY != null) {
                WindowPosition.Absolute(config.dashboardWindowX.dp, config.dashboardWindowY.dp)
            } else {
                WindowPosition.PlatformDefault
            }
        )

        // Debounced rather than saved only on close - the app can also quit from the tray while
        // this window is still open, which wouldn't otherwise get a chance to persist a resize.
        LaunchedEffect(dashboardWindowState.size, dashboardWindowState.position) {
            delay(500)
            val pos = dashboardWindowState.position
            if (pos is WindowPosition.Absolute) {
                ConfigManager.updateConfig(
                    ConfigManager.config.copy(
                        dashboardWindowWidth = dashboardWindowState.size.width.value,
                        dashboardWindowHeight = dashboardWindowState.size.height.value,
                        dashboardWindowX = pos.x.value,
                        dashboardWindowY = pos.y.value
                    )
                )
            }
        }

        Window(
            // Settings > "Close to system tray" ("Close to menu bar" on macOS).
            onCloseRequest = {
                when (dashboardCloseAction(ConfigManager.config.closeToTray, isBusy || pendingChange != null)) {
                    DashboardClose.HIDE -> isDashboardOpen = false
                    DashboardClose.QUIT -> exitApplication()
                    DashboardClose.HIDE_THEN_QUIT_WHEN_IDLE -> {
                        isDashboardOpen = false
                        quitWhenIdle = true
                    }
                }
            },
            title = AppInfo.NAME,
            icon = AppIconPainter,
            state = dashboardWindowState
        ) {
            AppTheme(themeMode = config.themeMode) { isDark ->
                syncTitleBarAppearance(isDark)
                bringToFrontOnOpen(dashboardRequests)
                relayoutOnDisplayChange(status?.layout)
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (!isToolAvailable) {
                        OnboardingWizard(
                            onOpenSettings = { openSettings() },
                            onCheckAgain = {
                                scope.launch {
                                    isToolAvailable = controller.isToolAvailable()
                                }
                            }
                        )
                    } else {
                        Dashboard(
                            status = status,
                            controller = controller,
                            pendingChange = pendingChange,
                            recoveryExhausted = recoveryExhausted,
                            isBusy = isBusy,
                            config = config,
                            onConfigChange = { ConfigManager.updateConfig(it) },
                            onSettingsClick = { openSettings() },
                            onConfirmChange = { pendingChange = null },
                            availableUpdate = availableUpdate,
                            onDismissUpdate = {
                                val dismissedVersion = availableUpdate?.version
                                availableUpdate = null
                                if (dismissedVersion != null) {
                                    ConfigManager.updateConfig(config.copy(dismissedUpdateVersion = dismissedVersion))
                                }
                            },
                            onRevertChange = {
                                val change = pendingChange
                                if (change != null && !isBusy) {
                                    scope.launch {
                                        val currentStatus = status
                                        pendingChange = null

                                        runBusy {
                                            // See the auto-revert effect above - audio is
                                            // intentionally excluded from what gets reverted here.
                                            val succeeded = MonitorActions.applyTarget(
                                                controller = controller,
                                                currentStatus = currentStatus,
                                                targetLayout = change.previousStatus.layout,
                                                targetPaneSources = change.previousStatus.paneSources
                                            )
                                            if (!succeeded) {
                                                actionFailureMessage = LastControllerError.message ?: "reverting to the previous layout may not have applied."
                                            }

                                            status = controller.getStatus()
                                        }
                                    }
                                }
                            },
                            onExecuteAction = { safeMode, action ->
                                if (!isBusy) {
                                    scope.launch {
                                        val currentStatus = status
                                        runBusy {
                                            val succeeded = action(currentStatus)
                                            // Read before getStatus(), which clears it.
                                            val failureReason = if (succeeded) null else LastControllerError.message
                                            status = controller.getStatus()
                                            if (succeeded) {
                                                if (currentStatus != null && safeMode) {
                                                    pendingChange = PendingChange(currentStatus, 15)
                                                }
                                            } else {
                                                actionFailureMessage = failureReason ?: "the change may not have applied."
                                            }
                                        }
                                    }
                                }
                            },
                            actionFailureMessage = actionFailureMessage,
                            onDismissActionFailure = { actionFailureMessage = null },
                            onRefresh = {
                                if (!isBusy) {
                                    scope.launch {
                                        runBusy {
                                            recoveryExhausted = false
                                            val result = controller.getStatus()
                                            status = result
                                            if (result == null) {
                                                recoveryExhausted = true
                                            }
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (isSettingsOpen) {
        Window(
            onCloseRequest = { isSettingsOpen = false },
            title = "Settings & Tools",
            icon = AppIconPainter,
            state = rememberWindowState(width = 500.dp, height = preferredSettingsHeight())
        ) {
            AppTheme(themeMode = config.themeMode) { isDark ->
                syncTitleBarAppearance(isDark)
                bringToFrontOnOpen(settingsRequests)
                relayoutOnDisplayChange(status?.layout)
                Surface(modifier = Modifier.fillMaxSize()) {
                    SettingsModal(
                        config = config,
                        onSave = { newConfig ->
                            ConfigManager.updateConfig(newConfig)
                            if (newConfig.closeToTray) quitWhenIdle = false
                            controller = MonitorController.create(newConfig)
                            isSettingsOpen = false
                        },
                        controller = controller,
                        loginItem = macLoginItem
                    )
                }
            }
        }
    }

    if (showAboutDialog) {
        AboutDialog(onDismiss = { showAboutDialog = false }, themeMode = config.themeMode, requests = aboutRequests)
    }

    ConfigManager.loadWarning?.let { warning ->
        ConfigWarningDialog(
            message = warning,
            onDismiss = { ConfigManager.dismissLoadWarning() },
            themeMode = config.themeMode
        )
    }

    if (!config.hasSeenFirmwareNotice && ConfigManager.loadWarning == null) {
        FirmwareNoticeDialog(
            onDismiss = { ConfigManager.updateConfig(config.copy(hasSeenFirmwareNotice = true)) },
            themeMode = config.themeMode
        )
    }
}
