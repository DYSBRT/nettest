package com.efira.app.modem.qc

/** A kernel thermal mitigation for the modem (a cooling device): current and maximum level. */
data class Mitigation(val name: String, val level: Int, val max: Int)

/** A modem-side temperature, °C. */
data class ModemTemperature(val name: String, val celsius: Double)

/**
 * What limits the transmitter (root, Qualcomm): the SAR state the phone set (QMI SAR DSI index; 0 is none in the
 * usual tables), and the modem's thermal mitigations and temperatures from the kernel thermal framework (cooling
 * devices modem_pa, modem_pa_fr1, modem_tj…; zones *pa*, modem-*, mdm-*, xo_therm).
 */
class TxLimits(val sarState: Int?, val mitigations: List<Mitigation>, val temperatures: List<ModemTemperature>) {
    /** Mitigations active now. */
    val active: List<Mitigation> get() = mitigations.filter { it.level > 0 }

    companion object {
        /** Root shell script whose output [parse] reads: the modem's thermal zones and cooling devices per line. */
        const val SCRIPT =
            "for z in /sys/class/thermal/thermal_zone*; do t=\$(cat \$z/type 2>/dev/null); " +
                "case \"\$t\" in *pa*|*modem*|*mdm*|xo_therm) echo \"Z \$t \$(cat \$z/temp 2>/dev/null)\";; esac; done; " +
                "for c in /sys/class/thermal/cooling_device*; do t=\$(cat \$c/type 2>/dev/null); " +
                "case \"\$t\" in modem*|*mmw*) echo \"C \$t \$(cat \$c/cur_state 2>/dev/null) \$(cat \$c/max_state 2>/dev/null)\";; esac; done"

        fun parse(shell: String, sar: QmiReply?): TxLimits {
            val temperatures = ArrayList<ModemTemperature>()
            val mitigations = ArrayList<Mitigation>()
            for (line in shell.lines()) {
                val parts = line.trim().split(Regex("\\s+"))
                when (parts.getOrNull(0)) {
                    "Z" -> {
                        val milli = parts.getOrNull(2)?.toLongOrNull() ?: continue
                        // Absent sensors read −273 °C or garbage, like the mmWave modules' (none on these phones).
                        if (milli < 0 || milli > 150_000 || parts[1].contains("mmw", ignoreCase = true)) continue
                        temperatures += ModemTemperature(parts[1], milli / 1000.0)
                    }
                    "C" -> {
                        val level = parts.getOrNull(2)?.toIntOrNull() ?: continue
                        val max = parts.getOrNull(3)?.toIntOrNull() ?: continue
                        mitigations += Mitigation(parts[1], level, max)
                    }
                }
            }
            val state = sar?.takeIf { it.ok }?.value(0x10)?.takeIf { it.size >= 4 }?.let { QmiValue(it).u32().toInt() }
            return TxLimits(state, mitigations.distinctBy { it.name }, temperatures.distinctBy { it.name })
        }
    }
}

/**
 * The modem's current policy (policyman, root, Qualcomm): the country it assumes, the technologies and bands its rules
 * allow there versus what the hardware supports, and whether the serving network is on its DSS list (LTE and NR
 * sharing a carrier).
 *
 * Bands come from policyman's saved state (EFS /policyman/persisted_items/limited_bands, an internal record dump, not
 * a published format), as seen on a Snapdragon 750G: u32 technologies at 4 (bits of the modem's sys modes: 3 GSM,
 * 5 UMTS, 9 LTE, 11 TD-SCDMA, 12 NR), LTE band bits from offset 16 (4 × u64), NR band bits from offset 120. A record
 * that doesn't fit (empty, or a band the hardware lacks) is ignored.
 */
