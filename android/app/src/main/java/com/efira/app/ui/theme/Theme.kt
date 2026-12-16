package com.efira.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efira.app.R
import com.efira.app.core.GlassMaterialMode
import com.efira.app.core.NachoAccent
import com.efira.app.core.ThemeMode
import com.efira.app.ui.glass.GlassStyle

/**
 * The palette and the glass styles of the cards.
 */
@Immutable
data class AppColors(
    val isDark: Boolean,
    val background: Color,
    val foreground: Color,
    val card: Color,
    val primary: Color,
    val onPrimary: Color,
    val secondary: Color,
    val muted: Color,
    val mutedForeground: Color,
    val accent: Color,
    val border: Color,
    val input: Color,
    val destructive: Color,
    val amber: Color,
    val amberStrong: Color,
    val emerald: Color,
    val brandBlue: Color,
    /** Blur 20 px, saturation 160 %. */
    val glassPanel: GlassStyle,
    /** Background at 90 %, blur 12 px. */
    val glassControl: GlassStyle,
    /** Background at 68 %, blur 24 px. */
    val glassCard: GlassStyle,
    val glassSheet: GlassStyle,
    val glassPill: GlassStyle,
    val glassPage: GlassStyle,
    val pillText: Color,
    val pillSub: Color,
    val pillShadow: Color,
)

private fun Color.alpha(value: Float) = copy(alpha = value)

private val LightBackground = Color(0xFFFAFCFE)
private val DarkBackground = Color(0xFF070B0E)
private val LightBorder = Color(0xFFDDE2E5)
private val DarkBorder = Color(0x1AFFFFFF)

val LightColors = AppColors(
    isDark = false,
    background = LightBackground,
    foreground = Color(0xFF04080C),
    card = Color(0xFFFAFCFE),
    primary = Color(0xFF144E77),
    onPrimary = Color(0xFFF6F9FB),
    secondary = Color(0xFFEEF3F5),
    muted = Color(0xFFEEF3F6),
    mutedForeground = Color(0xFF636A6E),
    accent = Color(0xFFEEF3F5),
    border = LightBorder,
    input = LightBorder,
    destructive = Color(0xFFDE2427),
    amber = Color(0xFFD97706),
    amberStrong = Color(0xFFF59E0B),
    emerald = Color(0xFF10B981),
    brandBlue = Color(0xFF0062A3),
    glassPanel = GlassStyle(20.dp, 1.6f, LightBackground.alpha(0.64f), LightBackground.alpha(0.96f), LightBorder.alpha(0.42f)),
    glassControl = GlassStyle(12.dp, 1f, LightBackground.alpha(0.64f), LightBackground.alpha(0.96f), LightBorder),
    glassCard = GlassStyle(24.dp, 1f, LightBackground.alpha(0.68f), LightBackground, LightBorder.alpha(0.7f)),
    glassSheet = GlassStyle(18.dp, 1.55f, LightBackground.alpha(0.64f), LightBackground.alpha(0.97f), LightBorder.alpha(0.42f)),
    glassPill = GlassStyle(8.dp, 1.4f, Color.White.alpha(0.6f), Color.White.alpha(0.94f), Color.Black.alpha(0.1f)),
    glassPage = GlassStyle(21.dp, 1.8f, LightBackground.alpha(0.5f), LightBackground, Color.Transparent, 0.dp),
    pillText = Color(0xFF0D1117),
    pillSub = Color(0xFF0D1117).alpha(0.84f),
    pillShadow = Color.Black.alpha(0.18f),
)

val DarkColors = AppColors(
    isDark = true,
    background = DarkBackground,
    foreground = Color(0xFFF2F5F8),
    card = Color(0xFF12171A),
    primary = Color(0xFF5197C6),
    onPrimary = Color(0xFF05080A),
    secondary = Color(0xFF212628),
    muted = Color(0xFF212629),
    mutedForeground = Color(0xFF81878A),
    accent = Color(0xFF3A3F42),
    border = DarkBorder,
    input = Color(0x26FFFFFF),
    destructive = Color(0xFFFF6467),
    amber = Color(0xFFFBBF24),
    amberStrong = Color(0xFFFBBF24),
    emerald = Color(0xFF34D399),
    brandBlue = Color(0xFF3EA6E6),
    glassPanel = GlassStyle(20.dp, 1.6f, DarkBackground.alpha(0.58f), Color(0xF512171A), Color.White.alpha(0.044f)),
    glassControl = GlassStyle(12.dp, 1f, DarkBackground.alpha(0.58f), Color(0xF512171A), DarkBorder),
    glassCard = GlassStyle(24.dp, 1f, DarkBackground.alpha(0.68f), Color(0xFF12171A), Color.White.alpha(0.082f)),
    glassSheet = GlassStyle(18.dp, 1.55f, Color(0x9412171A), Color(0xF712171A), Color.White.alpha(0.044f)),
    glassPill = GlassStyle(8.dp, 1.4f, Color(0x8C10141A), Color(0xF012171A), Color.White.alpha(0.08f)),
    glassPage = GlassStyle(21.dp, 1.8f, DarkBackground.alpha(0.6f), DarkBackground, Color.Transparent, 0.dp),
    pillText = Color(0xFFEEF3F8),
    pillSub = Color(0xFFEEF3F8).alpha(0.84f),
    pillShadow = Color.Black.alpha(0.35f),
)

