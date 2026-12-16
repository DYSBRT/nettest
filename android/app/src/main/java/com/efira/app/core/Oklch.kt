package com.efira.app.core

import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * OKLCH colour math for 0xRRGGBB colours (lightness 0…1, chroma, hue in degrees), where equal steps look equal. Used
 * for SCell gradients and palettes.
 */
object Oklch {
    /** The colour at [lightness], [chroma] and [hue], with chroma reduced where it falls outside sRGB. */
    fun rgb(lightness: Float, chroma: Float, hue: Float): Int {
        val radians = Math.toRadians(hue.toDouble())
        val cos = cos(radians).toFloat()
        val sin = sin(radians).toFloat()
        fun inGamut(rgb: FloatArray) = rgb.all { it in -0.0005f..1.0005f }
        var rgb = linear(lightness, chroma * cos, chroma * sin)
        if (!inGamut(rgb)) {
            var low = 0f
            var high = chroma
            repeat(16) {
                val mid = (low + high) / 2
                if (inGamut(linear(lightness, mid * cos, mid * sin))) low = mid else high = mid
            }
            rgb = linear(lightness, low * cos, low * sin)
        }
        return (encode(rgb[0]) shl 16) or (encode(rgb[1]) shl 8) or encode(rgb[2])
    }

    /**
     * The colour at [t] between [from] and [to]: lightness and chroma linearly, hue the short way round. A grey end
     * takes the other end's hue.
     */
    fun between(from: Int, to: Int, t: Float): Int {
        val a = of(from)
        val b = of(to)
        val greyA = a[1] < 0.02f
        val greyB = b[1] < 0.02f
        val hueA = if (greyA && !greyB) b[2] else a[2]
        val hueB = if (greyB && !greyA) a[2] else b[2]
        var turn = hueB - hueA
        if (turn > 180f) turn -= 360f
        if (turn < -180f) turn += 360f
        return rgb(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, hueA + turn * t)
    }

    /**
     * [count] shades of [rgb] from light to dark: its hue and chroma at lightness [LIGHTEST] … [DARKEST] in
     * perceptually even steps (chroma reduced where sRGB has no room). The step closest to [rgb]'s lightness is [rgb]
     * itself. Greys give greys.
     */
    fun shades(rgb: Int, count: Int = SHADES): List<Int> {
        val (lightness, chroma, hue) = of(rgb).let { Triple(it[0], it[1], it[2]) }
        val levels = List(count) { LIGHTEST + (DARKEST - LIGHTEST) * it / (count - 1) }
        val own = levels.indices.minBy { kotlin.math.abs(levels[it] - lightness) }
        val grey = chroma < 0.02f
        return levels.mapIndexed { index, level -> if (index == own) rgb and 0xFFFFFF else rgb(level, if (grey) 0f else chroma, hue) }
    }

    /** Number of [shades] per colour, and the lightest and darkest lightness. */
    const val SHADES = 9
    private const val LIGHTEST = 0.95f
    private const val DARKEST = 0.30f

    /** Lightness, chroma and hue of [rgb]. */
    private fun of(rgb: Int): FloatArray {
        val r = decode(rgb shr 16 and 0xFF)
        val g = decode(rgb shr 8 and 0xFF)
        val b = decode(rgb and 0xFF)
        val l = cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b)
        val m = cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b)
        val s = cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b)
        val lightness = 0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s
        val a = 1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s
        val bb = 0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s
        val hue = Math.toDegrees(kotlin.math.atan2(bb, a).toDouble()).toFloat()
        return floatArrayOf(lightness, hypot(a, bb), if (hue < 0) hue + 360f else hue)
    }

    /** Linear sRGB of an OKLab colour, unclamped: a channel outside 0…1 is out of gamut. */
    private fun linear(lightness: Float, a: Float, b: Float): FloatArray {
        val l = lightness + 0.3963377774f * a + 0.2158037573f * b
        val m = lightness - 0.1055613458f * a - 0.0638541728f * b
        val s = lightness - 0.0894841775f * a - 1.2914855480f * b
        val l3 = l * l * l
        val m3 = m * m * m
        val s3 = s * s * s
        return floatArrayOf(
            4.0767416621f * l3 - 3.3077115913f * m3 + 0.2309699292f * s3,
            -1.2684380046f * l3 + 2.6097574011f * m3 - 0.3413193965f * s3,
            -0.0041960863f * l3 - 0.7034186147f * m3 + 1.7076147010f * s3,
        )
    }

    private fun decode(channel: Int): Float {
        val x = channel / 255f
        return if (x <= 0.04045f) x / 12.92f else Math.pow(((x + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
    }

    private fun encode(linear: Float): Int {
        val x = linear.coerceIn(0f, 1f)
        val channel = if (x <= 0.0031308f) x * 12.92f else (1.055 * Math.pow(x.toDouble(), 1 / 2.4) - 0.055).toFloat()
        return (channel * 255).roundToInt().coerceIn(0, 255)
    }
}
