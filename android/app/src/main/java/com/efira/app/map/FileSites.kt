package com.efira.app.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.efira.app.R
import com.efira.app.core.CellFiles
import com.efira.app.core.CellTech
import com.efira.app.core.Operator
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Sites from the imported cell files for the modem map (MapEngine.setFileSites), each with a technology chip. */
object FileSites {
    /**
     * Sites of enabled files that have any of [techs]: `f` the file's index in [files], `s` the site's index in its
     * file, `c` the colour, `t` the technologies shown, `k` 1 for a 2G/3G-only site.
     */
    fun geoJson(files: List<CellFiles.Entry>, techs: Int): String {
        val out = StringBuilder(64 + files.sumOf { (it.data?.sites?.size ?: 0) * 110 })
        out.append("""{"type":"FeatureCollection","features":[""")
        var first = true
        files.forEachIndexed { fileIndex, entry ->
            if (!entry.enabled) return@forEachIndexed
            val sites = entry.data?.sites ?: return@forEachIndexed
            sites.forEachIndexed { siteIndex, site ->
                val shown = site.techs and techs
                if (shown == 0) return@forEachIndexed
                if (!first) out.append(',')
                first = false
                out.append("""{"type":"Feature","geometry":{"type":"Point","coordinates":[""").append(site.lon).append(',').append(site.lat)
                out.append("""]},"properties":{"f":""").append(fileIndex).append(""","s":""").append(siteIndex)
                out.append(""","c":"""").append(colorHex(site.operator)).append("""","t":""").append(shown)
                out.append(""","k":""").append(if (site.techs and CellTech.LEGACY.inv() == 0) 1 else 0).append("}}")
            }
        }
        return out.append("]}").toString()
    }

    /** Technology masks of the drawn sites; their chip images must be added to the map. */
    fun masks(files: List<CellFiles.Entry>, techs: Int): Set<Int> = buildSet {
        for (entry in files) if (entry.enabled) entry.data?.sites?.forEach { site -> (site.techs and techs).takeIf { it != 0 }?.let(::add) }
    }

    fun colorHex(operator: Operator?): String = "#%06X".format((operator?.color ?: CellFiles.OTHER_COLOR) and 0xFFFFFF)

    /** Every colour a file site can have. */
    val COLORS: List<String> = Operator.entries.map { colorHex(it) } + colorHex(null)

    /** Chip text: "2G 3G", "4G 5G". */
    fun chipText(mask: Int): String = CellTech.of(mask).joinToString(" ") { it.generation }
}

/** Bitmaps for file sites: diamonds by colour and fill, technology chips by mask and theme. */
class FileSiteImages(context: Context) {
    private val density = context.resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = runCatching { ResourcesCompat.getFont(context, R.font.nunito_sans_700) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        textSize = 10f * density
    }

    /** A 15 dp diamond (22 dp if [selected]): [hollow] has a dark centre in a coloured ring, else a white ring. */
    fun diamond(hex: String, hollow: Boolean, selected: Boolean = false): Bitmap {
        val size = (if (selected) 22f else 15f) * density
        val side = ceil(size).toInt()
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val middle = side / 2f
        val reach = middle - 1.2f * density
        val path = Path().apply {
            moveTo(middle, middle - reach)
            lineTo(middle + reach, middle)
            lineTo(middle, middle + reach)
            lineTo(middle - reach, middle)
            close()
        }
        val color = android.graphics.Color.parseColor(hex)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
        }
        if (hollow) {
            canvas.drawPath(path, fill.apply { this.color = 0xE60B0F12.toInt() })
            canvas.drawPath(path, ring.apply { this.color = color; strokeWidth = 2.6f * density })
        } else {
            canvas.drawPath(path, fill.apply { this.color = color })
            canvas.drawPath(path, ring.apply { this.color = android.graphics.Color.WHITE; strokeWidth = 1.6f * density })
        }
        return bitmap
    }

    /** The technology chip shown under a site. */
    fun chip(mask: Int, dark: Boolean): Bitmap {
        val text = FileSites.chipText(mask)
        val width = ceil(textPaint.measureText(text) / density) + 2 * PADDING_X
        val bitmap = Bitmap.createBitmap(ceil(width * density).toInt(), ceil(HEIGHT * density).toInt(), Bitmap.Config.ARGB_8888)
        bitmap.density = (density * 160).roundToInt()
        val canvas = Canvas(bitmap)
        val plate = if (dark) 0xD112171A.toInt() else 0xD1FFFFFF.toInt()
        val ink = if (dark) 0xFFF2F5F8.toInt() else 0xFF04080C.toInt()
        canvas.drawRoundRect(RectF(0f, 0f, width * density, HEIGHT * density), 4f * density, 4f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = plate })
        canvas.drawText(text, PADDING_X * density, BASELINE * density, textPaint.apply { color = ink })
        return bitmap
    }

    companion object {
        private const val HEIGHT = 15f
        private const val BASELINE = 11f
        private const val PADDING_X = 4f

        fun diamondId(hex: String, hollow: Boolean, selected: Boolean = false) = "file-site:" + (if (selected) "sel:" else "") + (if (hollow) "old:" else "") + hex
        fun chipId(mask: Int, dark: Boolean) = "file-techs:$mask:" + if (dark) "dark" else "light"
    }
}
