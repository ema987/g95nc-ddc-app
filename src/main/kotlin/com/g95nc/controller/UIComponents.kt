package com.g95nc.controller

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.UUID

/** Hover tooltip for an icon-only control - these have a contentDescription for accessibility,
 * but nothing visible on hover otherwise, which makes them hard to discover on first use. Also
 * used for the layout picker's pane widths/ratios. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IconTooltip(text: String, content: @Composable () -> Unit) {
    TooltipArea(
        tooltip = {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant,
                shadowElevation = 4.dp,
                modifier = Modifier.padding(4.dp)
            ) {
                Text(
                    text,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall
                )
            }
        },
        content = content
    )
}

private val LIGHTING_VCP_LABELS = mapOf(
    CoreLighting.SOURCE_VCP to "Lighting source",
    CoreLighting.EFFECT_VCP to "Lighting effect",
    CoreLighting.COLOUR_VCP to "Lighting colour"
)

/** Every VCP code this app knows about, read-only, for the Settings debug panel: the four it
 * uses, then every vendor-range code a real G95NC answered in a full E0-FF scan (2026-11-30).
 * Apart from the lighting codes, their meanings are unknown (see INVESTIGATIONS.md). */
private val DEBUG_VCP_CODES = listOf(
    "E2" to "Layout", "E3" to "Pane sources", "E8" to "Audio source", "60" to "Main input"
) + listOf(
    "E0", "E1", "E4", "E5", "E6", "E9", "EB", "EC", "ED", "EE", "EF",
    "F1", "F2", "F5", "F7", "F8", "F9", "FA", "FC", "FD", "FE"
).map { it to (LIGHTING_VCP_LABELS[it] ?: "Unknown") }

/** The dashboard's one-line description of what the monitor is showing. */
internal fun statusLayoutText(status: MonitorStatus): String = when (val layout = status.layout) {
    null -> "Unknown layout"
    Layout.OFF -> status.rememberedLayout?.let { "Off (remembers ${it.description})" } ?: "Off"
    Layout.PIP -> "PiP"
    else -> "${layout.group.title} · ${layout.description}"
}

/** Layout picker entries, in the monitor menu's order and wording, grouped (2-way / 3-way), with
 * each layout's pane widths and aspect ratios on hover. Shared by the dashboard and the preset
 * editor. */
@Composable
internal fun LayoutMenuItems(onPick: (Layout) -> Unit) {
    val groups = Layout.choices.groupBy { it.group }
    groups.entries.forEachIndexed { groupIndex, (group, layouts) ->
        if (groupIndex > 0) HorizontalDivider()
        if (layouts.size > 1) {
            Text(
                group.title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 2.dp)
            )
        }
        layouts.forEach { layout ->
            IconTooltip(layout.hoverText) {
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LayoutGlyph(layout)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(layout.description)
                        }
                    },
                    onClick = { onPick(layout) },
                    modifier = Modifier.testTag("layoutOption_${layout.name}")
                )
            }
        }
    }
}

/** Human-readable meaning of an E2 readback, for the debug panel. */
internal fun describeE2(e2: Int): String {
    val status = DdcStatusReader.decodeE2(e2) ?: return "not a layout status"
    val layout = Layout.fromStatusIndex(status.layoutIndex)?.description ?: "layout #${status.layoutIndex}"
    val pip = if (status.pipBits != 0) ", PiP bits 0x" + status.pipBits.toString(16).uppercase() else ""
    return (if (status.on) "on: $layout" else "off, remembers $layout") + pip
}

/**
 * Collapsed-by-default raw VCP register dump - not meant to be prominent for the end user, just
 * a low-visibility aid for development/troubleshooting (the same kind of raw query that made
 * diagnosing the audio-switching issues documented in the README possible). Read-only, so there's
 * no risk in leaving it available - it never writes to the monitor.
 */
