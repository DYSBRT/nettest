package com.efira.app.modem.shizuku

import android.app.ActivityManager
import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import com.efira.app.R
import com.efira.app.modem.NrMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.lang.reflect.Modifier

/**
 * A Galaxy's NR mode (NSA, SA, or both) through One UI's own telephony service; Android has no API for it. Firmwares
 * have one of two forms: per SIM slot, or per phone, which then acts only on the mobile data SIM.
 */
internal class SamsungNrMode(private val gate: Gate) {
    /** One UI's telephony service, and whether its mode is per slot (else per phone); null without one. */
    private val service: Pair<Remote, Boolean>? by lazy {
        runCatching {
            val telephony = gate.remote(SERVICE, INTERFACE) ?: return@runCatching null
            when {
                // Per slot: get takes the slot; set takes the slot, the mode, a flag and the caller.
                telephony.has(GET, 1) && telephony.has(SET, 4) -> telephony to true
                telephony.has(GET, 0) && telephony.has(SET, 1) -> telephony to false
                else -> null
            }
        }.getOrNull()
    }

    val available: Boolean get() = service != null

    /**
     * Radio-related calls of One UI's telephony service with parameter types, for the debug archive: they vary by One
     * UI version. Empty without the service.
     */
    fun calls(): String = runCatching {
        Hidden.lift()
        Class.forName(INTERFACE).methods.filter { call -> OF_THE_RADIO.containsMatchIn(call.name) }.sortedBy { it.name }
            .joinToString("; ") { call -> call.name + call.parameterTypes.joinToString(", ", "(", ")") { it.simpleName } }
    }.getOrDefault("")

    /** A SIM's mode; null where the phone doesn't say (also while One UI holds another mode during a call). */
    fun read(sim: Sim, dataSubId: Int): NrMode? {
        val (telephony, bySlot) = service ?: return null
        if (!bySlot && sim.subId != dataSubId) return null
        val number = runCatching { if (bySlot) telephony.call(GET, sim.slot) else telephony.call(GET) }.getOrNull() as? Int ?: return null
        return NrMode.entries.firstOrNull { NUMBERS[it] == number }
    }

    /** Sets the mode; throws a [Refusal] without the control, for a SIM it doesn't act on, or when One UI refuses. */
    fun set(sim: Sim, dataSubId: Int, mode: NrMode) {
        val (telephony, bySlot) = service ?: throw Refusal(Remark(R.string.shizuku_samsung_no_mode))
        if (!bySlot && sim.subId != dataSubId) throw Refusal(Remark(R.string.shizuku_samsung_data_sim))
        val number = NUMBERS.getValue(mode)
        val taken = if (bySlot) telephony.call(SET, sim.slot, number, false) else telephony.call(SET, number)
        if (taken == false) throw Refusal(Remark(R.string.shizuku_samsung_mode_refused))
    }

    private companion object {
        const val SERVICE = "isemtelephony"
        const val INTERFACE = "com.android.internal.telephony.ISemTelephony"
        const val GET = "getNrMode"
        const val SET = "setNrMode"

        /** One UI's own numbers for the modes. */
        val NUMBERS = mapOf(NrMode.BOTH to 0, NrMode.NSA to 1, NrMode.SA to 2)

        /** Call names [calls] lists: NR mode, bands, network modes and types, raw requests to the modem. */
        val OF_THE_RADIO = Regex("NrMode|Band|NetworkMode|NetworkType|OemRil|RadioAccess", RegexOption.IGNORE_CASE)
    }
}

/**
 * Samsung's own band selection (the service mode page behind *#2263#, or a hidden settings page on newer One UI). Its
 * band picks hold on Exynos and Snapdragon Galaxies, some of which ignore Android's radio interface. Only Samsung apps
 * may start the page, so the workarounds are tried in order: root; the shell user through Shizuku (granting it the
 * page's permission); Samsung's telecom, which starts any intent sent to it; briefly becoming the assistant.
 */
object SamsungBandMenu {
    private class Page(val component: ComponentName, val extras: Bundle = Bundle())

    /** The service mode page behind *#2263#, then One UI 6's hidden network settings, then their older package. */
    private val PAGES = listOf(
        Page(ComponentName("com.sec.android.RilServiceModeApp", "com.sec.android.RilServiceModeApp.ServiceModeApp"), Bundle().apply { putString("keyString", "2263") }),
        Page(ComponentName("com.samsung.android.app.telephonyui", "com.samsung.android.app.telephonyui.hiddennetworksetting.MainActivity")),
        Page(ComponentName("com.samsung.hiddennetworksetting", "com.samsung.hiddennetworksetting.MainActivity")),
    )

    private fun pages(context: Context): List<Page> =
        if (!Build.MANUFACTURER.equals("samsung", ignoreCase = true)) emptyList()
        else PAGES.filter { page -> runCatching { context.packageManager.getPackageInfo(page.component.packageName, 0) }.isSuccess }

    /** True on a Samsung phone that has the menu. */
    fun available(context: Context): Boolean = pages(context).isNotEmpty()

