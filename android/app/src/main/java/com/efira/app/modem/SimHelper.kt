package com.efira.app.modem

import android.app.PendingIntent
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.telephony.SubscriptionInfo
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Telephony calls that need shell privileges, run as the shell user via app_process from the app's own APK
 * ([SimControl] starts it through root's `su 2000` or Shizuku): lists eSIM profiles and switches between them. The
 * switch reports through a PendingIntent, which `service call` can't pass, so this process wraps its own binder in one
 * (Android delivers to any sender; it need not be a system record).
 *
 * `esims` prints `esim|subId|cardId|port|slot|satelliteOnly|apps|name` per profile (apps 0: applications disabled or
 * unknown); `switch cardId subId port` prints `result|code|detailedCode` (EuiccManager codes, 0 = success; port -1
 * lets Android choose). Failures print `error|…`.
 */
object SimHelper {
    private const val CALLER = "com.android.shell"
    private const val ISUB = "com.android.internal.telephony.ISub"
    private const val EUICC = "com.android.internal.telephony.euicc.IEuiccController"
    private const val SENDER = "android.content.IIntentSender"
    private const val DETAILED_CODE = "android.telephony.euicc.extra.EMBEDDED_SUBSCRIPTION_DETAILED_CODE"

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            when (args.firstOrNull()) {
                "esims" -> esims()
                "switch" -> switch(args[1].toInt(), args[2].toInt(), args[3].toInt())
                else -> println("error|usage: esims | switch cardId subId port")
            }
        } catch (e: Throwable) {
            val cause = (e as? InvocationTargetException)?.targetException ?: e
            println("error|${cause.javaClass.simpleName}: ${cause.message.orEmpty().replace('\n', ' ')}")
        }
        System.out.flush()
        // Binder threads would keep the process alive.
        exitProcess(0)
    }

    /** Returns a system service as its AIDL interface, for calling the interface's methods by reflection. */
    private fun service(name: String, interfaceName: String): Any {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, name) as? IBinder
            ?: error("no service $name")
        return Class.forName("$interfaceName\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder) ?: error("no $interfaceName")
    }

    private fun esims() {
        val sub = service("isub", ISUB)
        val methods = Class.forName(ISUB).methods.filter { it.name == "getAvailableSubscriptionInfoList" }
        // Android 11+: package and feature ID; earlier: package only.
        val list = (methods.firstOrNull { it.parameterCount == 2 }?.invoke(sub, CALLER, null) ?: methods.first { it.parameterCount == 1 }.invoke(sub, CALLER)) as? List<*>
        for (info in list.orEmpty().filterIsInstance<SubscriptionInfo>()) {
            if (!info.isEmbedded) continue
            val port = runCatching { SubscriptionInfo::class.java.getMethod("getPortIndex").invoke(info) as Int }.getOrDefault(0)
            // A satellite-only (non-terrestrial) profile is not a SIM to switch to.
            val satellite = runCatching { SubscriptionInfo::class.java.getMethod("isOnlyNonTerrestrialNetwork").invoke(info) as Boolean }.getOrDefault(false)
            val apps = runCatching { SubscriptionInfo::class.java.getMethod("areUiccApplicationsEnabled").invoke(info) as Boolean }.getOrDefault(false)
            val name = (info.displayName?.toString().orEmpty().ifEmpty { info.carrierName?.toString().orEmpty() }).replace('|', '/').replace('\n', ' ')
            println("esim|${info.subscriptionId}|${if (android.os.Build.VERSION.SDK_INT >= 29) info.cardId else -1}|$port|${info.simSlotIndex}|${if (satellite) 1 else 0}|${if (apps) 1 else 0}|$name")
        }
    }

    private fun switch(cardId: Int, subId: Int, port: Int) {
        val controller = service("econtroller", EUICC)
        val sendCode = Class.forName("$SENDER\$Stub").getDeclaredField("TRANSACTION_send").apply { isAccessible = true }.getInt(null)
        val done = CountDownLatch(1)
        var code = Int.MIN_VALUE
        var detailed = 0
        // IIntentSender.send(int code, in Intent intent, …): only the code and the intent's extras are read.
        val sender = object : Binder() {
            init {
                attachInterface(null, SENDER)
            }

            override fun onTransact(transaction: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (transaction != sendCode) return super.onTransact(transaction, data, reply, flags)
                data.enforceInterface(SENDER)
                code = data.readInt()
                if (data.readInt() != 0) detailed = runCatching { Intent.CREATOR.createFromParcel(data).getIntExtra(DETAILED_CODE, 0) }.getOrDefault(0)
                done.countDown()
                return true
            }
        }
        val senderClass = Class.forName(SENDER)
        val target = Class.forName("$SENDER\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, sender)
        val callback = PendingIntent::class.java.getDeclaredConstructor(senderClass).apply { isAccessible = true }.newInstance(target)
        val number = Int::class.javaPrimitiveType
        if (port >= 0) {
            Class.forName(EUICC).getMethod("switchToSubscriptionWithPort", number, number, number, String::class.java, PendingIntent::class.java)
                .invoke(controller, cardId, subId, port, CALLER, callback)
        } else {
            Class.forName(EUICC).getMethod("switchToSubscription", number, number, String::class.java, PendingIntent::class.java)
                .invoke(controller, cardId, subId, CALLER, callback)
        }
        if (!done.await(110, TimeUnit.SECONDS)) {
            println("error|no answer from the eUICC")
            return
        }
        println("result|$code|$detailed")
    }
}