@Composable
private fun DebugInfoSection(controller: MonitorController) {
    var expanded by remember { mutableStateOf(false) }
    var rawValues by remember { mutableStateOf<Map<String, Int?>?>(null) }
    var isReading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("debugInfoToggle")) {
        Text(if (expanded) "Hide Debug Info" else "Show Debug Info", style = MaterialTheme.typography.labelSmall)
    }

    if (expanded) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = !isReading,
                onClick = {
                    scope.launch {
                        isReading = true
                        rawValues = DEBUG_VCP_CODES.associate { (code, _) -> code to controller.getRawVcp(code) }
                        isReading = false
                    }
                },
                modifier = Modifier.testTag("readRawVcpButton")
            ) {
                Text("Read Raw VCP Registers")
            }
            if (isReading) {
                Spacer(modifier = Modifier.width(8.dp))
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        }
        rawValues?.let { values ->
            val lines = DEBUG_VCP_CODES.map { (code, label) ->
                val value = values[code]
                val hex = value?.let { "0x" + it.toString(16).uppercase().padStart(4, '0') } ?: "read failed"
                val decoded = if (code == "E2" && value != null) "  (${describeE2(value)})" else ""
                "$code ($label): $hex$decoded"
            }
            val clipboard = LocalClipboardManager.current
            Spacer(modifier = Modifier.height(4.dp))
            TextButton(
                onClick = { clipboard.setText(AnnotatedString(lines.joinToString("\n"))) },
                modifier = Modifier.testTag("copyRawVcpButton")
            ) {
                Text("Copy", style = MaterialTheme.typography.labelSmall)
            }
            // Selectable as well, so a few lines can be picked out instead of copying them all.
            SelectionContainer {
                Column(modifier = Modifier.testTag("debugRawVcpValues")) {
                    lines.forEach { Text(it, style = MonoTextStyle) }
                }
            }
        }
    }
}

