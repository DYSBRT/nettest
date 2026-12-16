package com.efira.app.modem

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.efira.app.MainActivity
import com.efira.app.R
import com.efira.app.EfiraApp
import com.efira.app.core.CustomCarrierMode
import com.efira.app.core.EnglishOnly
import com.efira.app.core.TrafficPuller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Foreground service that keeps reading the modem in the background once the modem page has been opened, so the log
 * goes on and the root helpers stay up between visits. Runs until [ACTION_STOP] or task removal.
 */
class ModemService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    @Volatile
    private var shown = ""
    @Volatile
    private var shownAt = 0L
    private var awake: PowerManager.WakeLock? = null
    /** The foreground service type the service runs with now; see [type]. */
    private var applied = 0

    private val monitor: ModemMonitor get() = (application as EfiraApp).services.modem

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(EnglishOnly.wrap(newBase))
    }

    @SuppressLint("WakelockTimeout") // held while the service runs; end() and onDestroy() release it
    override fun onCreate() {
        super.onCreate()
        channel()
        applied = type()
        ServiceCompat.startForeground(this, NOTIFICATION, notification(getString(R.string.modem_service_reading), null), applied)
        // A partial wake lock while reading: with the screen off the CPU would sleep between readings and leave gaps in
        // the log. A foreground service's wake lock holds in Doze too.
        awake = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "efira:modem")
            ?.apply { setReferenceCounted(false); acquire() }
        monitor.resume()
        // The monitor reads only while its state is collected. Off the main thread: the notification text is built for
        // every reading.
        watching = scope.launch(Dispatchers.Default) { monitor.state.collect(::show) }
        scope.launch(Dispatchers.Default) { com.efira.app.widget.ModemWidgets.follow(this@ModemService, (application as EfiraApp).services) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            end()
            runCatching { getSystemService(ActivityManager::class.java)?.appTasks?.forEach { it.finishAndRemoveTask() } }
            val keepBg = (applicationContext as EfiraApp).services.settings.keepBackgroundOnExit.value
            if (!keepBg) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(0)
                }, 150L)
            }
            return START_NOT_STICKY
        }
        retype()
        // Runs the widget's speed test here, with the modem read meanwhile, so the result carries the cell.
        if (intent?.action == ACTION_SPEED_TEST) (application as EfiraApp).services.speedTests.start()
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Install a downloaded update now; the launcher kills the process shortly.
        (application as EfiraApp).services.updater.taskRemoved()
        end()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        sleep()
        scope.cancel()
        com.efira.app.widget.ModemWidgets.stopped(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun end() {
        TrafficPuller.stopAll()
        watching?.cancel()
        monitor.halt()
        sleep()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * The foreground service type that keeps location in the background along with the readings (it goes into the log
     * with them). Android 14 and later take location only while a location permission is granted, so it's added then.
     * Android 10–13 check no permission for it, and without it they hand no location to a service in the background:
     * 0 there means "no type", not the manifest's.
     */
    private fun type(): Int = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
            val located = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                .any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or (if (located) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        }
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        else -> 0
    }

    /**
     * Takes location in once it was granted after the service started (Android 14+): each [start] comes here. Android
     * allows that only with the app in front; otherwise the service keeps its type until the next start.
     */
    private fun retype() {
        val type = type()
        if (type == applied) return
        runCatching { ServiceCompat.startForeground(this, NOTIFICATION, notification(getString(R.string.modem_service_reading), null), type) }
            .onSuccess {
                applied = type
                // The next reading puts the cell back into the notification.
                shown = ""
                shownAt = 0L
            }
    }

    /** Releases the wake lock once nothing is read any more. */
    private fun sleep() {
        awake?.takeIf { it.isHeld }?.release()
        awake = null
    }

    /**
     * Updates the native Super Island / Live Update notification from [state]:
     * - Respects user-configured refresh interval (1s..10s) and skips while screen is off
     * - Collapsed Super Island: Left = Carrier combo badge (e.g. N41+N28), Right = Total BW (e.g. 130MHz)
     * - Expanded card: Shows ALL carriers with user-selected fields (Band/BW, ARFCN/PCI, RSRP, SINR, MIMO)
     * - Zero-change deduplication: skips notify() whenever displayed content is unchanged
     */
    private fun show(state: ModemState) {
        val settings = (application as EfiraApp).services.settings
        val now = System.currentTimeMillis()
        val intervalMs = settings.islandIntervalMs.value.toLong().coerceIn(1000L, 10_000L)
        if (now - shownAt < intervalMs) return
        if (getSystemService(PowerManager::class.java)?.isInteractive == false) return
        val data = dataSlot()
        val sim = state.sims.firstOrNull { it.sim.slot == data }
            ?: state.sims.firstOrNull { it.primary != null } ?: state.sims.firstOrNull()

        val islandOn = settings.islandEnabled.value
        val leftMode = settings.islandLeftMode.value
        val summary = sim?.let(::buildCarrierSummary)
        val combo = summary?.first ?: (sim?.sim?.mode?.takeIf { it != NetworkMode.NONE }?.label ?: "5G")
        val totalBw = summary?.second ?: "--MHz"
        val useSplitBadge = leftMode == com.efira.app.core.IslandLeftMode.CARRIER_BADGE
        val primaryCell = sim?.primary?.cell
        val rightParts = buildList {
            if (settings.islandRightCombo.value) add(combo)
            if (settings.islandRightBw.value && !totalBw.contains("--")) add(totalBw)
            if (settings.islandRightRsrp.value) primaryCell?.rsrp?.let { add(String.format(Locale.ROOT, "%.0fdBm", it)) }
            if (settings.islandRightSinr.value) primaryCell?.sinr?.let { add(String.format(Locale.ROOT, "%.0fdB", it)) }
        }
        val rightChip = rightParts.ifEmpty { listOf(if (useSplitBadge && !totalBw.contains("--")) totalBw else combo) }
            .joinToString(" ")
            .replace('-', '\u2212')

        val carrierBase = sim?.let { simTitle(it, settings) }?.ifEmpty { null }
            ?: getString(if (state.waiting) R.string.modem_service_reading else R.string.modem_no_service_title)
        val title = if (summary != null && !totalBw.contains("--")) "$carrierBase · $totalBw" else carrierBase

        val carrierLines = sim?.let { buildAllCarrierLines(it, settings) }.orEmpty()
        val text = carrierLines.firstOrNull() ?: sim?.let(::cellLine)
        val expandedText = if (carrierLines.size > 1) carrierLines.joinToString("\n") else text

        val runs = monitor.session.value?.meta?.startedAt?.takeIf { it > 0 }?.let { logTime(now - it) }
        val which = sim?.takeIf { state.sims.size > 1 }?.let { getString(R.string.modem_sim, it.sim.slot + 1) }
        val head = listOfNotNull(which, runs).joinToString(" · ").ifEmpty { null }

        val sig = "$islandOn|$useSplitBadge|$combo|$rightChip|$title|$expandedText|$head"
        if (sig == shown) return
        shown = sig
        shownAt = now

        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(
                NOTIFICATION,
                notification(title, text, head, expandedText, islandOn, useSplitBadge, combo, rightChip),
            )
        }
    }

    /** Respects user's CustomCarrierMode (AUTO / CUSTOM / HIDDEN). */
    private fun simTitle(sim: ResolvedSim, settings: com.efira.app.core.Settings): String {
        val mode = sim.sim.mode.takeIf { it != NetworkMode.NONE }?.label
        val carrier = when (settings.customCarrierMode.value) {
            CustomCarrierMode.AUTO -> sim.operator?.title ?: sim.sim.carrier.ifEmpty { null }
            CustomCarrierMode.CUSTOM -> settings.customCarrierText.value.trim().ifEmpty { sim.operator?.title ?: sim.sim.carrier.ifEmpty { null } }
            CustomCarrierMode.HIDDEN -> null
        }
        return listOfNotNull(mode, carrier).joinToString(" · ")
    }

    /** Returns (comboText like "N41+N28", totalBwText like "130MHz") across all active carriers on this SIM. */
    private fun buildCarrierSummary(sim: ResolvedSim): Pair<String, String>? {
        val cells = allActiveCarriers(sim)
        if (cells.isEmpty()) return null
        val counts = LinkedHashMap<String, Int>()
        var totalKhz = 0
        for (c in cells) {
            val b = c.bandName?.uppercase(Locale.ROOT) ?: continue
            counts[b] = (counts[b] ?: 0) + 1
            val bw = c.bandwidthKhz ?: 0
            if (bw > 0) totalKhz += bw
        }
        if (counts.isEmpty()) return null
        val combo = buildString {
            for ((b, cnt) in counts) {
                if (isNotEmpty()) append('+')
                append(b)
                if (cnt == 2) append('C')
                else if (cnt > 2) append('x').append(cnt)
            }
        }
        val bwStr = formatBwKhz(totalKhz)
        return combo to bwStr
    }

    /** Deduplicated list of PCell + all active SCells (never repeats same RAT + ARFCN). */
    private fun allActiveCarriers(sim: ResolvedSim): List<RadioCell> {
        val out = ArrayList<RadioCell>()
        val seen = HashSet<String>()
        fun addCell(c: RadioCell?) {
            if (c == null) return
            val key = if (c.arfcn != null) "${c.rat}:${c.arfcn}" else "${c.rat}:${c.bandName}:${c.pci}"
            if (seen.add(key)) out.add(c)
        }
        addCell(sim.primary?.cell)
        for (sec in sim.secondary) addCell(sec.cell)
        return out
    }

    private fun formatBwKhz(khz: Int): String {
        if (khz <= 0) return "--MHz"
        return if (khz % 1000 == 0) "${khz / 1000}MHz" else String.format(Locale.ROOT, "%.1fMHz", khz / 1000.0)
    }

    /** Builds one clean line per carrier, respecting the user's power-saving field checkboxes. */
    private fun buildAllCarrierLines(sim: ResolvedSim, settings: com.efira.app.core.Settings): List<String> {
        val cells = allActiveCarriers(sim)
        if (cells.isEmpty()) return emptyList()
        val showBandBw = settings.islandShowBandBw.value
        val showArfcnPci = settings.islandShowArfcnPci.value
        val showRsrp = settings.islandShowRsrp.value
        val showSinr = settings.islandShowSinr.value
        val showMimo = settings.islandShowMimoMod.value
        val nrDiags = sim.sim.diag?.nr.orEmpty()
        val lteDiags = sim.sim.diag?.carriers.orEmpty()

        return cells.mapIndexed { idx, c ->
            buildList {
                if (showBandBw) {
                    val b = c.bandName ?: c.rat.name
                    val bw = c.bandwidthKhz?.takeIf { it > 0 }?.let { formatBwKhz(it) }
                    add(if (bw != null) "$b $bw" else b)
                }
                if (showArfcnPci) {
                    val ap = c.arfcn?.let { a -> c.pci?.let { "$a / $it" } ?: "$a" } ?: c.pci?.let { "PCI $it" }
                    if (ap != null) add(ap)
                }
                if (showRsrp) {
                    c.rsrp?.let { add(String.format(Locale.ROOT, "%.0f dBm", it)) }
                }
                if (showSinr) {
                    c.sinr?.let { add(String.format(Locale.ROOT, "SINR %.0f", it)) }
                }
                if (showMimo) {
                    if (c.rat == Rat.NR) {
                        val nd = nrDiags.firstOrNull { d ->
                            (c.pci != null && d.pci == c.pci) || (c.arfcn != null && d.arfcn == c.arfcn.toLong())
                        } ?: nrDiags.getOrNull(idx)
                        val lyr = nd?.layers?.let { Math.round(it).toInt() }?.takeIf { it > 0 }
                            ?: nd?.maxLayers?.takeIf { it > 0 }
                        val mod = nd?.modulation?.takeIf { it.isNotBlank() }
                        val info = listOfNotNull(lyr?.let { "${it}L" }, mod).joinToString(" ")
                        if (info.isNotEmpty()) add(info)
                    } else if (c.rat == Rat.LTE) {
                        val ld = lteDiags.firstOrNull { d ->
                            (c.pci != null && d.pci == c.pci)
                        } ?: lteDiags.getOrNull(idx)
                        val lyr = ld?.layers?.let { Math.round(it).toInt() }?.takeIf { it > 0 }
                        val mod = ld?.modulation?.takeIf { it.isNotBlank() }
                        val info = listOfNotNull(lyr?.let { "${it}L" }, mod).joinToString(" ")
                        if (info.isNotEmpty()) add(info)
                    }
                }
            }.ifEmpty { listOfNotNull(c.bandName) }.joinToString(" · ").replace('-', '\u2212')
        }
    }

    /** Crisp single-line carrier-combo badge icon for the left side of the Android 17 / HyperOS 4 Live Update island. */
    private fun buildCarrierBadgeIcon(combo: String): Icon? = runCatching {
        val clean = combo.trim().uppercase(Locale.ROOT).ifEmpty { "5G" }
        val h = 72
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = when {
                clean.length <= 4 -> 42f
                clean.length <= 7 -> 38f
                else -> 32f
            }
        }
        val textW = p.measureText(clean)
        val w = (textW + 20f).toInt().coerceIn(72, 280)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val fm = p.fontMetrics
        val cy = h / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(clean, w / 2f, cy, p)
        Icon.createWithBitmap(bmp)
    }.getOrNull()

    /** The SIM's cell, "B3 1600 / 72 · −102 dBm · SINR 7" (plus the NR leg next to LTE); "No service" without one. */
    private fun cellLine(sim: ResolvedSim): String? {
        val cell = sim.primary?.cell ?: return getString(R.string.modem_no_service_title).takeIf { sim.sim.mode == NetworkMode.NONE }
        return buildList {
            add(listOfNotNull(cell.bandName, cell.arfcn?.let { arfcn -> cell.pci?.let { "$arfcn / $it" } ?: "$arfcn" }).joinToString(" "))
            cell.rsrp?.let { add(String.format(Locale.ROOT, "%.0f dBm", it)) }
            cell.sinr?.let { add(String.format(Locale.ROOT, "SINR %.0f", it)) }
            sim.secondary.firstOrNull { it.cell.rat == Rat.NR }?.cell?.let { nr -> add(listOfNotNull(nr.bandName, nr.rsrp?.let { String.format(Locale.ROOT, "%.0f dBm", it) }).joinToString(" ")) }
        }.joinToString(" · ").replace('-', '\u2212')
    }

    /** Slot of the mobile-data SIM, asked of Android at most every [DATA_SLOT_MS] (readings come twice a second). */
    private fun dataSlot(): Int? {
        val now = System.currentTimeMillis()
        if (now - dataSlotAt > DATA_SLOT_MS) {
            dataSlotAt = now
            dataSlotNow = runCatching { SimControl.dataSlot(this) }.getOrNull()
        }
        return dataSlotNow
    }
    private var dataSlotNow: Int? = null
    private var dataSlotAt = 0L

    /** How long a log has run, in whole minutes: "25 min", "1 h 5 min". */
    private fun logTime(ms: Long): String {
        val minutes = (ms / 60_000).coerceAtLeast(0)
        return if (minutes < 60) getString(R.string.modem_service_minutes, minutes) else getString(R.string.modem_service_hours, minutes / 60, minutes % 60)
    }

    /**
     * Builds the native Android 17 / HyperOS 4 Live Update Super Island notification.
     */
    private fun notification(
        title: String,
        text: String?,
        head: String? = null,
        expanded: CharSequence? = null,
        islandOn: Boolean = true,
        useSplitBadge: Boolean = false,
        combo: String = "5G",
        rightChip: String = "",
    ): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ModemService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val chId = if (islandOn) CHANNEL_ISLAND else CHANNEL
        val nb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, chId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val badgeIcon = if (islandOn && useSplitBadge) buildCarrierBadgeIcon(combo) else null
        if (badgeIcon != null) {
            nb.setSmallIcon(badgeIcon)
        } else {
            nb.setSmallIcon(R.drawable.ic_signal_full)
        }
        nb.setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.modem_service_stop), stop).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSubText(head)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(if (islandOn) Notification.CATEGORY_PROGRESS else Notification.CATEGORY_SERVICE)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            nb.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (expanded != null) {
            nb.setStyle(Notification.BigTextStyle().bigText(expanded))
        }
        if (islandOn) {
            val extras = android.os.Bundle().apply {
                putBoolean("android.requestPromotedOngoing", true)
                if (rightChip.isNotEmpty()) putString("android.shortCriticalText", rightChip)
            }
            nb.addExtras(extras)
            // Also invoke native Android 16/17 APIs via reflection for full compatibility
            runCatching {
                nb.javaClass.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType).invoke(nb, true)
            }
            if (rightChip.isNotEmpty()) {
                runCatching {
                    nb.javaClass.getMethod("setShortCriticalText", String::class.java).invoke(nb, rightChip)
                }
            }
        }
        return nb.build()
    }

    private fun channel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.modem_service_channel), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
        }
        if (manager.getNotificationChannel(CHANNEL_ISLAND) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ISLAND, "5G/4G 载波超级岛 (实时动态)", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            )
        }
    }

    companion object {
        private const val CHANNEL = "modem"
        private const val CHANNEL_ISLAND = "modem_live_island"
        private const val NOTIFICATION = 7
        private const val DATA_SLOT_MS = 5_000L
        /** Stops reading; sent by the notification and the log widget. */
        internal const val ACTION_STOP = "com.efira.app.modem.STOP"

        /** Sent by the speed test widget: starts the service if needed, and a speed test. */
        internal const val ACTION_SPEED_TEST = "com.efira.app.modem.SPEED_TEST"

        /**
         * Same as [ACTION_STOP]: reading and its log end (the next start begins a new log), the root helpers quit, and
         * the app closes.
         */
        fun exit(context: Context) {
            val app = context.applicationContext as EfiraApp
            TrafficPuller.stopAll()
            app.services.modem.halt()
            runCatching { context.stopService(Intent(context, ModemService::class.java)) }
            runCatching { context.getSystemService(ActivityManager::class.java)?.appTasks?.forEach { it.finishAndRemoveTask() } }
            if (!app.services.settings.keepBackgroundOnExit.value) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(0)
                }, 150L)
            }
        }

        /**
         * Starts background reading once the modem page opens; repeat calls only take in a location permission granted
         * since.
         */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ModemService::class.java)) }
        }
    }
}
