package com.efira.app.modem.shizuku

import com.efira.app.R
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Restarts the radio for changes the modem applies only then: a modem reboot where supported, else one SIM's radio off
 * and on (the other SIM stays up), else airplane mode briefly.
 */
internal class RadioRestart(
    private val radio: PhoneRadio,
    private val log: (String) -> Unit = {},
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Reboots the modem. Returns null if it did, else a remark on the fallback used (SIM radio or airplane mode). */
    suspend fun modem(sim: Sim): Remark? {
        val rebooted = try {
            radio.rebootModem(sim.slot)
        } catch (failure: NoSuchCall) {
            false
        }
        if (rebooted) return null
        simRadio(sim)
        return Remark(R.string.shizuku_reboot_radio)
    }

    /** Cycles one SIM's radio, falling back to airplane mode. Returns true when airplane mode was used. */
    suspend fun simRadio(sim: Sim): Boolean {
        try {
            ownRadio(sim)
            return false
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            log("SIM ${sim.number}'s radio was not switched off and on (${failure.message}): airplane mode instead")
        }
        airplane()
        return true
    }

    /** Airplane mode on briefly. */
    suspend fun airplane() = withContext(NonCancellable) {
        radio.setAirplaneMode(true)
        try {
            pause(OFF_MS)
        } finally {
            radio.setAirplaneMode(false)
        }
    }

    private suspend fun ownRadio(sim: Sim) {
        val on = radio.radioOn(sim.subId) ?: throw Refusal(Remark(R.string.shizuku_no_sim_radio))
        if (!on) throw Refusal(Remark(R.string.shizuku_sim_radio_off))
        radio.setRadio(sim.subId, false)
        // Runs to the end even if the caller is cancelled: the radio must not be left off.
        withContext(NonCancellable) {
            val deadline = clock() + WAIT_MS
            // Android turns the radio off only after the SIM's data and IMS are torn down (9 to 31 s). An "on" sent
            // earlier counts as already done, and the late "off" would stick.
            var wentOff = false
            while (clock() < deadline) {
                if (radio.radioOn(sim.subId) == false) {
                    wentOff = true
                    break
                }
                pause(POLL_MS)
            }
            pause(OFF_MS)
            // Turn on, again whenever it reads off; done once it has read on for SETTLE_MS.
            var onSince: Long? = null
            while (true) {
                val now = clock()
                when (radio.radioOn(sim.subId)) {
                    false -> {
                        radio.setRadio(sim.subId, true)
                        wentOff = true
                        onSince = null
                    }
                    true -> if (onSince == null) {
                        // A radio that never read off may still be turning off: send "on" anyway.
                        if (!wentOff) radio.setRadio(sim.subId, true)
                        onSince = now
                    }
                    null -> {
                        radio.setRadio(sim.subId, true)
                        return@withContext
                    }
                }
                if (onSince != null && now - onSince >= SETTLE_MS) return@withContext
                if (now >= deadline) {
                    radio.setRadio(sim.subId, true)
                    if (radio.radioOn(sim.subId) == false) throw Refusal(Remark(R.string.shizuku_radio_not_on))
                    return@withContext
                }
                pause(POLL_MS)
            }
        }
    }

    private companion object {
        /** How long the radio stays off. */
        const val OFF_MS = 2_500L
        const val POLL_MS = 500L

        /** A radio that reads on this long is taken to stay on. */
        const val SETTLE_MS = 3_000L

        /** Total time allowed for going off and back on. */
        const val WAIT_MS = 90_000L
    }
}
