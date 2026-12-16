package com.efira.app.modem

import com.efira.app.modem.asn1.AsnNode
import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message

/**
 * Cell properties that no measurement log carries, taken from passing signalling (root, Qualcomm). For now only the
 * uplink cyclic prefix, from SIB2 or a handover command's target cell. In memory only, keyed per SIM.
 */
class BroadcastTracker(private val decode: (L3Message) -> AsnNode?) {
    /** Keyed by [key]; true = the extended prefix. */
    private val extended = HashMap<String, Boolean>()

    /** Snapshot: [key] → whether the cell's uplink uses the extended cyclic prefix. */
    @Synchronized
    fun uplinkPrefixes(): Map<String, Boolean> = HashMap(extended)

    /** True when the message changed what is known. */
    @Synchronized
    fun on(message: L3Message): Boolean {
        if (message.layer != L3Layer.LTE_RRC) return false
        val slot = message.sim - 1
        return when (message.name) {
            "System Information" -> {
                val length = decode(message)?.find("sib2")?.find("ul-CyclicPrefixLength")?.value ?: return false
                note(key(slot, message.arfcn ?: return false, message.pci ?: return false), length)
            }
            "RRC Connection Reconfiguration" -> {
                val target = decode(message)?.find("mobilityControlInfo") ?: return false
                val length = target.find("ul-CyclicPrefixLength")?.value ?: return false
                val pci = target.children.firstOrNull { it.name == "targetPhysCellId" }?.value?.toIntOrNull() ?: return false
                // A handover on the same channel does not name it.
                val earfcn = (target.find("dl-CarrierFreq-v9e0") ?: target.find("dl-CarrierFreq"))?.value?.toIntOrNull() ?: message.arfcn ?: return false
                note(key(slot, earfcn, pci), length)
            }
            else -> false
        }
    }

    /** "len1" is the normal prefix, "len2" the extended one (TS 36.331, UL-CyclicPrefixLength). */
    private fun note(key: String, length: String): Boolean {
        val value = when (length) {
            "len1" -> false
            "len2" -> true
            else -> return false
        }
        if (extended.size >= KEPT && key !in extended) extended.clear()
        return extended.put(key, value) != value
    }

    companion object {
        private const val KEPT = 200

        fun key(slot: Int, earfcn: Int, pci: Int): String = "$slot/$earfcn/$pci"
    }
}
