package com.efira.app.ui.modem

import com.efira.app.core.HighlightPlace
import com.efira.app.core.Highlights
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.foundation.shape.RoundedCornerShape
import com.efira.app.ui.settings.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efira.app.modem.Rat
import com.efira.app.ui.theme.appColors

/* Default level ranges and table colours. Levels use five steps, each measurement with its own ranges. */

/** The five steps, best first. */
internal object LevelSteps {
    val excellent = Color(0xFF20A040)
    val good = Color(0xFF20E020)
    val fair = Color(0xFFE0E030)
    val poor = Color(0xFFF08020)
    val bad = Color(0xFFC03030)
    val all = listOf(excellent, good, fair, poor, bad)
}

/**
 * A measurement with its default legend ranges. [limits] are the four inner limits from the best step down (a value on
 * a limit belongs to the better side); [worseUp] when more is worse. [low]..[high] is the bar's full range.
 */
internal enum class Level(val limits: DoubleArray, val low: Double, val high: Double, val worseUp: Boolean = false) {
    /** LTE RSRP, NR SS-RSRP: −85 / −95 / −105 / −115 dBm. */
    RSRP(doubleArrayOf(-85.0, -95.0, -105.0, -115.0), -130.0, -60.0),
    /** RSRQ: −6 / −10 / −15 / −20 dB. */
    RSRQ(doubleArrayOf(-6.0, -10.0, -15.0, -20.0), -22.0, -2.0),
    /** RSSI: −75 / −85 / −95 / −105 dBm. */
    RSSI(doubleArrayOf(-75.0, -85.0, -95.0, -105.0), -110.0, -60.0),
    /** SINR: 22 / 15 / 10 / 3 dB. */
    SINR(doubleArrayOf(22.0, 15.0, 10.0, 3.0), -5.0, 30.0),
    /** BLER: up to 3 / 10 / 30 / 50 %. */
    BLER(doubleArrayOf(3.0, 10.0, 30.0, 50.0), 0.0, 70.0, worseUp = true),
    /** LTE and NR transmit power: up to 0 / 5 / 10 / 20 dBm. */
    TX_POWER(doubleArrayOf(0.0, 5.0, 10.0, 20.0), -20.0, 25.0, worseUp = true),
    /**
     * NR power headroom: 20 / 10 / 5 / 0 dB. Below 0 the phone needs more than its maximum; 0 to 5 is at it, as under a
     * full uplink grant.
     */
    HEADROOM(doubleArrayOf(20.0, 10.0, 5.0, 0.0), -10.0, 40.0),
    /** UMTS RSCP: −60 / −80 / −100 / −120 dBm (bar down to −130 so the worst step is not empty). */
    RSCP(doubleArrayOf(-60.0, -80.0, -100.0, -120.0), -130.0, -50.0),
    /** UMTS Ec/N0: −5 / −10 / −15 / −20 dB. */
    ECN0(doubleArrayOf(-5.0, -10.0, -15.0, -20.0), -24.0, 0.0),
    /** GSM RxLev: −70 / −80 / −90 / −100 dBm. */
    RXLEV(doubleArrayOf(-70.0, -80.0, -90.0, -100.0), -110.0, -50.0),
    /** GSM C/I: 25 / 15 / 9 / 0 dB. */
    C2I(doubleArrayOf(25.0, 15.0, 9.0, 0.0), -8.0, 33.0),
    /** GSM RxQual: 0, then up to 2 / 4 / 5 (1, 3, 5 and 6 start the next step). */
    RXQUAL(doubleArrayOf(0.0, 2.0, 4.0, 5.0), 0.0, 7.0, worseUp = true),
    /** GSM transmit power: up to 5 / 10 / 20 / 25 dBm (33 dBm, the GSM 900 maximum, fills nine tenths). */
    GSM_TX_POWER(doubleArrayOf(5.0, 10.0, 20.0, 25.0), -3.0, 37.0, worseUp = true),
    /** DL rate on the map track: 500 / 150 / 50 / 10 Mbps. */
    DOWN(doubleArrayOf(500.0, 150.0, 50.0, 10.0), 0.0, 2_000.0),
    /** UL rate on the map track: 100 / 30 / 10 / 3 Mbps. */
    UP(doubleArrayOf(100.0, 30.0, 10.0, 3.0), 0.0, 400.0);

