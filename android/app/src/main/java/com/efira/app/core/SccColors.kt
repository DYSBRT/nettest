package com.efira.app.core

import kotlin.math.min

/** SCells with a colour of their own; the eighth and later reuse the seventh's. */
const val SCC_STEPS = 7

/**
 * A preset of SCell colours, 0xRRGGBB, first SCell first: lighter for the dark theme, deeper for the light one. Each
 * is a perceptually even gradient (OKLab: neighbours differ as much in the middle as at the ends), every step readable
 * as text on the theme's background. [ONE] has all SCells in one purple.
 */
enum class SccTemplate(val key: String, private val dark: IntArray, private val light: IntArray) {
    /** Orchid, lavender, periwinkle, sky, azure, aqua: the default. */
    AURORA(
        "aurora",
        intArrayOf(0xC57EDA, 0xB090F4, 0x98A4FE, 0x83B7FD, 0x67C7FE, 0x4AD7F6, 0x55E3E3),
        intArrayOf(0x883E9D, 0x734EB2, 0x585EBD, 0x326EBE, 0x037CAE, 0x12849A, 0x158B8C),
    ),
    /** Mint through aqua and azure to indigo. */
    OCEAN(
        "ocean",
        intArrayOf(0x71F3CA, 0x46E6DD, 0x2FD6EB, 0x23C5F9, 0x49B1FF, 0x709DFF, 0x8F8AFF),
        intArrayOf(0x008D6A, 0x008687, 0x007B9A, 0x006EAC, 0x185FBB, 0x344AC0, 0x4830C0),
    ),
    /** One hue, pale to deep: steps also differ in lightness. */
    ICE(
        "ice",
        intArrayOf(0xB9F4FB, 0x94E6FC, 0x73D5FF, 0x5EC2FF, 0x52ADFF, 0x4B98FD, 0x4C81FA),
        intArrayOf(0x008CA7, 0x007CA9, 0x006CAE, 0x005BAD, 0x0049B4, 0x1238A6, 0x182991),
    ),
    /** Lemon, lime, green, teal. */
    MEADOW(
        "meadow",
        intArrayOf(0xF5E648, 0xC5E643, 0x8FE156, 0x4CD76C, 0x00D098, 0x04C4B7, 0x26B7D3),
        intArrayOf(0x877400, 0x6A7F00, 0x3D8426, 0x00834D, 0x007E6A, 0x007175, 0x00627A),
    ),
    /** Pale yellow through orange to red. */
    EMBER(
        "ember",
        intArrayOf(0xF7EA9B, 0xFED354, 0xFFB536, 0xFF9628, 0xFF7428, 0xFA584A, 0xF14E7B),
        intArrayOf(0x987500, 0xA76200, 0xB64C00, 0xBD3215, 0xAE1B2C, 0x9A0F3A, 0x821041),
    ),
    /** Gold, coral, pink, violet. */
    SUNSET(
        "sunset",
        intArrayOf(0xFDD343, 0xFFB04E, 0xFF8B56, 0xFF666C, 0xF4589D, 0xD666CE, 0xAD7BEE),
        intArrayOf(0x926A00, 0xB25200, 0xC33330, 0xBC1B5B, 0xA8157E, 0x8D219E, 0x6C2CB4),
    ),
    /** The full hue wheel: steps furthest apart. */
    RAINBOW(
        "rainbow",
        intArrayOf(0xFA686A, 0xFFA344, 0xE2D72D, 0x55E481, 0x1CD7E2, 0x58A8FF, 0xB77FF2),
        intArrayOf(0xBE222A, 0xA55E00, 0x697C00, 0x00835C, 0x007398, 0x3655C1, 0x7C33B8),
    ),
    ONE("one", IntArray(SCC_STEPS) { 0xAA66CC }, IntArray(SCC_STEPS) { 0x8A3FB0 });

    /** The SCell's preset colour, [slot] from 1. */
    fun rgb(slot: Int, dark: Boolean): Int = (if (dark) this.dark else light)[slot.coerceIn(1, SCC_STEPS) - 1]
}

/**
 * SCell colours: the chosen template plus per-SCell overrides for each template ([own]: SCell number →
 * 0xRRGGBB). Each template keeps its overrides, so switching away and back loses nothing; [reset] clears them.
 *
 * Stored as "aurora" or "sunset;aurora=1:FF0000,3:00FF00;sunset=2:AA66CC". The older format, "gradient" or "one" with
 * the gradient's first and last colours and the single colour, is still read: "gradient:C57EDA,,AA66CC".
 */