    /** Opens the menu; throws a [Refusal] with each method's error if none worked. [shizuku]: Shizuku is usable. */
    internal suspend fun open(context: Context, shizuku: Boolean) = withContext(Dispatchers.IO) {
        val said = ArrayList<String>()
        for (page in pages(context)) {
            val intent = Intent().setComponent(page.component).putExtras(page.extras)
            val ways = listOfNotNull<Pair<String, suspend () -> Unit>>(
                // Root needs no one's permission (rooted phones usually have no Shizuku).
                ("Root" to suspend { asRoot(page) }).takeIf { com.efira.app.modem.qc.RootShell.access.value == com.efira.app.modem.qc.RootAccess.GRANTED },
                ("Shizuku" to suspend { asShell(intent) }).takeIf { shizuku },
                // A broadcast gets no reply, so it counts as done once sent; tried for the first page only.
                ("Telecom" to suspend { context.sendBroadcast(Intent(TELECOM_ACTION).putExtra(TELECOM_INTENT, intent)) }).takeIf { page === PAGES.first() },
                ("Assist" to suspend { asAssistant(context, page) }).takeIf { shizuku },
            )
            for ((name, open) in ways) {
                try {
                    open()
                    return@withContext
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    said += "$name: " + failure.message.orEmpty().ifBlank { failure.javaClass.simpleName }
                }
            }
        }
        val words = if (said.any { DENIED in it }) R.string.shizuku_samsung_menu_denied else R.string.shizuku_samsung_menu_missing
        throw Refusal(Remark(R.string.shizuku_details, Remark(words), said.joinToString(" / ")))
    }

    // ── As root ──

    private fun asRoot(page: Page) {
        val extras = page.extras.keySet().joinToString("") { key -> " --es $key '${page.extras.getString(key)}'" }
        val said = com.efira.app.modem.qc.RootShell.run("am start -n '${page.component.flattenToString()}'$extras 2>&1")?.out.orEmpty()
        if ("Error" in said || "Exception" in said || DENIED in said || "Starting:" !in said) {
            throw IllegalStateException(said.lineSequence().firstOrNull { "Error" in it || "Exception" in it || DENIED in it }?.trim() ?: said.trim().take(160).ifEmpty { "no answer from am" })
        }
    }

    // ── As the shell user ──

    private fun asShell(intent: Intent) {
        // The activity service checks the start's package against the calling user: Shizuku's is the shell (root too).
        val activities = ShizukuGate.remote(Context.ACTIVITY_SERVICE, "android.app.IActivityManager", calledBy = SHELL_PACKAGE)
            ?: throw IllegalStateException("the phone has no activity service")
        try {
            start(activities, intent)
        } catch (denied: SecurityException) {
            // The page requires Samsung's "keystring" permission from its caller; the shell may grant it to itself.
            val given = runCatching {
                val packages = ShizukuGate.remote("package", "android.content.pm.IPackageManager", calledBy = SHELL_PACKAGE) ?: throw denied
                packages.call("grantRuntimePermission", SHELL_PACKAGE, KEYSTRING_PERMISSION)
            }
            if (given.isFailure) throw denied
            start(activities, intent)
        }
    }

    private fun start(activities: Remote, intent: Intent) {
        // Only the intent is set; the rest stays unset ([laidOut]). Android 10 has the call under its older name.
        val call = STARTS.firstOrNull(activities::has) ?: throw NoSuchCall(STARTS.first())
        val result = activities.call(call, intent) as Int
        if (result in STARTED) return
        // The activity service's name for the error, where this Android exposes its result names.
        val name = runCatching {
            ActivityManager::class.java.fields.firstOrNull { field ->
                field.name.startsWith("START_") && !field.name.startsWith("START_FLAG") && Modifier.isStatic(field.modifiers) && field.type == Integer.TYPE && field.getInt(null) == result
            }?.name
        }.getOrNull()
        throw when {
            name == "START_PERMISSION_DENIED" || result == PERMISSION_DENIED -> SecurityException("$DENIED: the start came back with $result")
            name == "START_CLASS_NOT_FOUND" || result == NO_SUCH_CLASS -> IllegalStateException("the phone has no such page ($result)")
            name == "START_INTENT_NOT_RESOLVED" || result == NOTHING_TAKES_IT -> IllegalStateException("nothing takes the intent ($result)")
            else -> IllegalStateException("the start came back with ${name ?: "an error"} ($result)")
        }
    }

    // ── As the assistant ──

    private suspend fun asAssistant(context: Context, page: Page) {
        // Read through the shell, as it is written: an unreadable setting must not pass for an unset one.
        val before = ShizukuShell.run("settings get secure $ASSISTANT")
        ShizukuShell.run("settings put secure $ASSISTANT ${page.component.flattenToShortString()}")
        try {
            val search = context.getSystemService(SearchManager::class.java) ?: throw IllegalStateException("the phone has no search service")
            try {
                Hidden.lift()
                Remote(search) { context.packageName }.call("launchAssist", page.extras)
            } catch (failure: Exception) {
                // The assist key does the same.
                runCatching { ShizukuShell.run("input keyevent ${KeyEvent.KEYCODE_ASSIST}") }.getOrElse { throw failure }
            }
            delay(ASSIST_START_MS)
        } finally {
            withContext(NonCancellable) {
                ShizukuShell.run(if (before == "null") "settings delete secure $ASSISTANT" else "settings put secure $ASSISTANT ${before.asShellWord()}")
            }
        }
    }

    private const val TELECOM_ACTION = "com.samsung.server.telecom.USER_SELECT_WIFI_SERVICE_CALL"
    private const val TELECOM_INTENT = "extra_call_intent"
    private const val KEYSTRING_PERMISSION = "com.sec.android.app.hiddenmenu.permission.KEYSTRING"
    private const val ASSISTANT = "assistant"
    private const val ASSIST_START_MS = 500L

    /** The activity service's calls that start an activity for a named package, newest first. */
    private val STARTS = listOf("startActivityWithFeature", "startActivity")

    /** Results ActivityManager counts as some kind of start, then its error codes. */
    private val STARTED = 0..99
    private const val PERMISSION_DENIED = -94
    private const val NO_SUCH_CLASS = -92
    private const val NOTHING_TAKES_IT = -91

    /** How a refusal reads in Android's messages. */
    private const val DENIED = "Permission Denial"
}
