package com.efira.app.modem.shizuku

import com.efira.app.modem.qc.ModemInfoReads
import com.efira.app.modem.qc.SimFiles
import com.efira.app.modem.qc.Suci
import com.efira.app.modem.qc.SuciScheme

/**
 * Reads SIM files without root, as the shell user, through telephony's carrier-privileged card access: the same files
 * the Qualcomm path reads over QMI (DF.5GS ones included), plus the card's last registration locations. MF files
 * (ICCID, EF.DIR) go through telephony's file command; USIM files too where the radio accepts it without the
 * application, else over a logical channel to the USIM (Snapdragon radios need that). Read-only. Missing files are skipped; telephony refusing a call
 * (no Shizuku, no permission) is thrown to the caller.
 */
internal object ShellSim {
    /** The card as telephony exposes it to a carrier-privileged caller. */
    fun interface Card {
        /** Telephony's file command (file, command, P1–P3, path); the answer ends with the two status bytes. */
        fun send(fileId: Int, command: Int, p1: Int, p2: Int, p3: Int, path: String): ByteArray?

        /** Opens a logical channel to application [aid]; null when the card or the radio refuses. */
        fun open(aid: String): Channel? = null
    }

    /** A logical channel to one of the card's applications; closing it releases it on the card. */
    interface Channel : AutoCloseable {
        /**
         * Sends one APDU (ISO 7816-4: 0xA4 SELECT, 0xB0 READ BINARY; [cla] without the channel bits); the answer ends
         * with the two status bytes.
         */
        fun apdu(instruction: Int, p1: Int, p2: Int, p3: Int, data: String, cla: Int = 0x00): ByteArray?
    }

    /** Reads through [gate]. The root shell opens no channel on Android 13+, as that request carries a binder. */
    fun read(subId: Int, gate: Gate = ShizukuGate): SimFiles? = read(object : Card {
        override fun send(fileId: Int, command: Int, p1: Int, p2: Int, p3: Int, path: String) = ShellCalls.simIo(subId, fileId, command, p1, p2, p3, path, gate)

        override fun open(aid: String): Channel? {
            val channel = ShellCalls.openChannel(subId, aid, gate) ?: return null
            return object : Channel {
                override fun apdu(instruction: Int, p1: Int, p2: Int, p3: Int, data: String, cla: Int) = ShellCalls.channelApdu(subId, channel, instruction, p1, p2, p3, data, gate, cla)

                override fun close() {
                    runCatching { ShellCalls.closeChannel(subId, channel, gate) }
                }
            }
        }
    })

    /**
     * The card's files; null when it answered none of them. Throws with the card's last answer when telephony forwarded
     * the commands but nothing came back, so the reason can be reported.
     */
    fun read(card: Card): SimFiles? {
        lastAnswer = null
        var iccid = transparent(card, ModemInfoReads.EF_ICCID, MASTER)
        var dir = records(card, ModemInfoReads.EF_DIR, MASTER)
        // The USIM path this radio accepts: the one where EF.IMSI is found.
        val home = USIM_PATHS.firstOrNull { shape(card, ModemInfoReads.EF_IMSI, it) != null }
        // Else a channel to the USIM, by its AID from EF.DIR or by the common USIM AID prefix (MediaTek's radio on
        // Android 8 rejects file commands without the application and returns no EF.DIR either).
        val usim = SimFiles.ofContents(null, dir, null, emptyMap())?.apps?.firstOrNull { it.kind == "USIM" }?.aid ?: USIM_AID_START
        val channel = if (home == null) runCatching { card.open(usim.uppercase()) }.getOrNull() else null
        try {
            if (channel != null) {
                // MF files through the channel too, by path from the MF.
                if (iccid == null) iccid = runCatching { selected(channel, "%04X".format(ModemInfoReads.EF_ICCID)) }.getOrNull()
                if (dir.isEmpty()) dir = runCatching { selectedRecords(channel, "%04X".format(ModemInfoReads.EF_DIR)) }.getOrDefault(emptyList())
            }
            fun own(fileId: Int, under: String = ""): ByteArray? = when {
                home != null -> transparent(card, fileId, home + under)
                channel != null -> runCatching { selected(channel, USIM_ADF + under + "%04X".format(fileId)) }.getOrNull()
                else -> null
            }
            val sim = SimFiles.ofContents(
                iccidFile = iccid,
                dir = dir,
                // The ATR comes from the reader, not a file.
                atr = null,
                usim = ModemInfoReads.simFiles.associateWith { own(it) } + ModemInfoReads.fiveGsFiles.associateWith { own(it, DF_5GS) },
                locations = SimFiles.locations(own(EF_LOCI), own(EF_PSLOCI), own(EF_EPSLOCI), own(EF_5GS3GPPLOCI, DF_5GS)),
                ecc = when {
                    home != null -> emergencyCodes(card, home)
                    channel != null -> runCatching { selectedRecords(channel, USIM_ADF + "%04X".format(ModemInfoReads.EF_ECC), MOST_ECC) }.getOrDefault(emptyList())
                    else -> emptyList()
                },
            ) ?: return lastAnswer?.let { throw java.io.IOException("the card answered none of its files (last: $it)") }
            if (sim.suci != Suci.BY_SIM) return sim
            return sim.copy(cardSuci = runCatching { cardSuci(card, channel, sim.apps.firstOrNull { it.kind == "USIM" }?.aid ?: usim) }.getOrNull())
        } finally {
            channel?.close()
        }
    }

