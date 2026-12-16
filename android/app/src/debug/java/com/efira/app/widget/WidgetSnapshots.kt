package com.efira.app.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import com.efira.app.modem.Rat
import java.io.File
import kotlin.math.roundToInt

/**
 * Debug builds only: renders a widget as the launcher would, into a PNG, without placing it or unlocking the phone. The
 * widget's views are applied as a launcher applies them, at the given size and theme, on a plain wallpaper:
 *
 *     adb shell am broadcast -n com.efira.app.debug/com.efira.app.widget.WidgetSnapshots \
 *         --es widget cell --ei w 320 --ei h 140 --ez night true
 *     adb shell run-as com.efira.app.debug cat files/widget-snapshots/cell-320x140-night.png > cell.png
 *
 * Only the shell can send it (DUMP permission in the debug manifest).
 */
class WidgetSnapshots : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra("widget") ?: "cell"
        val width = intent.getIntExtra("w", 320)
        val height = intent.getIntExtra("h", 120)
        val night = intent.getBooleanExtra("night", true)
        val views: RemoteViews = when (name) {
            "cell" -> CellWidget.views(context, width.toFloat(), height.toFloat())
            "log" -> LogWidget.views(context)
            "site" -> SiteWidget.views(context, if (intent.getBooleanExtra("sample", false)) siteSample(intent.getBooleanExtra("unknown", false)) else null)
            "speed" -> SpeedWidget.views(context, height.toFloat(), if (intent.getBooleanExtra("sample", false)) speedSample(intent.getBooleanExtra("running", false)) else null)
            "forcing" -> {
                // `--ez read true`: reads the SIM's current forcing first (read only, as the Forcing page does).
                if (intent.getBooleanExtra("read", false)) kotlinx.coroutines.runBlocking { WidgetKit.services(context).modem.force(ForcingWidget.slot(context)) }
                ForcingWidget.views(context, height.toFloat())
            }
            "signal" -> SignalWidget.views(context, width.toFloat(), height.toFloat(), if (intent.getBooleanExtra("sample", false)) sample() else null)
            else -> return
        }
        val config = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        }
        val themed = context.createConfigurationContext(config)
        val density = themed.resources.displayMetrics.density
        val w = (width * density).roundToInt()
        val h = (height * density).roundToInt()
        val frame = FrameLayout(themed)
        frame.addView(views.apply(themed, frame), FrameLayout.LayoutParams(w, h))
        frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, w, h)
        val margin = (12 * density).roundToInt()
        val bitmap = Bitmap.createBitmap(w + 2 * margin, h + 2 * margin, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(if (night) 0xFF26313B.toInt() else 0xFFB9C7D3.toInt())
        canvas.translate(margin.toFloat(), margin.toFloat())
        frame.draw(canvas)
        val folder = File(context.filesDir, "widget-snapshots").apply { mkdirs() }
        File(folder, "$name-${width}x$height${if (night) "-night" else ""}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * `--ez sample true` (site widget): a made-up site 1.2 km north-east with the cell's sector at 120°, or
     * (`--ez unknown true`) a cell missing from the files, instead of the phone's own data.
     */
    private fun siteSample(unknown: Boolean): SiteWidget.SiteView = SiteWidget.SiteView(
        at = System.currentTimeMillis(), none = null, hasFiles = true,
        site = if (unknown) null else "Main Street 22", cell = if (unknown) null else "MainSt_3", exact = true,
        distanceM = if (unknown) null else 1234.0, bearing = if (unknown) null else 47, azimuth = if (unknown) null else 240,
        off = if (unknown) null else SiteWidget.SiteView.angle(240, 227), rat = Rat.LTE, band = "B3", pci = 97, identity = "111702/31",
    )

    /**
     * `--ez sample true` (speed test): made-up results (the last test and four before it, or a [running] download)
     * instead of real ones, which would spend mobile data.
     */
    private fun speedSample(running: Boolean): SpeedWidget.SpeedView {
        val now = System.currentTimeMillis()
        fun cell(bands: List<String>, pci: Int) = com.efira.app.speedtest.TestCell(
            rat = Rat.LTE, mode = "5G NSA", slot = 0, operator = "Vodafone", band = bands.first(), nrBand = bands.lastOrNull { it.startsWith("n") },
            arfcn = 1500, pci = pci, enb = 111702, localCell = 31, cellId = null, rsrp = -88.0, sinr = 17.0, station = null, bands = bands, network = "Vodafone",
        )
        val before = listOf(
            SpeedWidget.Result(now - 3_600_000, 187e6, 31.2e6, 24.0, cell(listOf("B3", "B7"), 97)),
            SpeedWidget.Result(now - 7_400_000, 96.4e6, 12.8e6, 31.0, cell(listOf("B20"), 210)),
            SpeedWidget.Result(now - 86_400_000, 412e6, 58.0e6, 19.0, cell(listOf("B3", "B7", "n78"), 97)),
            SpeedWidget.Result(now - 90_000_000, 8.7e6, 2.1e6, 64.0, cell(listOf("B8"), 12)),
        )
        val last = SpeedWidget.Result(now - 600_000, 312e6, 48.5e6, 18.0, cell(listOf("B3", "B7", "n78"), 97))
        return if (running) {
            SpeedWidget.SpeedView(com.efira.app.speedtest.Phase.DOWNLOAD, 0.4f, 236e6, SpeedWidget.Result(now, null, null, 17.0, last.cell), null, listOf(last) + before, com.efira.app.speedtest.SpeedUnit.MBIT)
        } else {
            SpeedWidget.SpeedView(com.efira.app.speedtest.Phase.DONE, 0f, null, last, null, before, com.efira.app.speedtest.SpeedUnit.MBIT)
        }
    }

    /**
     * `--ez sample true` (level chart): a made-up last half hour, one reading per second, with a wandering level, a few
     * cell changes (two to another band) and a minute without service.
     */
    private fun sample(): List<SignalPoint> {
        val now = System.currentTimeMillis()
        val random = java.util.Random(7)
        val cells = listOf(Triple(Rat.LTE, "B3", "LTE:1500:97"), Triple(Rat.LTE, "B3", "LTE:1500:210"), Triple(Rat.LTE, "B20", "LTE:6300:12"), Triple(Rat.LTE, "B7", "LTE:3050:97"))
        var level = -92.0
        var cell = 0
        return (0 until 1800).map { second ->
            val at = now - (1800 - second) * 1000L
            if (second in 1200..1260) return@map SignalPoint(at, null, null, null, null)
            if (second % 420 == 419) cell = (cell + 1) % cells.size
            level = (level + random.nextGaussian() * 1.4 + (-95 - level) * 0.01).coerceIn(-125.0, -70.0)
            if (second in 600..800) level -= 0.08
            val (rat, band, key) = cells[cell]
            SignalPoint(at, level, rat, band, key)
        }
    }
}
