@file:OptIn(ExperimentalSerializationApi::class)

package com.g95nc.controller

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/** How the layout picker groups layouts, in the monitor menu's order. */
enum class LayoutGroup(val title: String) {
    OFF("Off"),
    TWO_WAY("2-way"),
    THREE_WAY("3-way"),
    PIP("PiP")
}

/**
 * The monitor's layouts, named as in its own menu, with panes numbered 1-2-3 from left to right.
 * Codes and readback numbers were measured on real hardware (firmware 1009.2, 2026-11-30); see
 * docs/PROTOCOL.md. Presets are saved by entry name, so the @SerialName/@JsonNames annotations
 * keep presets saved by older versions loading.
 */
@Serializable
enum class Layout(
    /** Value written to VCP 0xE2 to select this layout. */
    val code: Int,
    /** Layout number in the E2 readback (bits 1-3); null for entries the monitor never reports. */
    val statusIndex: Int?,
    val group: LayoutGroup,
    val description: String,
    /** Pane widths in pixels, left to right (empty for PiP, whose sub picture floats). */
    val paneWidths: List<Int>
) {
    OFF(0x00, null, LayoutGroup.OFF, "Off", listOf(7680)),

    /** Not a layout: "turn on into whichever layout the monitor remembers" (which can be 3-way or
     * PiP too). Kept only so presets saved with it still load; never offered in pickers. */
    PBP_2_LAST(0x01, null, LayoutGroup.TWO_WAY, "On (last layout)", listOf(3840, 3840)),

    PBP_2_50_50(0x03, 0, LayoutGroup.TWO_WAY, "50/50", listOf(3840, 3840)),

    // Was 0x02 (really PiP -> PBP, see LayoutWriter), plus a separate "21:9 left pane" entry for 0x04 - which
    // is this same layout (5120 px is a 21:9 pane). Presets saved with either now load as this.
    @JsonNames("PBP_2_21_9_LEFT")
    PBP_2_LARGE_LEFT(0x04, 1, LayoutGroup.TWO_WAY, "Large-1 / Small-2", listOf(5120, 2560)),

    @SerialName("PBP_2_UNEVEN")
    PBP_2_LARGE_RIGHT(0x05, 2, LayoutGroup.TWO_WAY, "Small-1 / Large-2", listOf(2560, 5120)),

    @SerialName("PBP_3_SQUARE_CENTER")
    PBP_3_EQUAL(0x06, 3, LayoutGroup.THREE_WAY, "Equal split 1-2-3", listOf(2560, 2560, 2560)),

    PBP_3_50_25_25(0x07, 4, LayoutGroup.THREE_WAY, "Large-1 / Small-2-3", listOf(3840, 1920, 1920)),
    PBP_3_25_50_25(0x08, 5, LayoutGroup.THREE_WAY, "Large-2 / Small-1-3", listOf(1920, 3840, 1920)),
    PBP_3_25_25_50(0x09, 6, LayoutGroup.THREE_WAY, "Large-3 / Small-1-2", listOf(1920, 1920, 3840)),
    PIP(0x10, 7, LayoutGroup.PIP, "PiP", emptyList());

    /** Hover text in the layout picker, the same shape for every layout: pane widths left to right,
     * then the aspect ratios people use for them on forums ("5120 + 2560 px — 21:9 + 11:9"). Every
     * pane is the panel's full height, 2160 px. PiP's sub picture floats over a full-width main. */
    val hoverText: String
        get() {
            val widths = paneWidths.ifEmpty { listOf(PANEL_WIDTH) }
            val text = "${widths.joinToString(" + ")} px — ${widths.joinToString(" + ") { aspectRatio(it) }}"
            return if (group == LayoutGroup.PIP) "$text + sub picture" else text
        }

    companion object {
        private const val PANEL_WIDTH = 7680
        private const val PANEL_HEIGHT = 2160

        /** A pane's width as "N:9", rounded the way forums do (5120 px = 21.3:9 -> "21:9"). */
        fun aspectRatio(width: Int): String = "${Math.round(width * 9.0 / PANEL_HEIGHT)}:9"

        fun fromCode(code: Int): Layout? = entries.find { it.code == code }

        fun fromStatusIndex(index: Int): Layout? = entries.find { it.statusIndex == index }

        /** The layouts offered in pickers, in the monitor menu's order (OFF first). */
        val choices: List<Layout> get() = entries.filter { it != PBP_2_LAST }
    }
}

@Serializable
enum class SourceCode(val e3Code: Int, val mccsCode: Int, val description: String) {
    HDMI1(0x00, 0x11, "HDMI 1"),
    HDMI2(0x01, 0x12, "HDMI 2"),
    // mccsCode 0x32 for HDMI3 is flagged as unconfirmed in the g95nc-ddc protocol notes, but it's
    // been confirmed working live against the real monitor (2026-09-06) - see the README.
    HDMI3(0x02, 0x32, "HDMI 3"),
    DP(0x10, 0x0F, "DisplayPort");

