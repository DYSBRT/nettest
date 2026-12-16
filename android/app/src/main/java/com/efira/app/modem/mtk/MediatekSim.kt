package com.efira.app.modem.mtk

import com.efira.app.modem.shizuku.ShellSim

/**
 * Read-only SIM access through a MediaTek modem's restricted SIM access command (3GPP TS 27.007 `+CRSM`), for the files
 * [ShellSim] reads: with root, the helper's AT channel reaches the card of the SIM that channel's modem side serves.
 *
 * On a Helio A22 (MT6761) the card's files read by path under 3F00 and the USIM's under 3F007FFF, without a logical
 * channel (`+CRSM: 144, 0, "…"`). GET RESPONSE returns the full FCP only with no length requested (P3 0): asking for
 * 15 bytes cut EF.LOCI's 30 at 15, losing the file size.
 */
internal class MediatekSim(private val at: (String) -> String) : ShellSim.Card {
    override fun send(fileId: Int, command: Int, p1: Int, p2: Int, p3: Int, path: String): ByteArray? {
        val length = if (command == GET_RESPONSE) 0 else p3
        val reply = runCatching { at("AT+CRSM=$command,$fileId,$p1,$p2,$length,,\"$path\"") }.getOrNull() ?: return null
        return answer(reply)
    }

    companion object {
        private const val GET_RESPONSE = 192

        private val CRSM = Regex("""\+CRSM:\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*"?([0-9A-Fa-f]*)"?)?""")

        /** `+CRSM: <sw1>,<sw2>[,"<response>"]` as the card's answer: response, then status bytes; null without it. */
        fun answer(reply: String): ByteArray? {
            val match = CRSM.find(reply) ?: return null
            val sw1 = match.groupValues[1].toIntOrNull()?.takeIf { it in 0..255 } ?: return null
            val sw2 = match.groupValues[2].toIntOrNull()?.takeIf { it in 0..255 } ?: return null
            val hex = match.groupValues[3].let { if (it.length % 2 == 0) it else it.dropLast(1) }
            val data = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            return data + byteArrayOf(sw1.toByte(), sw2.toByte())
        }
    }
}