private val DarkModemPage = Color(0xFF070A0C)

/** In dark mode the background and page glass take [DarkModemPage], or transparent when Nacho backdrop is active. */
fun AppColors.forModem(): AppColors = this

val LocalAppColors = staticCompositionLocalOf { LightColors }
val LocalGlassMaterial = staticCompositionLocalOf { GlassMaterialMode.SOLID }
val LocalLiquidOpacity = staticCompositionLocalOf { 0.78f }
val LocalNachoBgActive = staticCompositionLocalOf { true }

/**
 * One static font file per weight rather than the variable font: phones that ignore the
 * weight axis (MIUI) render all text in its default, ExtraLight 200.
 */
val NunitoSans = FontFamily(
    Font(R.font.nunito_sans_400, FontWeight(400)),
    Font(R.font.nunito_sans_500, FontWeight(500)),
    Font(R.font.nunito_sans_600, FontWeight(600)),
    Font(R.font.nunito_sans_700, FontWeight(700)),
)

/** The system monospace. */
val Mono = FontFamily.Monospace

/** Text styles in use, 10 to 24 sp. */
object AppType {
    val xs = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(400), fontSize = 12.sp, lineHeight = 16.sp)
    val xsMedium = xs.copy(fontWeight = FontWeight(500))
    val xsSemibold = xs.copy(fontWeight = FontWeight(600))
    val sm = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(400), fontSize = 14.sp, lineHeight = 20.sp)
    val smMedium = sm.copy(fontWeight = FontWeight(500))
    val smSemibold = sm.copy(fontWeight = FontWeight(600))
    val base = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(400), fontSize = 16.sp, lineHeight = 24.sp)
    val baseBold = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(700), fontSize = 16.sp, lineHeight = 20.sp, letterSpacing = (-0.4).sp)
    val lg = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(600), fontSize = 18.sp, lineHeight = 28.sp)
    val xl = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(700), fontSize = 20.sp, lineHeight = 28.sp, letterSpacing = (-0.3).sp)
    val xxl = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(700), fontSize = 24.sp, lineHeight = 32.sp, letterSpacing = (-0.4).sp)
    val px11 = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(500), fontSize = 11.sp, lineHeight = 16.sp)
    val px10 = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(500), fontSize = 10.sp, lineHeight = 14.sp)
    val mono = TextStyle(fontFamily = Mono, fontWeight = FontWeight(400), fontSize = 13.sp, lineHeight = 19.sp, fontFeatureSettings = "tnum")
    val monoSm = TextStyle(fontFamily = Mono, fontWeight = FontWeight(500), fontSize = 12.sp, lineHeight = 16.sp)
    val monoXs = TextStyle(fontFamily = Mono, fontWeight = FontWeight(600), fontSize = 11.sp, lineHeight = 16.sp)
    /** 12 sp medium capitals, wider tracking. */
    val label = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(500), fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.6.sp)

    // Aliases of the sizes above, used by the screens.
    val display = xxl
    val title = xl
    val heading = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(700), fontSize = 16.sp, lineHeight = 22.sp)
    val body = sm
    val bodyStrong = smSemibold
    val small = xs
    val smallStrong = xsSemibold
    val caption = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(600), fontSize = 11.sp, lineHeight = 14.sp)
    val number = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(600), fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")
}