    companion object {
        fun fromE3Code(code: Int): SourceCode? = entries.find { it.e3Code == code }
    }
}

enum class PaneChannel(val channel: Int, val description: String) {
    PANE_1(0x00, "Pane 1 (Left/Main)"),
    PANE_2(0x01, "Pane 2 (Middle/Sub)"),
    PANE_3(0x02, "Pane 3 (Right)")
}

@Serializable
data class MonitorStatus(
    val layout: Layout?,
    val layoutStatusRaw: Int,
    /** Only the panes the monitor reports: in 3-way that's pane 3 alone (see INVESTIGATIONS.md). */
    val paneSources: Map<PaneChannel, SourceCode>,
    val audioSource: Int, // E8
    val mainInputSource: Int, // 60
    /** The layout the monitor would turn on into; while Off, shown as "Off (remembers ...)". */
    val rememberedLayout: Layout? = null
)

data class PendingChange(
    val previousStatus: MonitorStatus,
    val countdown: Int
)

@Serializable
data class Preset(
    val id: String,
    val name: String,
    val layout: Layout,
    val paneSources: Map<PaneChannel, SourceCode>,
    val audioSource: Int? = null
)

@Serializable
data class AppConfig(
    val presets: List<Preset> = emptyList(),
    val ddcutilPath: String = "ddcutil",
    val betterdisplaycliPath: String = "betterdisplaycli",
    val enableSafetyCountdown: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val hasSeenFirmwareNotice: Boolean = false,
    val checkUpdatesAtLaunch: Boolean = true,
    val dismissedUpdateVersion: String? = null,
    /** Closing the dashboard keeps the app running in the system tray / menu bar (the original
     * behaviour); off, closing it quits the app. */
    val closeToTray: Boolean = true,
    // Null until the user actually resizes/moves the dashboard - only then do we override the
    // computed default/OS-placed window bounds on the next launch.
    val dashboardWindowWidth: Float? = null,
    val dashboardWindowHeight: Float? = null,
    val dashboardWindowX: Float? = null,
    val dashboardWindowY: Float? = null
)

fun List<Preset>.withoutPreset(id: String): List<Preset> = filterNot { it.id == id }

fun List<Preset>.renamed(id: String, newName: String): List<Preset> =
    map { if (it.id == id) it.copy(name = newName) else it }

fun List<Preset>.updated(preset: Preset): List<Preset> =
    map { if (it.id == preset.id) preset else it }

/** Moves the preset with this id one position earlier; a no-op if it's missing or already first. */
fun List<Preset>.movedUp(id: String): List<Preset> {
    val index = indexOfFirst { it.id == id }
    if (index <= 0) return this
    return toMutableList().apply { add(index - 1, removeAt(index)) }
}

/** Moves the preset with this id one position later; a no-op if it's missing or already last. */
fun List<Preset>.movedDown(id: String): List<Preset> {
    val index = indexOfFirst { it.id == id }
    if (index == -1 || index >= size - 1) return this
    return toMutableList().apply { add(index + 1, removeAt(index)) }
}

/**
 * Whether the monitor is currently sitting exactly on this preset - layout and every pane source
 * must match; audio only has to match if the preset actually pins one (null means "don't care",
 * consistent with how applying a preset already treats a null audioSource).
 */
fun Preset.matchesStatus(status: MonitorStatus): Boolean =
    layout == status.layout &&
        paneSources.all { (channel, source) ->
            when (val reported = status.paneSources[channel]) {
                // In 3-way the monitor only reports pane 3; panes 1 and 2 count as matching
                // rather than making every 3-way preset look inactive.
                null -> channel in DdcStatusReader.unreportedPanes(status.layout)
                else -> reported == source
            }
        } &&
        status.paneSources.keys.all { it in paneSources } &&
        (audioSource == null || audioSource == status.audioSource)

/** Which pane channels a layout uses, and what to call each one - the single source of truth for
 * pane labeling, shared by the source-routing controls, the layout diagram, and preset display.
 * Panes are numbered 1-2-3 from left to right, as in the monitor's own menu. */
fun paneSlotsFor(layout: Layout?): List<Pair<PaneChannel, String>> = when (layout?.group) {
    null, LayoutGroup.OFF -> listOf(PaneChannel.PANE_1 to "Main")
    LayoutGroup.TWO_WAY -> listOf(PaneChannel.PANE_1 to "1", PaneChannel.PANE_2 to "2")
    LayoutGroup.THREE_WAY ->
        listOf(PaneChannel.PANE_1 to "1", PaneChannel.PANE_2 to "2", PaneChannel.PANE_3 to "3")
    LayoutGroup.PIP -> listOf(PaneChannel.PANE_1 to "Main", PaneChannel.PANE_2 to "Sub")
}

/** Human-readable per-pane routing for a preset, e.g. "Left: HDMI 1  ·  Right/Sub: DisplayPort". */
fun formatPresetSources(preset: Preset): String =
    paneSlotsFor(preset.layout).joinToString("  ·  ") { (channel, label) ->
        "$label: ${preset.paneSources[channel]?.description ?: "—"}"
    }