data class SccColors(val template: SccTemplate = SccTemplate.AURORA, val own: Map<SccTemplate, Map<Int, Int>> = emptyMap()) {
    /** The SCell's colour, [slot] from 1: the override, else the template's for the theme. */
    fun rgb(slot: Int, dark: Boolean, of: SccTemplate = template): Int = own(slot, of) ?: of.rgb(slot, dark)

    /** The override for the SCell in the template. */
    fun own(slot: Int, of: SccTemplate = template): Int? = own[of]?.get(min(slot, SCC_STEPS))

    /** True if the template has overrides. */
    fun changed(of: SccTemplate = template): Boolean = of in own

    /** The chosen template with [edits] replacing its overrides. */
    fun edited(edits: Map<Int, Int>): SccColors = copy(own = if (edits.isEmpty()) own - template else own + (template to edits))

    /** Sets one SCell's colour, keeping the others. */
    fun with(slot: Int, rgb: Int): SccColors = edited(edits + (slot to (rgb and 0xFFFFFF)))

    /** Resets one SCell to the template's colour. */
    fun without(slot: Int): SccColors = edited(edits - slot)

    /** Every SCell in one colour. */
    fun all(rgb: Int): SccColors = edited((1..SCC_STEPS).associateWith { rgb and 0xFFFFFF })

    /** Fills the SCells between the first and last with even steps between their colours. */
    fun blended(dark: Boolean): SccColors {
        val first = rgb(1, dark)
        val last = rgb(SCC_STEPS, dark)
        return edited(edits + (2 until SCC_STEPS).associateWith { Oklch.between(first, last, (it - 1) / (SCC_STEPS - 1f)) })
    }

    /** The chosen template without overrides. */
    fun reset(): SccColors = edited(emptyMap())

    /** The overrides for the chosen template. */
    val edits: Map<Int, Int> get() = own[template].orEmpty()

    val key: String get() = buildString {
        append(template.key)
        for (each in SccTemplate.entries) {
            val edits = own[each] ?: continue
            append(';').append(each.key).append('=')
            append(edits.toSortedMap().entries.joinToString(",") { (slot, rgb) -> "$slot:%06X".format(rgb) })
        }
    }

    companion object {
        fun parse(stored: String?): SccColors? {
            if (stored == null) return null
            val parts = stored.split(';')
            if (parts[0] == "gradient" || ':' in parts[0]) return parseOld(stored)
            val template = template(parts[0]) ?: return null
            val own = parts.drop(1).mapNotNull { part ->
                val of = template(part.substringBefore('=')) ?: return@mapNotNull null
                val edits = part.substringAfter('=', "").split(',').mapNotNull { edit ->
                    val slot = edit.substringBefore(':').toIntOrNull()?.takeIf { it in 1..SCC_STEPS } ?: return@mapNotNull null
                    val rgb = rgbOf(edit.substringAfter(':', "")) ?: return@mapNotNull null
                    slot to rgb
                }.toMap()
                if (edits.isEmpty()) null else of to edits
            }.toMap()
            return SccColors(template, own)
        }

        /** Reads the pre-template format: the gradient's ends and the single colour become overrides. */
        private fun parseOld(stored: String): SccColors? {
            val picked = when (stored.substringBefore(':')) {
                "gradient" -> SccTemplate.AURORA
                "one" -> SccTemplate.ONE
                else -> return null
            }
            val (first, last, one) = (stored.substringAfter(':', "").split(',').map(::rgbOf) + listOf(null, null, null)).take(3)
            var colors = SccColors(SccTemplate.AURORA)
            if (first != null) colors = colors.with(1, first)
            if (last != null) colors = colors.with(SCC_STEPS, last)
            if (first != null || last != null) colors = colors.blended(dark = true)
            colors = colors.copy(template = SccTemplate.ONE)
            if (one != null) colors = colors.all(one)
            return colors.copy(template = picked)
        }

        private fun template(key: String) = SccTemplate.entries.firstOrNull { it.key == key }

        private fun rgbOf(hex: String): Int? = hex.takeIf { it.length == 6 }?.toIntOrNull(16)
    }
}