    /** GET IDENTITY ([SimFiles.cardSuci]) on the USIM channel already open, else on one opened for it. */
    private fun cardSuci(card: Card, open: Channel?, aid: String): SuciScheme? {
        val channel = open ?: card.open(aid.uppercase()) ?: return null
        try {
            return SimFiles.cardSuci { cla, ins, p1, p2, p3 -> channel.apdu(ins, p1, p2, p3, "", cla) }
        } finally {
            if (channel !== open) channel.close()
        }
    }

    /** The last answer to a failed command, to explain why nothing was read. */
    @Volatile
    private var lastAnswer: String? = null

    // ── Telephony's file command ────────────────────────────────────────

    /** File size, structure and record length from telephony's description (a GSM-style 15-byte response). */
    private class Shape(val size: Int, val linear: Boolean, val recordLength: Int)

    private fun shape(card: Card, fileId: Int, path: String): Shape? {
        val answer = payload(card.send(fileId, GET_RESPONSE, 0, 0, RESPONSE_LENGTH, path)) ?: return null
        // Some radios (MediaTek) pass the UICC's FCP template through unchanged.
        if (answer.firstOrNull()?.toInt()?.and(0xFF) == 0x62) {
            recordShape(answer)?.let { (length, count) -> return Shape(length * count, linear = true, recordLength = length) }
            return fileSize(answer)?.let { Shape(it, linear = false, recordLength = 0) }
        }
        if (answer.size < 4) return null
        val size = ((answer[2].toInt() and 0xFF) shl 8) or (answer[3].toInt() and 0xFF)
        val structure = answer.getOrNull(13)?.toInt()?.and(0xFF) ?: 0
        return Shape(size, structure == 1 || structure == 3, answer.getOrNull(14)?.toInt()?.and(0xFF) ?: 0)
    }

    /** A transparent file's bytes, read 255 at a time; null when the card lacks the file or refuses to read it. */
    private fun transparent(card: Card, fileId: Int, path: String, known: Shape? = shape(card, fileId, path)): ByteArray? {
        val shape = known?.takeIf { !it.linear && it.size > 0 } ?: return null
        return chunks(shape.size) { offset, length -> payload(card.send(fileId, READ_BINARY, offset shr 8, offset and 0xFF, length, path)) }
    }

    /** A linear file's records, in order, at most [most]. */
    private fun records(card: Card, fileId: Int, path: String, most: Int = MOST_RECORDS, known: Shape? = shape(card, fileId, path)): List<ByteArray> {
        val shape = known?.takeIf { it.linear && it.recordLength > 0 } ?: return emptyList()
        return (1..minOf(shape.size / shape.recordLength, most)).mapNotNull { number -> payload(card.send(fileId, READ_RECORD, number, ABSOLUTE, shape.recordLength, path)) }
    }

    /**
     * EF.ECC as [SimFiles.emergencyNumbers] takes it: the USIM's records, or a GSM SIM's transparent list cut into its
     * 3-byte codes (the old GSM directory some radios map the USIM to may hold either).
     */
    private fun emergencyCodes(card: Card, path: String): List<ByteArray> {
        val shape = shape(card, ModemInfoReads.EF_ECC, path) ?: return emptyList()
        if (shape.linear) return records(card, ModemInfoReads.EF_ECC, path, MOST_ECC, shape)
        val list = transparent(card, ModemInfoReads.EF_ECC, path, shape) ?: return emptyList()
        return (0 until list.size / 3).map { list.copyOfRange(it * 3, it * 3 + 3) }
    }

    // ── A logical channel ───────────────────────────────────────────────

    /** Selects and reads a transparent file by path from the MF ("7FFF6F07" is under the channel's application). */
    private fun selected(channel: Channel, path: String): ByteArray? {
        val description = payload(channel.apdu(SELECT, SELECT_BY_PATH, SELECT_FCP, path.length / 2, path)) ?: return null
        val size = fileSize(description)?.takeIf { it > 0 } ?: return null
        return chunks(size) { offset, length -> payload(channel.apdu(READ_BINARY, offset shr 8, offset and 0xFF, length, "")) }
    }