    /** More is better; a value on a limit takes the step above it. */
    val betterUp: Boolean get() = !worseUp
}

/** Table text colours, slightly deeper on the light theme to read on white. */
internal object ModemInk {
    /** NR carrier (holo blue, bright). */
    val nr: Color @Composable get() = if (appColors.isDark) Color(0xFF00DDFF) else Color(0xFF0089B0)

    /** LTE downlink carrier (holo blue, dark). */
    val lte: Color @Composable get() = if (appColors.isDark) Color(0xFF0099CC) else Color(0xFF00699A)

    /** Uplink carrier (holo orange). */
    val up: Color @Composable get() = if (appColors.isDark) Color(0xFFFFBB33) else Color(0xFFB36B00)

    /** Second side of a pair: SCells, the NR leg beside the LTE anchor, totals (holo purple). */
    val second: Color @Composable get() = if (appColors.isDark) Color(0xFFAA66CC) else Color(0xFF8A3FB0)

    /** Page values: a light grey (#C4C6C8 on dark), slightly over three quarters of the foreground. */
    val value: Color @Composable get() = appColors.foreground.copy(alpha = if (appColors.isDark) 0.8f else 0.84f)
}

/** Overrides [ModemInk.value] for panel cells; null keeps the default. */
internal val LocalValueInk = staticCompositionLocalOf<Color?> { null }

/**
 * Colour of the SCell in [slot], null for the PCell (foreground). Each SCell takes its own step of one gradient
 * ([LocalSccInk]) so many carriers stay distinguishable.
 */
@Composable
internal fun carrierInk(slot: Int): Color? = if (slot == 0) null else opaque(LocalSccInk.current.rgb(slot, appColors.isDark))

/**
 * An LTE carrier's colour on the CA pages: its highlight (its EARFCN's, else its band's) in place of its SCell colour;
 * null for a PCell without one.
 */
@Composable
internal fun carrierInk(carrier: com.efira.app.modem.qc.DiagCarrier): Color? =
    LocalHighlights.current.at(HighlightPlace.MATRIX).marked(carrierInk(carrier.slot), Highlights.lteBand(carrier.band), Highlights.earfcn(carrier.earfcn))

/** An NR carrier's colour: its highlight (its NR-ARFCN's, else its band's) over [base], its SCell colour or null. */
@Composable
internal fun carrierInk(carrier: com.efira.app.modem.qc.DiagNrCarrier, base: Color?): Color? =
    LocalHighlights.current.at(HighlightPlace.MATRIX).marked(base, Highlights.nrBand(carrier.band), Highlights.nrArfcn(carrier.arfcn))

internal fun opaque(rgb: Int) = Color(0xFF000000 or (rgb.toLong() and 0xFFFFFF))

/** Amount bars (resource blocks, MCS, shares) are blue; CQI bars (LTE per codeword, NR) are amber. */
internal val AmountBlue = Color(0xFF107EDC)
internal val CqiAmber = Color(0xFFE0A030)

/**
 * A level bar: a faint track, a translucent fill in the legend colour up to [ratio], and the number on top. The fill
 * fades along the bar on the dark theme and is even on the light one, where a fade turns pale.
 */
@Composable
internal fun Bar(text: String?, color: Color?, ratio: Float, modifier: Modifier = Modifier) {
    val colors = appColors
    val shape = RoundedCornerShape(4.dp)
    // Darker track on light: 5 % is nearly invisible on white cards.
    val track = colors.foreground.copy(alpha = if (colors.isDark) 0.06f else 0.08f)
    Box(modifier.height(LEVEL_BAR_HEIGHT).clip(shape).background(track), contentAlignment = Alignment.Center) {
        if (text != null) {
            if (color != null) {
                val dark = colors.isDark
                Box(
                    Modifier.fillMaxSize().drawBehind {
                        val end = size.width * ratio
                        val fill = if (dark) {
                            Brush.horizontalGradient(listOf(color.copy(alpha = BAR_FADE_FROM), color.copy(alpha = BAR_FADE_TO)), endX = end)
                        } else {
                            SolidColor(color.copy(alpha = BAR_FILL_LIGHT))
                        }
                        drawRect(fill, size = Size(end, size.height))
                    },
                )
            }
            FitText(text, TableNumber.copy(fontSize = 14.sp), ModemInk.value, Modifier.padding(horizontal = 2.dp))
        } else {
            Dash()
        }
    }
}