@Composable
fun Dashboard(
    status: MonitorStatus?,
    controller: MonitorController,
    pendingChange: PendingChange?,
    recoveryExhausted: Boolean,
    isBusy: Boolean,
    config: AppConfig,
    onConfigChange: (AppConfig) -> Unit,
    onSettingsClick: () -> Unit,
    onConfirmChange: () -> Unit,
    onRevertChange: () -> Unit,
    onExecuteAction: (Boolean, suspend (MonitorStatus?) -> Boolean) -> Unit,
    onRefresh: () -> Unit,
    actionFailureMessage: String? = null,
    onDismissActionFailure: () -> Unit = {},
    availableUpdate: ReleaseInfo? = null,
    onOpenReleasePage: (String) -> Unit = { UpdateChecker.openReleasePage(it) },
    onDismissUpdate: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    var isSavingPreset by remember { mutableStateOf(false) }
    var newPresetName by remember { mutableStateOf("") }
    var isCreatingPreset by remember { mutableStateOf(false) }
    var editingPreset by remember { mutableStateOf<Preset?>(null) }
    var presetPendingDelete by remember { mutableStateOf<Preset?>(null) }
    // Single source of truth is the config passed in from above - no separate local copy that
    // can drift from what's actually persisted (and what the Settings modal shows).
    val safeMode = config.enableSafetyCountdown

    Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("G95NC", style = MaterialTheme.typography.titleLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = safeMode,
                    onCheckedChange = { onConfigChange(config.copy(enableSafetyCountdown = it)) }
                )
                Text("Safe Mode", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.width(8.dp))
                IconTooltip("Refresh") {
                    IconButton(onClick = onRefresh, enabled = !isBusy) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
                IconTooltip("Settings") {
                    IconButton(onClick = onSettingsClick) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                }
            }
        }

        if (isBusy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        } else {
            Spacer(modifier = Modifier.height(12.dp))
        }

        if (pendingChange != null) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Keep these display settings?\nReverting in ${pendingChange.countdown}s...",
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Row {
                        OutlinedButton(onClick = onRevertChange) {
                            Text("Revert")
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(onClick = onConfirmChange) {
                            Text("Confirm")
                        }
                    }
                }
            }
        }

        // A transient notice for a write that reported failure even though a subsequent status
        // read still succeeded (so the "recovery exhausted" screen below never shows) - without
        // this, that kind of failure was completely silent. Stays until closed or the next action
        // (see runBusy in Main.kt); the text is selectable so it can be copied.
        if (actionFailureMessage != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("actionFailureBanner")
            ) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SelectionContainer(modifier = Modifier.weight(1f)) {
                        Text(
                            "That last action may not have applied: $actionFailureMessage",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    IconButton(onClick = onDismissActionFailure) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Dismiss",
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        }

        if (availableUpdate != null) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("updateAvailableBanner")
            ) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 8.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Update available: v${availableUpdate.version}",
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { onOpenReleasePage(availableUpdate.url) }) {
                        Text("Download")
                    }
                    IconButton(onClick = onDismissUpdate) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Dismiss update",
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }

        // status == null gets a fixed-height centered box (not scrollable content) so the loading/
        // give-up message actually centers in the window instead of wrapping to the top of an
        // unbounded-height scrollable area.
        if (status == null) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (recoveryExhausted) {
                        Text(
                            "Couldn't reach the monitor after several attempts.",
                            color = MaterialTheme.colorScheme.error
                        )
                        LastControllerError.message?.let { reason ->
                            Spacer(modifier = Modifier.height(4.dp))
                            SelectionContainer {
                                Text(
                                    reason,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            // A layout switch can leave the display black until the graphics link
                            // is reset - seen on real hardware, independent of this app.
                            if (Platform.detect() == Platform.WINDOWS) {
                                "If the screen went black after a layout change, press Win + Ctrl + Shift + B (resets the graphics driver) or turn the monitor off and on, then Try Again."
                            } else {
                                "If the screen went black after a layout change, turn the monitor off and on, then Try Again."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "Ensure your G95NC is running firmware 1009.2 (M-C9557GGPA-1009.2); earlier versions do not support PBP DDC/CI commands.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(onClick = onRefresh) {
                            Text("Try Again")
                        }
                    } else {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("Loading status or waiting for the monitor to respond...")
                    }
                }
            }
        } else {
            Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Spacer(modifier = Modifier.height(20.dp))

                // The picture of how the screen is currently split - the anchor of the dashboard,
                // read before any of the text controls below it. Kept compact (not full-width) and
                // clickable per pane, so it doubles as the source picker instead of a separate list.
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    LayoutDiagram(
                        status = status,
                        controller = controller,
                        isBusy = isBusy,
                        onExecuteAction = { action -> onExecuteAction(safeMode, action) },
                        onExecuteAudioAction = { action -> onExecuteAction(false, action) },
                        modifier = Modifier.fillMaxWidth(0.9f)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    statusLayoutText(status),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(20.dp))
                Text("Change layout", style = MaterialTheme.typography.labelLarge)
                Spacer(modifier = Modifier.height(4.dp))
                var expandedLayout by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { expandedLayout = true }, enabled = !isBusy) {
                        LayoutGlyph(status.layout ?: Layout.OFF)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(status.layout?.description ?: "Select Layout")
                    }
                    DropdownMenu(expanded = expandedLayout, onDismissRequest = { expandedLayout = false }) {
                        LayoutMenuItems { layout ->
                            expandedLayout = false
                            onExecuteAction(safeMode) { _ ->
                                controller.setLayout(layout)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(28.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                // Presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Presets", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { isCreatingPreset = true }, enabled = !isBusy) {
                            Text("New Preset")
                        }
                        Button(onClick = { isSavingPreset = true }, enabled = !isBusy) {
                            Text("Save Current as Preset")
                        }
                    }
                }

                if (isSavingPreset) {
                    Row(modifier = Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newPresetName,
                            onValueChange = { newPresetName = it },
                            label = { Text("Preset Name") },
                            modifier = Modifier.weight(1f).testTag("newPresetNameField")
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(onClick = {
                            if (newPresetName.isNotBlank() && status.layout != null) {
                                val newPreset = Preset(
                                    id = UUID.randomUUID().toString(),
                                    name = newPresetName,
                                    layout = status.layout,
                                    paneSources = status.paneSources, // Needs accurate pane sources
                                    audioSource = status.audioSource
                                )
                                onConfigChange(config.copy(presets = config.presets + newPreset))
                            }
                            isSavingPreset = false
                            newPresetName = ""
                        }) {
                            Text("Save")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                if (config.presets.isEmpty()) {
                    Text(
                        "No presets yet - save your current layout above to create one.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(modifier = Modifier.fillMaxWidth()) {
                    config.presets.forEachIndexed { index, preset ->
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    IconTooltip("Move up") {
                                        IconButton(
                                            onClick = { onConfigChange(config.copy(presets = config.presets.movedUp(preset.id))) },
                                            enabled = !isBusy && index > 0,
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move preset up", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    IconTooltip("Move down") {
                                        IconButton(
                                            onClick = { onConfigChange(config.copy(presets = config.presets.movedDown(preset.id))) },
                                            enabled = !isBusy && index < config.presets.lastIndex,
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move preset down", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Column(modifier = Modifier.padding(end = 8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(preset.name, style = MaterialTheme.typography.bodyLarge)
                                        if (preset.matchesStatus(status)) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Surface(
                                                color = MaterialTheme.colorScheme.primary,
                                                shape = MaterialTheme.shapes.small
                                            ) {
                                                Text(
                                                    "Active",
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimary
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        preset.layout.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                PresetThumbnail(preset, modifier = Modifier.width(96.dp))
                                Spacer(modifier = Modifier.weight(1f))
                                IconTooltip("Edit preset") {
                                    IconButton(
                                        onClick = { editingPreset = preset },
                                        enabled = !isBusy
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = "Edit preset")
                                    }
                                }
                                IconTooltip("Delete preset") {
                                    IconButton(
                                        onClick = { presetPendingDelete = preset },
                                        enabled = !isBusy
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete preset")
                                    }
                                }
                                Button(
                                    onClick = {
                                        onExecuteAction(safeMode) { currentStatus ->
                                            MonitorActions.applyTarget(
                                                controller = controller,
                                                currentStatus = currentStatus,
                                                targetLayout = preset.layout,
                                                targetPaneSources = preset.paneSources,
                                                targetAudioSource = preset.audioSource
                                            )
                                        }
                                    },
                                    enabled = !isBusy
                                ) {
                                    Text("Apply")
                                }
                            }
                            val slots = paneSlotsFor(preset.layout)
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                slots.forEach { (channel, label) ->
                                    SourceChip(label, preset.paneSources[channel])
                                }
                                if (slots.size > 1) {
                                    slots.firstOrNull { it.first.channel == preset.audioSource }?.let { (_, label) ->
                                        AudioChip(label)
                                    }
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }

                Spacer(modifier = Modifier.height(28.dp))
                MonitorExtrasSection(controller = controller, isBusy = isBusy, refreshKey = status)
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    presetPendingDelete?.let { preset ->
        AlertDialog(
            onDismissRequest = { presetPendingDelete = null },
            title = { Text("Delete preset?") },
            text = { Text("\"${preset.name}\" will be removed. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    onConfigChange(config.copy(presets = config.presets.withoutPreset(preset.id)))
                    presetPendingDelete = null
                }) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { presetPendingDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (isCreatingPreset || editingPreset != null) {
        PresetEditorDialog(
            initialPreset = editingPreset,
            onDismiss = {
                isCreatingPreset = false
                editingPreset = null
            },
            onSave = { saved ->
                val updatedPresets = if (editingPreset != null) {
                    config.presets.updated(saved)
                } else {
                    config.presets + saved
                }
                onConfigChange(config.copy(presets = updatedPresets))
                isCreatingPreset = false
                editingPreset = null
            }
        )
    }
}

@Composable
internal fun PresetEditorDialog(
    initialPreset: Preset?,
    onDismiss: () -> Unit,
    onSave: (Preset) -> Unit
) {
    var name by remember(initialPreset) { mutableStateOf(initialPreset?.name ?: "") }
    var selectedLayout by remember(initialPreset) { mutableStateOf(initialPreset?.layout ?: Layout.PBP_2_50_50) }
    var paneSources by remember(initialPreset) {
        mutableStateOf(
            initialPreset?.paneSources ?: mapOf(
                PaneChannel.PANE_1 to SourceCode.DP,
                PaneChannel.PANE_2 to SourceCode.HDMI1,
                PaneChannel.PANE_3 to SourceCode.HDMI2
            )
        )
    }
    var audioSource by remember(initialPreset) { mutableStateOf(initialPreset?.audioSource) }
    var layoutExpanded by remember { mutableStateOf(false) }
    var audioExpanded by remember { mutableStateOf(false) }
    var expandedSourceChannel by remember { mutableStateOf<PaneChannel?>(null) }

    val slots = paneSlotsFor(selectedLayout)
    val previewPreset = Preset(
        id = initialPreset?.id ?: "preview",
        name = name.ifBlank { "Preview" },
        layout = selectedLayout,
        paneSources = slots.associate { (ch, _) -> ch to (paneSources[ch] ?: SourceCode.DP) },
        audioSource = audioSource?.takeIf { code -> slots.size > 1 && slots.any { it.first.channel == code } }
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialPreset == null) "New Preset" else "Edit Preset") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Preset Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("presetEditorNameField")
                )

                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("Layout", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Box {
                        OutlinedButton(
                            onClick = { layoutExpanded = true },
                            modifier = Modifier.fillMaxWidth().testTag("presetEditorLayoutButton")
                        ) {
                            Text(selectedLayout.description, maxLines = 1)
                        }
                        DropdownMenu(expanded = layoutExpanded, onDismissRequest = { layoutExpanded = false }) {
                            LayoutMenuItems { layout ->
                                selectedLayout = layout
                                layoutExpanded = false
                            }
                        }
                    }
                }

                slots.forEach { (channel, label) ->
                    val currentSource = paneSources[channel] ?: SourceCode.DP
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                        Box {
                            OutlinedButton(
                                onClick = { expandedSourceChannel = channel },
                                modifier = Modifier.testTag("presetEditorSource_${channel.name}")
                            ) {
                                Text(currentSource.description)
                            }
                            DropdownMenu(
                                expanded = expandedSourceChannel == channel,
                                onDismissRequest = { expandedSourceChannel = null }
                            ) {
                                SourceCode.entries.forEach { source ->
                                    DropdownMenuItem(
                                        text = { Text(source.description) },
                                        onClick = {
                                            paneSources = paneSources + (channel to source)
                                            expandedSourceChannel = null
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                if (slots.size > 1) {
                    val currentAudioLabel = slots.firstOrNull { it.first.channel == previewPreset.audioSource }?.second
                        ?: "Don't change"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Audio", style = MaterialTheme.typography.bodyMedium)
                        Box {
                            OutlinedButton(
                                onClick = { audioExpanded = true },
                                modifier = Modifier.testTag("presetEditorAudioButton")
                            ) {
                                Text(currentAudioLabel)
                            }
                            DropdownMenu(expanded = audioExpanded, onDismissRequest = { audioExpanded = false }) {
                                DropdownMenuItem(
                                    text = { Text("Don't change") },
                                    onClick = {
                                        audioSource = null
                                        audioExpanded = false
                                    }
                                )
                                slots.forEach { (channel, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        modifier = Modifier.testTag("presetEditorAudioOption_${channel.name}"),
                                        onClick = {
                                            audioSource = channel.channel
                                            audioExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "Preview",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LayoutDiagramPreview(previewPreset, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = {
                    val trimmed = name.trim()
                    val result = Preset(
                        id = initialPreset?.id ?: UUID.randomUUID().toString(),
                        name = trimmed,
                        layout = selectedLayout,
                        paneSources = previewPreset.paneSources,
                        audioSource = previewPreset.audioSource
                    )
                    onSave(result)
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun OnboardingWizard(
    onOpenSettings: () -> Unit,
    onCheckAgain: () -> Unit,
    platform: Platform = Platform.detect()
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Required Tools Not Found", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.error)
        Spacer(modifier = Modifier.height(16.dp))

        when (platform) {
            Platform.MAC -> {
                Text("This app requires 'betterdisplaycli' on macOS.")
                Text("You can install it via Homebrew: 'brew install betterdisplaycli' or configure its path if already installed.")
            }
            Platform.LINUX -> {
                Text("This app requires 'ddcutil' on Linux.")
                Text("Please install it via your package manager (e.g. 'sudo apt install ddcutil') or configure its path.")
            }
            Platform.WINDOWS -> {
                Text("Windows native tools failed to load.")
            }
            Platform.OTHER -> {}
        }

        Spacer(modifier = Modifier.height(24.dp))
        Row {
            OutlinedButton(onClick = onCheckAgain) {
                Text("Check Again")
            }
            Spacer(modifier = Modifier.width(16.dp))
            Button(onClick = onOpenSettings) {
                Text("Open Settings")
            }
        }
    }
}

/** A Settings checkbox with its label to the right. */
@Composable
private fun LabeledCheckbox(checked: Boolean, onCheckedChange: (Boolean) -> Unit, label: String, testTag: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = testTag?.let { Modifier.testTag(it) } ?: Modifier
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(label)
    }
}

@Composable
fun SettingsModal(
    config: AppConfig,
    onSave: (AppConfig) -> Unit,
    controller: MonitorController,
    commandRunner: CommandRunner = ProcessUtils,
    platform: Platform = Platform.detect(),
    // Null (or unsupported, e.g. not a packaged .app) hides the "Start at login" option.
    loginItem: MacLoginItem? = null
) {
    var ddcPath by remember { mutableStateOf(config.ddcutilPath) }
    var bdPath by remember { mutableStateOf(config.betterdisplaycliPath) }
    var enableCountdown by remember { mutableStateOf(config.enableSafetyCountdown) }
    var checkUpdatesAtLaunch by remember { mutableStateOf(config.checkUpdatesAtLaunch) }
    var closeToTray by remember { mutableStateOf(config.closeToTray) }
    val showStartAtLogin = platform == Platform.MAC && loginItem?.isSupported == true
    var startAtLogin by remember { mutableStateOf(loginItem?.isEnabled == true) }
    var startAtLoginError by remember { mutableStateOf<String?>(null) }
    var themeMode by remember { mutableStateOf(config.themeMode) }
    var expandedTheme by remember { mutableStateOf(false) }
    var ddcTestResult by remember { mutableStateOf<Boolean?>(null) }
    var bdTestResult by remember { mutableStateOf<Boolean?>(null) }
    var isTestingDdc by remember { mutableStateOf(false) }
    var isTestingBd by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(modifier = Modifier.padding(24.dp).fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text("Settings", style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(24.dp))

        // Only the tool this platform actually uses makes sense to configure here - showing a
        // "Linux: ddcutil path" field while running on macOS just invites confusion.
        if (platform == Platform.LINUX) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = ddcPath,
                    onValueChange = { ddcPath = it; ddcTestResult = null },
                    label = { Text("ddcutil executable path") },
                    modifier = Modifier.weight(1f).testTag("ddcutilPathField")
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (isTestingDdc) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(onClick = {
                        scope.launch {
                            isTestingDdc = true
                            ddcTestResult = isToolReachable(commandRunner, ddcPath, listOf("--version"))
                            isTestingDdc = false
                        }
                    }) {
                        Text("Test")
                    }
                }
                when (ddcTestResult) {
                    true -> Icon(Icons.Default.CheckCircle, contentDescription = "ddcutil path is reachable", tint = AppColors.signalActive)
                    false -> Icon(Icons.Default.Error, contentDescription = "ddcutil path is not reachable", tint = MaterialTheme.colorScheme.error)
                    null -> {}
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (platform == Platform.MAC) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = bdPath,
                    onValueChange = { bdPath = it; bdTestResult = null },
                    label = { Text("betterdisplaycli executable path") },
                    modifier = Modifier.weight(1f).testTag("betterdisplaycliPathField")
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (isTestingBd) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(onClick = {
                        scope.launch {
                            isTestingBd = true
                            bdTestResult = isToolReachable(commandRunner, bdPath, listOf("-v"))
                            isTestingBd = false
                        }
                    }) {
                        Text("Test")
                    }
                }
                when (bdTestResult) {
                    true -> Icon(Icons.Default.CheckCircle, contentDescription = "betterdisplaycli path is reachable", tint = AppColors.signalActive)
                    false -> Icon(Icons.Default.Error, contentDescription = "betterdisplaycli path is not reachable", tint = MaterialTheme.colorScheme.error)
                    null -> {}
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (platform == Platform.WINDOWS || platform == Platform.OTHER) {
            Text(
                "No additional configuration is needed on this platform.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        Text("Appearance", style = MaterialTheme.typography.labelLarge)
        Spacer(modifier = Modifier.height(4.dp))
        Box {
            OutlinedButton(onClick = { expandedTheme = true }, modifier = Modifier.testTag("themeModeButton")) {
                Text(themeMode.label)
            }
            DropdownMenu(expanded = expandedTheme, onDismissRequest = { expandedTheme = false }) {
                ThemeMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = { Text(mode.label) },
                        onClick = {
                            themeMode = mode
                            expandedTheme = false
                        }
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))

        LabeledCheckbox(enableCountdown, { enableCountdown = it }, "Enable Safety Countdown (auto-revert changes)")
        LabeledCheckbox(checkUpdatesAtLaunch, { checkUpdatesAtLaunch = it }, "Check for updates at launch", "checkUpdatesCheckbox")
        LabeledCheckbox(
            closeToTray, { closeToTray = it },
            if (platform == Platform.MAC) "Close to menu bar" else "Close to system tray",
            "closeToTrayCheckbox"
        )

        // macOS only: Linux autostart is set up by install.sh, and Windows has none yet.
        if (showStartAtLogin) {
            LabeledCheckbox(
                startAtLogin, { startAtLogin = it; startAtLoginError = null },
                "Start at login (in the menu bar, without opening this window)", "startAtLoginCheckbox"
            )
            startAtLoginError?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        DebugInfoSection(controller)

        Spacer(modifier = Modifier.height(32.dp))

        // Only blocks a *confirmed* bad path (a failed Test) - an untested path is still saveable,
        // since forcing a re-test every time Settings is reopened would be its own annoyance.
        val canSave = when (platform) {
            Platform.LINUX -> ddcTestResult != false
            Platform.MAC -> bdTestResult != false
            Platform.WINDOWS, Platform.OTHER -> true
        }

        Row(horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            if (!canSave) {
                Text(
                    "Fix the path above before saving",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.width(12.dp))
            }
            Button(
                enabled = canSave,
                onClick = save@{
                    // Applied directly (it's a LaunchAgent file, not part of AppConfig). If it can't
                    // be written, stay open with the error rather than silently not starting at login.
                    if (showStartAtLogin && startAtLogin != loginItem!!.isEnabled) {
                        try {
                            loginItem.setEnabled(startAtLogin)
                        } catch (e: Exception) {
                            startAtLoginError = "Couldn't update start at login: ${e.message}"
                            return@save
                        }
                    }
                    onSave(config.copy(
                        ddcutilPath = ddcPath,
                        betterdisplaycliPath = bdPath,
                        enableSafetyCountdown = enableCountdown,
                        checkUpdatesAtLaunch = checkUpdatesAtLaunch,
                        closeToTray = closeToTray,
                        themeMode = themeMode
                    ))
                }
            ) {
                Text("Save Configuration")
            }
        }
    }
}
