package com.efira.app.modem

import com.efira.app.modem.asn1.JoinedBlock
import com.efira.app.modem.asn1.RlcMacTree
import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import com.efira.app.modem.sec.UmtsBch

/**
 * Reassembles system information that cells send in pieces across several messages. One instance per session, fed in
 * ModemProcessor's order, so a replayed log joins the same way as the live modem.
 * - 3G: a block too long for one BCH message (TS 25.331 §8.1.1.1.4). The first segment gives the count, later ones
 *   their index; the block is complete at the last segment if none is missing. Keyed by SIM and cell, since a phone
 *   may read a neighbour's BCH in between. Snapdragon logs whole blocks itself; Shannon and MediaTek pass the raw BCH.
 * - 2G: Packet Serving Cell Data containers (TS 44.060 §11.2.17a). A container continued in the next message is
 *   finished by that message's first container. A set restarts at index 0; a piece seen without its start is dropped.
 * Messages logged twice (some modems do) change nothing. All-zero pieces (zeroed in the anonymous copy) yield nothing.
 */
class BroadcastJoiner {
    private class Joining(val parts: Array<BooleanArray?>)

    private class Open(val pd: Int, val bytes: ByteArray, val pieces: Int)

    /** Keyed by SIM, cell (UARFCN and PSC when logged) and SIB type, since segments of different blocks interleave. */
    private val segments = HashMap<List<Int?>, Joining>()
    private val containers = HashMap<Int, Open>()

    /** Blocks completed by [message]'s piece; usually none. */
    fun on(message: L3Message): List<JoinedBlock> = when {
        message.layer == L3Layer.UMTS_RRC && message.channel == "BCCH-BCH" -> umts(message)
        message.layer == L3Layer.GSM_RMAC && message.uplink == false -> gsm(message)
        else -> emptyList()
    }

    private fun umts(message: L3Message): List<JoinedBlock> {
        val out = ArrayList<JoinedBlock>()
        for (part in UmtsBch.parts(message.pdu)) {
            val key = listOf(message.sim, message.arfcn, message.pci, part.type)
            when (part.kind) {
                UmtsBch.Kind.COMPLETE -> Unit
                UmtsBch.Kind.FIRST -> segments[key] = Joining(arrayOfNulls<BooleanArray>(part.index).also { it[0] = part.bits })
                UmtsBch.Kind.SUBSEQUENT, UmtsBch.Kind.LAST -> {
                    val joining = segments[key]?.takeIf { part.index < it.parts.size } ?: continue
                    joining.parts[part.index] = part.bits
                    if (part.kind == UmtsBch.Kind.LAST) {
                        segments.remove(key)
                        val name = SIB_TYPES.getOrNull(part.type)
                        val bits = if (joining.parts.all { it != null }) joining.parts.fold(BooleanArray(0)) { all, bits -> all + bits!! } else null
                        // All zeros: segments zeroed by the anonymous copy, not a real block.
                        if (name != null && bits != null && bits.any { it }) out += JoinedBlock(name, packed(bits), joining.parts.size)
                    }
                }
            }
        }
        return out
    }

    private fun gsm(message: L3Message): List<JoinedBlock> {
        val (index, pieces) = RlcMacTree.servingCellData(message.pdu) ?: return emptyList()
        if (index == 0) containers.remove(message.sim)
        val out = ArrayList<JoinedBlock>()
        pieces.forEachIndexed { at, piece ->
            val before = containers.remove(message.sim)
            val whole = if (at == 0 && index > 0) {
                before?.takeIf { it.pd == piece.pd }?.let { Open(it.pd, it.bytes + piece.data, it.pieces + 1) } ?: return@forEachIndexed
            } else {
                Open(piece.pd, piece.data, 1)
            }
            if (piece.goesOn) {
                containers[message.sim] = whole
            } else if (whole.bytes.any { it.toInt() != 0 }) {
                // A BCCH message comes without pseudo length, protocol discriminator and skip indicator; prepend RR's.
                when (whole.pd) {
                    0 -> out += JoinedBlock("BCCH", byteArrayOf(0x06) + whole.bytes, whole.pieces)
                    1 -> out += JoinedBlock("PBCCH", whole.bytes, whole.pieces)
                }
            }
        }
        return out
    }

    private fun packed(bits: BooleanArray) = ByteArray((bits.size + 7) / 8) { octet ->
        var value = 0
        for (bit in 0 until 8) value = (value shl 1) or (if (bits.getOrElse(octet * 8 + bit) { false }) 1 else 0)
        value.toByte()
    }

    private companion object {
        /** TS 25.331 SIB-Type by number; null for the dummies and the extension type, which are not joined. */
        val SIB_TYPES: List<String?> = listOf(
            "masterInformationBlock", "systemInformationBlockType1", "systemInformationBlockType2", "systemInformationBlockType3",
            "systemInformationBlockType4", "systemInformationBlockType5", "systemInformationBlockType6", "systemInformationBlockType7",
            null, null, null, "systemInformationBlockType11", "systemInformationBlockType12", "systemInformationBlockType13",
            "systemInformationBlockType13-1", "systemInformationBlockType13-2", "systemInformationBlockType13-3", "systemInformationBlockType13-4",
            "systemInformationBlockType14", "systemInformationBlockType15", "systemInformationBlockType15-1", "systemInformationBlockType15-2",
            "systemInformationBlockType15-3", "systemInformationBlockType16", "systemInformationBlockType17", "systemInformationBlockType15-4",
            "systemInformationBlockType18", "schedulingBlock1", "schedulingBlock2", "systemInformationBlockType15-5", "systemInformationBlockType5bis", null,
        )
    }
}
