package com.efira.app.ui.shot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.PathParser
import com.efira.app.R
import com.efira.app.ui.splash.EfiraLogo
import com.efira.app.ui.theme.DarkColors
import com.efira.app.ui.theme.LightColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The caption strip under the app's own screenshots ([Shutter]), in the theme of the shot. Drawn at the
 * screen's density: a shot is as wide as the screen, so the strip keeps its on-screen size.
 */
internal object ShotCaption {
    private const val HEIGHT_DP = 40f
    private const val SIDE_DP = 16f
    private const val LOGO_DP = 13f
    private const val TEXT_SP = 12f

    private val tilde: Path by lazy { PathParser.createPathFromPathData(EfiraLogo.TILDE) }
    private val letters: List<Path> by lazy { EfiraLogo.LETTERS.map { PathParser.createPathFromPathData(it) } }

    /**
     * Draws the strip for a shot [width] px wide, taken [at] in a [dark] or light theme; with a [moment], its time and
     * log instead.
     */
    fun draw(context: Context, width: Int, dark: Boolean, at: Long, moment: ShotMoment? = null): Bitmap {
        val density = context.resources.displayMetrics.density
        val height = (HEIGHT_DP * density).roundToInt()
        val side = SIDE_DP * density
        val colors = if (dark) DarkColors else LightColors
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // A different shade and a hairline, so the strip doesn't read as part of the app.
        canvas.drawColor((if (dark) colors.card else colors.secondary).toArgb())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = colors.border.toArgb()
        canvas.drawRect(0f, 0f, width.toFloat(), maxOf(1f, density * 0.75f), paint)

        // The logo lockup, [LOGO_DP] tall, centred vertically.
        val logoHeight = LOGO_DP * density
        val unit = logoHeight / (EfiraLogo.BOTTOM - EfiraLogo.TOP)
        val logoWidth = (EfiraLogo.RIGHT - EfiraLogo.LEFT) * unit
        canvas.save()
        canvas.translate(side, (height - logoHeight) / 2f)
        canvas.scale(unit, unit)
        canvas.translate(-EfiraLogo.LEFT, -EfiraLogo.TOP)
        paint.color = colors.foreground.toArgb()
        for (letter in letters) canvas.drawPath(letter, paint)
        val place = Matrix().apply {
            setScale(EfiraLogo.TILDE_SCALE, EfiraLogo.TILDE_SCALE)
            postTranslate(EfiraLogo.TILDE_X, EfiraLogo.TILDE_Y)
        }
        paint.color = colors.primary.toArgb()
        canvas.drawPath(Path(tilde).apply { transform(place) }, paint)
        canvas.restore()

        // Phone and time, right-aligned; ellipsized where the logo leaves too little room.
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.mutedForeground.toArgb()
            textSize = TEXT_SP * density
            typeface = runCatching { ResourcesCompat.getFont(context, R.font.nunito_sans_600) }.getOrNull()
        }
        val room = width - side * 2 - logoWidth - side
        if (room > 0f) {
            val line = if (moment != null) momentLine(context, moment, text, room) else TextUtils.ellipsize(line(context, at), text, room, TextUtils.TruncateAt.END).toString()
            val baseline = height / 2f - (text.descent() + text.ascent()) / 2f
            canvas.drawText(line, width - side - text.measureText(line), baseline, text)
        }
        return bitmap
    }

    /** "Google Pixel 9 · 4 Dec 2026, 14:03", in the phone's 12- or 24-hour format. */
    private fun line(context: Context, at: Long): String {
        val clock = if (android.text.format.DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"
        val time = SimpleDateFormat("d MMM yyyy, $clock", Locale.ENGLISH).format(Date(at))
        return "${phone()} · $time"
    }

    /**
     * "drive-test · 4 Dec 2026, 14:03:21": the log's name (the phone's for a held moment) and the moment to the second.
     * A long name is shortened in the middle, so the time stays whole.
     */
    private fun momentLine(context: Context, moment: ShotMoment, text: TextPaint, room: Float): String {
        val clock = if (android.text.format.DateFormat.is24HourFormat(context)) "HH:mm:ss" else "h:mm:ss a"
        val time = " · " + SimpleDateFormat("d MMM yyyy, $clock", Locale.ENGLISH).format(Date(moment.at))
        val name = moment.name ?: phone()
        val left = room - text.measureText(time)
        if (left <= 0f) return TextUtils.ellipsize(time.removePrefix(" · "), text, room, TextUtils.TruncateAt.END).toString()
        return TextUtils.ellipsize(name, text, left, TextUtils.TruncateAt.MIDDLE).toString() + time
    }

    /** Maker and model, the maker only once ("Google Pixel 9", "Samsung SM-S928B", not "samsung samsung …"). */
    fun phone(): String {
        val maker = Build.MANUFACTURER.orEmpty().trim().replaceFirstChar { it.uppercase() }
        val model = Build.MODEL.orEmpty().trim()
        return when {
            model.isEmpty() -> maker
            maker.isEmpty() || model.startsWith(maker, ignoreCase = true) -> model
            else -> "$maker $model"
        }
    }
}