class ModemPolicy(
    val mcc: Int?,
    val technologies: List<String>?,
    /** Bands the rules allow (null: not read); [lteCut] / [nrCut]: hardware bands they remove. */
    val lte: Set<Int>?,
    val nr: Set<Int>?,
    val lteCut: Set<Int>,
    val nrCut: Set<Int>,
    /** Whether the serving network is on the rules' DSS list (null: no list read or no network). */
    val dss: Boolean?,
    /** Rule files: name and version. */
    val rules: List<String>,
) {
    companion object {
        const val LIMITED_BANDS = "/policyman/persisted_items/limited_bands"
        const val CURRENT_MCC = "/policyman/persisted_items/current_mcc"
        const val LTE_FEATURES = "/policyman/lte_feature_restrictions.xml"
        val RULE_FILES = listOf(
            "/policyman/carrier_policy.xml", "/policyman/generic_band_restrictions.xml", "/policyman/lte_feature_restrictions.xml",
            "/policyman/hardware_band_filtering.xml", "/policyman/nr_msim_restrictions.xml", "/policyman/device_config.xml",
        )

        private val MODES = listOf(3 to "GSM", 5 to "UMTS", 9 to "LTE", 11 to "TD-SCDMA", 12 to "NR")

        fun of(
            limited: ByteArray?,
            currentMcc: ByteArray?,
            lteFeatures: String?,
            rules: Map<String, String?>,
            hardwareLte: Set<Int>,
            hardwareNr: Set<Int>,
            serving: String?,
        ): ModemPolicy {
            val mcc = currentMcc?.takeIf { it.size >= 2 }?.let { (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) }?.takeIf { it in 200..999 }
            var technologies: List<String>? = null
            var lte: Set<Int>? = null
            var nr: Set<Int>? = null
            if (limited != null && limited.size >= 184) {
                val mask = u32(limited, 4)
                technologies = MODES.filter { (bit, _) -> mask shr bit and 1 == 1L }.map { it.second }.takeIf { it.isNotEmpty() }
                val lteRead = bands(limited, 16, 4)
                val nrRead = bands(limited, 120, 4)
                // Accept only a record shaped like the Snapdragon 750G's: non-empty, within the hardware's bands.
                if (lteRead.isNotEmpty() && (hardwareLte.isEmpty() || hardwareLte.containsAll(lteRead))) lte = lteRead
                if (nrRead.isNotEmpty() && (hardwareNr.isEmpty() || hardwareNr.containsAll(nrRead))) nr = nrRead
            }
            val dssList = lteFeatures?.let { xml ->
                Regex("""<plmn_list\s+name="dss_plmns"[^>]*>([^<]*)</plmn_list>""").find(xml)?.groupValues?.get(1)
                    ?.split(Regex("\\s+"))?.filter { it.isNotBlank() }?.toSet()
            }
            val dss = if (dssList != null && serving != null) serving in dssList else null
            val names = rules.mapNotNull { (_, xml) ->
                xml ?: return@mapNotNull null
                val name = Regex("""<policy\s+name\s*=\s*"([^"]+)"""").find(xml)?.groupValues?.get(1) ?: return@mapNotNull null
                val version = Regex("""policy_ver\s*=\s*"([^"]+)"""").find(xml)?.groupValues?.get(1)
                if (version != null) "$name $version" else name
            }
            return ModemPolicy(
                mcc, technologies, lte, nr,
                lteCut = if (lte != null) hardwareLte - lte else emptySet(),
                nrCut = if (nr != null) hardwareNr - nr else emptySet(),
                dss = dss, rules = names,
            )
        }

        private fun u32(b: ByteArray, at: Int): Long = (0 until 4).fold(0L) { v, i -> v or ((b[at + i].toLong() and 0xFF) shl (8 * i)) }

        /** Bands as bits, band n at bit n − 1, over [words] little-endian u64s from [at]. */
        private fun bands(b: ByteArray, at: Int, words: Int): Set<Int> {
            val out = HashSet<Int>()
            for (word in 0 until words) for (bit in 0 until 64) {
                val index = at + word * 8 + bit / 8
                if (index < b.size && (b[index].toInt() shr (bit % 8)) and 1 == 1) out += word * 64 + bit + 1
            }
            return out
        }
    }
}