@Composable
fun AppTheme(
    mode: ThemeMode,
    accent: NachoAccent = NachoAccent.INDIGO,
    material: GlassMaterialMode = GlassMaterialMode.SOLID,
    nachoBg: Boolean = true,
    liquidOpacity: Float = 0.78f,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val primaryCol = Color(if (dark) accent.darkHex else accent.lightHex)
    val baseColors = if (dark) DarkColors else LightColors
    val isLiquid = material == GlassMaterialMode.LIQUID
    val op = liquidOpacity.coerceIn(0.35f, 0.92f)

    // Refined frosted glass (now named "液态玻璃") & crisp solid card translucency over Nachoneko backdrop.
    val cardBg = when {
        nachoBg && dark -> if (isLiquid) Color(0xFF111626).copy(alpha = op) else Color(0xE8121722)
        nachoBg && !dark -> if (isLiquid) Color.White.copy(alpha = (op + 0.08f).coerceAtMost(0.95f)) else Color(0xF2FFFFFF)
        !nachoBg && isLiquid && dark -> Color(0xFF111626).copy(alpha = (op + 0.08f).coerceAtMost(0.94f))
        !nachoBg && isLiquid && !dark -> Color.White.copy(alpha = (op + 0.10f).coerceAtMost(0.96f))
        else -> baseColors.card
    }
    val panelBlur = 12.dp
    val panelSat = 1.15f
    val borderCol = if (dark) primaryCol.copy(alpha = 0.22f) else primaryCol.copy(alpha = 0.18f)
    val panelTint = if (isLiquid) {
        if (dark) Color(0xFF101524).copy(alpha = (op * 0.58f).coerceIn(0.28f, 0.78f))
        else Color.White.copy(alpha = (op * 0.65f).coerceIn(0.32f, 0.84f))
    } else {
        if (dark) Color(0xEB121726) else Color(0xF0FFFFFF)
    }
    val sheetTint = if (isLiquid) {
        if (dark) Color(0xFF111626).copy(alpha = (op + 0.06f).coerceIn(0.45f, 0.92f))
        else Color.White.copy(alpha = (op + 0.08f).coerceIn(0.50f, 0.95f))
    } else {
        if (dark) Color(0xF5111626) else Color(0xF7FFFFFF)
    }

    val colors = baseColors.copy(
        background = if (dark) Color(0xFF0A0D16) else Color(0xFFF6F8FC),
        foreground = if (dark) Color(0xFFF8FAFC) else Color(0xFF0F172A),
        mutedForeground = if (dark) Color(0xFFCBD5E1) else Color(0xFF334155),
        card = cardBg,
        primary = primaryCol,
        brandBlue = primaryCol,
        border = borderCol,
        glassPanel = GlassStyle(
            blur = panelBlur,
            saturation = panelSat,
            tint = panelTint,
            solid = if (dark) Color(0xEB121726) else Color(0xF0FFFFFF),
            border = if (dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.55f),
        ),
        glassCard = GlassStyle(
            blur = 10.dp,
            saturation = 1.1f,
            tint = cardBg,
            solid = cardBg,
            border = borderCol,
        ),
        glassSheet = GlassStyle(
            blur = 12.dp,
            saturation = 1.15f,
            tint = sheetTint,
            solid = if (dark) Color(0xF5111626) else Color(0xF7FFFFFF),
            border = borderCol,
        ),
        glassPage = GlassStyle(
            blur = 10.dp,
            saturation = 1.1f,
            tint = if (dark) Color(0xFF0B0F1A).copy(alpha = if (isLiquid) (op * 0.85f).coerceIn(0.35f, 0.85f) else 0.72f)
            else Color(0xFFF1F5FD).copy(alpha = if (isLiquid) (op * 0.88f).coerceIn(0.40f, 0.88f) else 0.78f),
            solid = if (dark) Color(0xF00B0F1A) else Color(0xF2F1F5FD),
            border = Color.Transparent,
            borderWidth = 0.dp,
        ),
    )
    // Material components (ripples, text selection) use the same palette.
    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.primary, onPrimary = colors.onPrimary, background = if (dark) Color(0xFF0A0D16) else Color(0xFFEEF2FB), onBackground = colors.foreground,
            surface = colors.card, onSurface = colors.foreground, surfaceVariant = colors.muted, onSurfaceVariant = colors.mutedForeground,
            outline = colors.border, outlineVariant = colors.border, error = colors.destructive, surfaceContainer = colors.card,
            surfaceContainerLow = colors.card, surfaceContainerHigh = colors.card, surfaceContainerHighest = colors.muted, scrim = Color.Black,
        )
    } else {
        lightColorScheme(
            primary = colors.primary, onPrimary = colors.onPrimary, background = Color(0xFFEEF2FB), onBackground = colors.foreground,
            surface = colors.card, onSurface = colors.foreground, surfaceVariant = colors.muted, onSurfaceVariant = colors.mutedForeground,
            outline = colors.border, outlineVariant = colors.border, error = colors.destructive, surfaceContainer = colors.card,
            surfaceContainerLow = colors.card, surfaceContainerHigh = colors.card, surfaceContainerHighest = colors.muted, scrim = Color.Black,
        )
    }
    val typography = Typography(
        bodyLarge = AppType.base, bodyMedium = AppType.sm, bodySmall = AppType.xs, titleLarge = AppType.xl, titleMedium = AppType.heading,
        titleSmall = AppType.smSemibold, labelLarge = AppType.smSemibold, labelMedium = AppType.xsSemibold, labelSmall = AppType.caption,
        headlineSmall = AppType.xxl,
    )
    CompositionLocalProvider(
        LocalAppColors provides colors,
        LocalGlassMaterial provides material,
        LocalLiquidOpacity provides op,
        LocalNachoBgActive provides nachoBg,
    ) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}

val appColors: AppColors
    @Composable get() = LocalAppColors.current