    /** Selects a linear file by path from the MF and reads it record by record, at most [most]. */
    private fun selectedRecords(channel: Channel, path: String, most: Int = MOST_RECORDS): List<ByteArray> {
        val description = payload(channel.apdu(SELECT, SELECT_BY_PATH, SELECT_FCP, path.length / 2, path)) ?: return emptyList()
        val (length, count) = recordShape(description) ?: return emptyList()
        return (1..minOf(count, most)).mapNotNull { number -> payload(channel.apdu(READ_RECORD, number, ABSOLUTE, length, "")) }
    }

    /** Record length and count from the FCP (tag 82: descriptor, coding, 2-byte record length, count). */
    private fun recordShape(description: ByteArray): Pair<Int, Int>? {
        if (description.size < 2 || (description[0].toInt() and 0xFF) != 0x62) return null
        var o = 2
        while (o + 2 <= description.size) {
            val tag = description[o].toInt() and 0xFF
            val length = description[o + 1].toInt() and 0xFF
            if (o + 2 + length > description.size) break
            if (tag == 0x82 && length >= 5 && (description[o + 2].toInt() and 0x07) == 2) {
                val record = ((description[o + 4].toInt() and 0xFF) shl 8) or (description[o + 5].toInt() and 0xFF)
                return record to (description[o + 6].toInt() and 0xFF)
            }
            o += 2 + length
        }
        return null
    }

    /** A transparent file's size from the FCP template 62 (tag 80 size, tag 82 file kind); null for other kinds. */
    private fun fileSize(description: ByteArray): Int? {
        if (description.size < 2 || (description[0].toInt() and 0xFF) != 0x62) return null
        var o = 2
        var size: Int? = null
        while (o + 2 <= description.size) {
            val tag = description[o].toInt() and 0xFF
            val length = description[o + 1].toInt() and 0xFF
            if (o + 2 + length > description.size) break
            // File descriptor low bits: 1 transparent, 2 linear, 6 cyclic.
            if (tag == 0x82 && length >= 1 && (description[o + 2].toInt() and 0x07) != 1) return null
            if (tag == 0x80 && length >= 2) size = ((description[o + 2].toInt() and 0xFF) shl 8) or (description[o + 3].toInt() and 0xFF)
            o += 2 + length
        }
        return size
    }

    /** Reads [size] bytes (capped at the longest SIM list) 255 at a time. */
    private fun chunks(size: Int, read: (offset: Int, length: Int) -> ByteArray?): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val most = minOf(size, MOST_BYTES)
        while (out.size() < most) {
            val part = read(out.size(), minOf(255, most - out.size())) ?: break
            if (part.isEmpty()) break
            out.write(part)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    /** The answer without its two status bytes; null unless the status is success (90 xx, 91 xx). */
    private fun payload(answer: ByteArray?): ByteArray? {
        if (answer == null || answer.size < 2) {
            lastAnswer = if (answer == null) "no answer" else "%02X".format(answer.firstOrNull() ?: 0)
            return null
        }
        val status = answer[answer.size - 2].toInt() and 0xFF
        if (status == 0x90 || status == 0x91) return answer.copyOfRange(0, answer.size - 2)
        lastAnswer = "%02X%02X".format(status, answer[answer.size - 1].toInt() and 0xFF)
        return null
    }

    private const val MASTER = "3F00"

    /** USIM paths for the file command: the ADF, or the old GSM directory that some radios map to the USIM. */
    private val USIM_PATHS = listOf("3F007FFF", "3F007F20")

    /** The prefix of every USIM AID (ETSI RID + 3GPP USIM code); a SELECT by it finds the card's USIM. */
    private const val USIM_AID_START = "A0000000871002"

    /** On a channel: the channel's application. */
    private const val USIM_ADF = "7FFF"
    private const val DF_5GS = "5FC0"

    private const val EF_LOCI = 0x6F7E
    private const val EF_PSLOCI = 0x6F73
    private const val EF_EPSLOCI = 0x6FE3
    private const val EF_5GS3GPPLOCI = 0x4F01

    // TS 102 221 command codes as telephony's file command takes them (same as ISO 7816-4).
    private const val READ_BINARY = 176
    private const val READ_RECORD = 178
    private const val GET_RESPONSE = 192
    private const val RESPONSE_LENGTH = 15

    /** READ RECORD mode: absolute record number. */
    private const val ABSOLUTE = 4

    private const val SELECT = 0xA4

    /** SELECT by path from the MF, returning the FCP. */
    private const val SELECT_BY_PATH = 0x08
    private const val SELECT_FCP = 0x04

    /** No SIM list is longer (EF.OPLMNwAcT with 200 networks is 1000 bytes). */
    private const val MOST_BYTES = 4096
    private const val MOST_RECORDS = 8

    /** EF.ECC records read at most, as over QMI. */
    private const val MOST_ECC = ModemInfoReads.ECC_RECORDS
}
