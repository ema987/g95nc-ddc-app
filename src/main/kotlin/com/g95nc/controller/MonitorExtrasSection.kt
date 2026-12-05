package com.g95nc.controller

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Approximate hues of the OSD palette columns; the last column is white/grey.
private val PALETTE_HUES = listOf(0f, 18f, 35f, 55f, 90f, 130f, 165f, 195f, 225f, 260f, 285f, 320f)
private val PALETTE_ROW_VALUES = listOf(1f, 0.8f, 0.6f, 0.4f)

internal fun paletteSwatch(row: Int, column: Int): Color {
    val value = PALETTE_ROW_VALUES[row]
    return if (column >= PALETTE_HUES.size) Color.hsv(0f, 0f, value) else Color.hsv(PALETTE_HUES[column], 1f, value)
}

@Composable
fun MonitorExtrasSection(controller: MonitorController, isBusy: Boolean, refreshKey: Any? = null) {
    val scope = rememberCoroutineScope()
    var extras by remember { mutableStateOf<MonitorExtras?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var brightnessDraft by remember { mutableStateOf<Float?>(null) }
    var pendingBrightness by remember { mutableStateOf<Int?>(null) }
    var writingBrightness by remember { mutableStateOf(false) }

    // Writes only the newest value whenever the previous write finishes, so dragging stays smooth
    // and the slider keeps showing the drag position until the monitor has the final value.
    fun commitBrightness(target: Int) {
        pendingBrightness = target
        if (writingBrightness) return
        writingBrightness = true
        scope.launch {
            var lastWritten: Int? = null
            while (true) {
                val next = pendingBrightness ?: break
                pendingBrightness = null
                val ok = CoreLighting.setBrightness(controller, next)
                failed = !ok
                if (ok) {
                    lastWritten = next
                    extras = extras?.copy(brightness = next)
                }
            }
            if (brightnessDraft?.roundToInt() == lastWritten) brightnessDraft = null
            writingBrightness = false
        }
    }

    fun run(write: suspend () -> Boolean) {
        if (isWorking) return
        scope.launch {
            isWorking = true
            failed = !write()
            extras = CoreLighting.read(controller)
            isWorking = false
        }
    }

    LaunchedEffect(controller, refreshKey) {
        isWorking = true
        extras = CoreLighting.read(controller)
        isWorking = false
    }

    val enabled = !isBusy && !isWorking
    val current = extras

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Monitor", style = MaterialTheme.typography.titleMedium)
        if (isWorking) {
            Spacer(modifier = Modifier.width(8.dp))
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
        }
    }
    if (failed) {
        Text(
            "The monitor didn't accept that change.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
    Spacer(modifier = Modifier.height(8.dp))

    if (current == null) {
        Text("Reading…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }

    current.brightness?.let { brightness ->
        val shown = brightnessDraft ?: brightness.toFloat()
        Text(
            "Brightness: ${(shown / CoreLighting.MAX_BRIGHTNESS * 100).roundToInt()}%",
            style = MaterialTheme.typography.labelLarge
        )
        Slider(
            value = shown,
            onValueChange = { value ->
                val rounded = value.roundToInt()
                if (rounded != brightnessDraft?.roundToInt()) commitBrightness(rounded)
                brightnessDraft = rounded.toFloat()
            },
            valueRange = 0f..CoreLighting.MAX_BRIGHTNESS.toFloat(),
            enabled = !isBusy,
            modifier = Modifier.testTag("brightnessSlider")
        )
        Spacer(modifier = Modifier.height(8.dp))
    }

    val lighting = current.lighting
    if (lighting == null) {
        Text(
            "Core Lighting isn't readable on this monitor.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    val coreSync = lighting.source == LightingSource.CORE_SYNC
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Core Lighting", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        Switch(
            checked = lighting.source != LightingSource.OFF,
            onCheckedChange = { on -> run { CoreLighting.setOn(controller, on) } },
            enabled = enabled && !coreSync,
            modifier = Modifier.testTag("lightingSwitch")
        )
    }
    if (coreSync) {
        Text(
            "CoreSync is on. Turn it off in the monitor's menu to control the lighting from here.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    if (lighting.source != LightingSource.MANUAL) return

    Spacer(modifier = Modifier.height(4.dp))
    var effectMenuOpen by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(
            onClick = { effectMenuOpen = true },
            enabled = enabled,
            modifier = Modifier.testTag("lightingEffectButton")
        ) {
            Text("Effect: ${lighting.effect?.description ?: "Unknown"}")
        }
        DropdownMenu(expanded = effectMenuOpen, onDismissRequest = { effectMenuOpen = false }) {
            LightingEffect.entries.forEach { effect ->
                DropdownMenuItem(
                    text = { Text(effect.description) },
                    onClick = {
                        effectMenuOpen = false
                        run { CoreLighting.setEffect(controller, effect) }
                    }
                )
            }
        }
    }

    if (lighting.effect?.hasColour == true) {
        Spacer(modifier = Modifier.height(8.dp))
        Text("Colour", style = MaterialTheme.typography.labelLarge)
        Spacer(modifier = Modifier.height(4.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("lightingPalette")) {
            repeat(CoreLighting.PALETTE_ROWS) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(CoreLighting.PALETTE_COLUMNS) { column ->
                        val index = CoreLighting.paletteIndex(row, column)
                        val selected = lighting.colour == index
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .background(paletteSwatch(row, column), RoundedCornerShape(4.dp))
                                .border(
                                    width = if (selected) 2.dp else 0.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    shape = RoundedCornerShape(4.dp)
                                )
                                .clickable(enabled = enabled) { run { CoreLighting.setColour(controller, index) } }
                                .testTag("lightingColour_$index")
                        )
                    }
                }
            }
        }
        Text(
            "Swatch colours are approximate.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