/**
 * Single-line centred text that shrinks to fit instead of wrapping (a wrapped line would show only its first words).
 * The line height stays the same. [overflow] Visible keeps glyphs that stand out of the line: a single line keeps the
 * font's ascent whatever the line height, so digits sit low and their round bottoms would be clipped.
 */
@Composable
internal fun FitText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, textAlign: TextAlign? = null, overflow: TextOverflow = TextOverflow.Clip) {
    val size = style.fontSize
    val line = if (style.lineHeight.isSpecified) with(LocalDensity.current) { style.lineHeight.toDp() } else null
    val alignment = when (textAlign) {
        TextAlign.End, TextAlign.Right -> Alignment.CenterEnd
        TextAlign.Start, TextAlign.Left -> Alignment.CenterStart
        else -> Alignment.Center
    }
    Box(if (line != null) modifier.height(line) else modifier, contentAlignment = alignment) {
        Text(
            text, color = color, style = style, textAlign = textAlign, maxLines = 1, softWrap = false, overflow = overflow,
            autoSize = remember(size) { FitWidth(size) },
        )
    }
}

/** [FitText] for styled text, e.g. a value with a smaller tail; give the tail's size in em so it shrinks too. */
@Composable
internal fun FitText(text: AnnotatedString, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val size = style.fontSize
    val line = if (style.lineHeight.isSpecified) with(LocalDensity.current) { style.lineHeight.toDp() } else null
    Box(if (line != null) modifier.height(line) else modifier, contentAlignment = Alignment.Center) {
        Text(text, color = color, style = style, maxLines = 1, softWrap = false, autoSize = remember(size) { FitWidth(size) })
    }
}

/**
 * [size] while the line fits, else scaled down to fit, to no less than [FIT_LEAST]. Measures once when it fits (pages
 * update several times a second), twice only when it does not.
 */
private data class FitWidth(val size: TextUnit) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        val layout = performLayout(constraints, text, size)
        val needed = layout.multiParagraph.maxIntrinsicWidth
        if (!layout.didOverflowWidth || needed <= 0f || !constraints.hasBoundedWidth) return size
        // Slightly under, so rounding does not overflow again.
        val share = (constraints.maxWidth / needed * 0.98f).coerceIn(FIT_LEAST, 1f)
        return size * share
    }
}

/** Smallest fit scale, as a share of the font size. */
internal const val FIT_LEAST = 0.7f

/** Dark theme fade alpha, from the bar's start to the end of the fill. */
private const val BAR_FADE_FROM = 0.75f
private const val BAR_FADE_TO = 0.42f
/** Light theme fill alpha; less turns pale on white. */
private const val BAR_FILL_LIGHT = 0.75f

/** Maximum bar length. Without it, a page scaled down to 60 % stretches a two-column bar to 256 dp. */
internal val BAR_LIMIT = 160.dp

/** Fills the width up to [BAR_LIMIT], placed at [align] when narrower. */
internal fun Modifier.barLimit(align: Alignment.Horizontal = Alignment.CenterHorizontally): Modifier =
    fillMaxWidth().wrapContentWidth(align).widthIn(max = BAR_LIMIT).fillMaxWidth()

/** A level bar coloured and filled by the legend for [level] and [rat]. */
@Composable
internal fun LevelBar(level: Level, value: Double?, text: String?, modifier: Modifier = Modifier.barLimit(), rat: Rat = Rat.LTE) {
    val legend = LocalLegends.current.of(LegendKey.of(level, rat))
    Bar(text, value?.let { legend.color(it, level.betterUp) }, legend.ratio(value, rootShaped = level == Level.BLER), modifier)
}

/** Bar height, including the value text. */
internal val LEVEL_BAR_HEIGHT = 22.dp

/** An amount bar from 0 to [top]: resource blocks, MCS, CQI, written as whole numbers ([whole]) unless [text] says otherwise. */
@Composable
internal fun AmountBar(value: Double?, top: Double, text: String? = value?.let(::whole), modifier: Modifier = Modifier.barLimit(), color: Color = AmountBlue) =
    Bar(text, color, ratio(value, 0.0, top), modifier)
