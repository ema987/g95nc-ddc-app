package com.g95nc.controller

/**
 * Rear Core Lighting and brightness. The lighting codes are undocumented and not listed in the
 * monitor's capabilities string; see https://gist.github.com/genedeng-ca/5ac2fb01ed7764c4122e1d2eef354414
 */
enum class LightingEffect(val code: Int, val description: String, val hasColour: Boolean) {
    AURORA(0x00, "Aurora", false),
    AURORA_ROTATION(0x01, "Aurora Rotation", false),
    COMET(0x02, "Comet", true),
    STATIC(0x03, "Static", true),
    RAINBOW(0x04, "Rainbow", false),
    BREATHING(0x05, "Breathing", true);

    companion object {
        fun fromCode(code: Int): LightingEffect? = entries.find { it.code == code }
    }
}

enum class LightingSource { OFF, MANUAL, CORE_SYNC, UNKNOWN }

data class LightingStatus(
    val source: LightingSource,
    val effect: LightingEffect?,
    val colour: Int?
)

data class MonitorExtras(
    val brightness: Int?,
    val lighting: LightingStatus?
)

object CoreLighting {
    const val SOURCE_VCP = "F8"
    const val EFFECT_VCP = "F9"
    const val COLOUR_VCP = "FA"
    const val BRIGHTNESS_VCP = "10"

    const val PALETTE_COLUMNS = 13
    const val PALETTE_ROWS = 4
    const val MAX_COLOUR = PALETTE_COLUMNS * PALETTE_ROWS - 1
    const val MAX_BRIGHTNESS = 50

    // F9/FA read back this sentinel, above their own maximum, when the setting doesn't apply.
    private const val NOT_APPLICABLE = 0xFD

    fun sourceFrom(raw: Int?): LightingSource = when (raw?.and(0xFF)) {
        null -> LightingSource.UNKNOWN
        0x00 -> LightingSource.OFF
        0x01 -> LightingSource.MANUAL
        0x03 -> LightingSource.CORE_SYNC
        else -> LightingSource.UNKNOWN
    }

    fun effectFrom(raw: Int?): LightingEffect? =
        raw?.and(0xFF)?.takeIf { it != NOT_APPLICABLE }?.let { LightingEffect.fromCode(it) }

    fun colourFrom(raw: Int?): Int? =
        raw?.and(0xFF)?.takeIf { it in 0..MAX_COLOUR }

    fun paletteIndex(row: Int, column: Int): Int = row * PALETTE_COLUMNS + column

    suspend fun read(controller: MonitorController): MonitorExtras {
        val source = controller.getRawVcp(SOURCE_VCP)
        val lighting = source?.let {
            LightingStatus(
                source = sourceFrom(it),
                effect = effectFrom(controller.getRawVcp(EFFECT_VCP)),
                colour = colourFrom(controller.getRawVcp(COLOUR_VCP))
            )
        }
        val brightness = controller.getRawVcp(BRIGHTNESS_VCP)?.and(0xFF)?.takeIf { it <= MAX_BRIGHTNESS }
        return MonitorExtras(brightness = brightness, lighting = lighting)
    }

    suspend fun setOn(controller: MonitorController, on: Boolean): Boolean =
        controller.setRawVcp(SOURCE_VCP, if (on) 0x01 else 0x00)

    suspend fun setEffect(controller: MonitorController, effect: LightingEffect): Boolean =
        controller.setRawVcp(EFFECT_VCP, effect.code)

    suspend fun setColour(controller: MonitorController, colour: Int): Boolean {
        require(colour in 0..MAX_COLOUR) { "Colour index must be 0..$MAX_COLOUR" }
        return controller.setRawVcp(COLOUR_VCP, colour)
    }

    suspend fun setBrightness(controller: MonitorController, value: Int): Boolean =
        controller.setRawVcp(BRIGHTNESS_VCP, value.coerceIn(0, MAX_BRIGHTNESS))
}
