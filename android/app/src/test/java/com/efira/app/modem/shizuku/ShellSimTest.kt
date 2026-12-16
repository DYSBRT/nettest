package com.efira.app.modem.shizuku

import com.efira.app.modem.qc.SimEmergencyNumber
import com.efira.app.modem.qc.SimFiles
import com.efira.app.modem.qc.SimLocation
import com.efira.app.modem.qc.SimPlmn
import com.efira.app.modem.qc.Suci
import com.efira.app.modem.qc.SuciScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** SIM file reads, one command at a time, from a fake card (made-up identities). */
class ShellSimTest {
    private fun bytes(hex: String) = hex.replace(" ", "").let { clean -> ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }

    /** A card with transparent files by path and file ID, plus EF.DIR's records; any other file is "not found". */
    private class Card(
        private val files: Map<String, ByteArray>,
        private val dir: List<ByteArray>,
        /** What a logical channel to the USIM reads, by path ("7FFF6F07"); null: the card offers no channel. */
        private val onChannel: Map<String, ByteArray>? = null,
        /** The answer to GET IDENTITY on a channel, without the status bytes; null: the card refuses it. */
        private val identity: ByteArray? = null,
        /** Linear files' records by path and file ID, as [files] names them. */
        private val linear: Map<String, List<ByteArray>> = emptyMap(),
    ) : ShellSim.Card {
        val asked = ArrayList<String>()
        var opened: String? = null
        var closed = 0

        override fun open(aid: String): ShellSim.Channel? {
            val reachable = onChannel ?: return null
            opened = aid
            return object : ShellSim.Channel {
                var current: ByteArray? = null

                override fun apdu(instruction: Int, p1: Int, p2: Int, p3: Int, data: String, cla: Int): ByteArray {
                    val done = byteArrayOf(0x90.toByte(), 0x00)
                    return when (instruction) {
                        0x78 -> if (cla == 0x80 && p2 == 1 && identity != null) identity + done else byteArrayOf(0x69, 0x85.toByte())
                        0xA4 -> {
                            current = reachable[data]
                            val file = current ?: return byteArrayOf(0x6A, 0x82.toByte())
                            // The FCP: a transparent file (82: 41 21), its ID (83), its size (80).
                            byteArrayOf(0x62, 0x0C, 0x82.toByte(), 0x02, 0x41, 0x21, 0x83.toByte(), 0x02, 0x6F, 0x07, 0x80.toByte(), 0x02, (file.size shr 8).toByte(), file.size.toByte()) + done
                        }
                        0xB0 -> current!!.let { it.copyOfRange((p1 shl 8) or p2, minOf(it.size, ((p1 shl 8) or p2) + p3)) } + done
                        else -> byteArrayOf(0x6D, 0x00)
                    }
                }

                override fun close() {
                    closed++
                }
            }
        }

        override fun send(fileId: Int, command: Int, p1: Int, p2: Int, p3: Int, path: String): ByteArray {
            val name = "$path/%04X".format(fileId)
            asked += "$name $command"
            val done = byteArrayOf(0x90.toByte(), 0x00)
            if (fileId == 0x2F00) {
                val length = dir.first().size
                return when (command) {
                    // A GSM card's 15-byte response: size at 2, structure at 13 (1: linear), record length at 14.
                    192 -> ByteArray(15).also { it[2] = ((dir.size * length) shr 8).toByte(); it[3] = (dir.size * length).toByte(); it[13] = 1; it[14] = length.toByte() } + done
                    178 -> dir[p1 - 1] + done
                    else -> byteArrayOf(0x6D, 0x00)
                }
            }
            linear[name]?.let { records ->
                val length = records.first().size
                return when (command) {
                    192 -> ByteArray(15).also { it[2] = ((records.size * length) shr 8).toByte(); it[3] = (records.size * length).toByte(); it[13] = 1; it[14] = length.toByte() } + done
                    178 -> records[p1 - 1] + done
                    else -> byteArrayOf(0x6D, 0x00)
                }
            }
            val file = files[name] ?: return byteArrayOf(0x6A, 0x82.toByte())
            return when (command) {
                192 -> ByteArray(15).also { it[2] = (file.size shr 8).toByte(); it[3] = file.size.toByte() } + done
                176 -> file.copyOfRange((p1 shl 8) or p2, minOf(file.size, ((p1 shl 8) or p2) + p3)) + done
                else -> byteArrayOf(0x6D, 0x00)
            }
        }
    }

    @Test
    fun theCardsFilesAreReadAndDecoded() {
        // EF.OPLMNwAcT for 300 networks wouldn't fit one read; the 60 here (300 bytes) take two.
        val oplmn = ByteArray(300) { 0xFF.toByte() }.also { bytes("62 F2 10 40 00").copyInto(it); bytes("62 F2 20 C0 80").copyInto(it, 295) }
        val card = Card(
            mapOf(
                "3F00/2FE2" to bytes("98 94 22 00 00 00 10 32 54 F6"),
                "3F007FFF/6F07" to bytes("08 29 26 70 10 32 54 76 98"),
                "3F007FFF/6FAD" to bytes("00 00 00 02"),
                "3F007FFF/6F46" to bytes("01 46 4F 4E 49 43 FF FF"),
                "3F007FFF/6F38" to bytes("03 00 00 00 00 00 00 00 00 00 10"),
                "3F007FFF/6FD9" to bytes("62 F2 30 62 F2 70"),
                "3F007FFF/6F61" to oplmn,
                "3F007FFF/6F7B" to bytes("62 F2 10 FF FF FF"),
                "3F007FFF/6F7E" to bytes("C1 A2 B3 C4 62 F2 30 55 FB FF 00"),
                "3F007FFF/6FE3" to bytes("0B F6 62 F2 30 80 01 05 D1 E2 F3 04 62 F2 30 55 FB 00"),
                "3F007FFF5FC0/4F01" to ByteArray(20) { 0xFF.toByte() },
                "3F007FFF5FC0/4F07" to bytes("A0 04 01 01 00 00 A1 05 80 01 32 81 00"),
                "3F007FFF5FC0/4F0A" to bytes("F0 FF FF FF"),
            ),
            listOf(bytes("61 0E 4F 07 A0 00 00 00 87 10 02 50 04 55 53 49 4D FF")),
            // EF.ECC: 112 named "SOS" for police, then an unused record.
            linear = mapOf("3F007FFF/6FB7" to listOf(bytes("11 F2 FF 53 4F 53 FF 01"), bytes("FF FF FF FF FF FF FF FF"))),
        )
        val sim = ShellSim.read(card)!!
        assertEquals(listOf(SimEmergencyNumber("112", "SOS", 1)), sim.emergency)
        // DF.5GS files are read under their directory.
        assertEquals(listOf(SuciScheme(1, 50), SuciScheme(0, null)), sim.suciSchemes)
        assertEquals("0", sim.routingIndicator)
        assertEquals("8949220000000123456", sim.iccid)
        assertEquals("262070123456789", sim.imsi)
        assertEquals(2, sim.mncLength)
        assertEquals(SimPlmn("262", "07"), sim.home)
        assertEquals("FONIC", sim.spn)
        assertEquals(setOf(1, 2, 85), sim.services)
        assertEquals(listOf("USIM"), sim.apps.map { it.kind })
        assertEquals(listOf("262 03", "262 07"), sim.ehplmn.map { it.toString() })
        assertEquals(listOf(SimPlmn("262", "01", listOf("LTE")), SimPlmn("262", "02", listOf("UMTS", "LTE", "GSM"))), sim.oplmn)
        assertEquals(listOf("262 01"), sim.fplmn.map { it.toString() })
        assertNull(sim.atr)
        assertEquals(
            listOf(
                SimLocation("CS", "H:C1A2B3C4", "262 03 · LAC 22011", "updated"),
                // No P-TMSI file and a never-written 5G file: neither domain is listed.
                SimLocation("EPS", "262 03 32769 5 H:D1E2F304", "262 03 · TAC 22011", "updated"),
            ),
            sim.locations,
        )
        // The long list took two reads, of 255 and 45 bytes.
        assertEquals(2, card.asked.count { it == "3F007FFF/6F61 176" })
    }

    @Test
    fun aRadioThatWantsTheOldGsmDirectoryIsReadThroughIt() {
        val card = Card(
            mapOf(
                "3F007F20/6F07" to bytes("08 29 26 70 10 32 54 76 98"), "3F007F20/6F46" to bytes("01 46 4F 4E 49 43"),
                "3F007F205FC0/4F01" to bytes("00 0B F2 62 F2 30 C3 88 1A E6 D7 F1 D0 62 F2 30 00 00 2A 00"),
                // A GSM SIM's EF.ECC: bare 3-byte codes, FF where unused.
                "3F007F20/6FB7" to bytes("11 F2 FF 19 F1 FF FF FF FF"),
            ),
            listOf(ByteArray(4)),
        )
        val sim = ShellSim.read(card)!!
        assertEquals(listOf(SimEmergencyNumber("112", null, null), SimEmergencyNumber("911", null, null)), sim.emergency)
        assertEquals("262070123456789", sim.imsi)
        assertEquals("FONIC", sim.spn)
        assertEquals(listOf("5GS"), sim.locations.map { it.domain })
        // Tried under the ADF first, once; the rest goes where EF.IMSI was found.
        assertEquals(1, card.asked.count { it.startsWith("3F007FFF/") })
    }

    @Test
    fun aRadioThatWantsTheApplicationNamedIsReadOverAChannel() {
        // Snapdragon: MF files through the file command; USIM files are refused there and read over a channel.
        val card = Card(
            mapOf("3F00/2FE2" to bytes("98 94 22 00 00 00 10 32 54 F6")),
            listOf(bytes("61 0E 4F 07 A0 00 00 00 87 10 02 50 04 55 53 49 4D FF")),
            onChannel = mapOf(
                "7FFF6F07" to bytes("08 29 26 70 10 32 54 76 98"), "7FFF6FAD" to bytes("00 00 00 02"), "7FFF6F7B" to bytes("62 F2 10 FF FF FF"),
                "7FFF6FE3" to bytes("0B F6 62 F2 30 80 01 05 D1 E2 F3 04 62 F2 30 55 FB 00"),
                "7FFF5FC04F01" to bytes("00 0B F2 62 F2 30 C3 88 1A E6 D7 F1 D0 62 F2 30 00 00 2A 00"),
                "7FFF6F61" to ByteArray(300) { 0xFF.toByte() }.also { bytes("62 F2 20 C0 80").copyInto(it, 295) },
            ),
        )
        val sim = ShellSim.read(card)!!
        assertEquals("A0000000871002", card.opened)
        assertEquals(1, card.closed)
        assertEquals("8949220000000123456", sim.iccid)
        assertEquals("262070123456789", sim.imsi)
        assertEquals(SimPlmn("262", "07"), sim.home)
        assertEquals(listOf("262 01"), sim.fplmn.map { it.toString() })
        assertEquals(listOf(SimPlmn("262", "02", listOf("UMTS", "LTE", "GSM"))), sim.oplmn)
        assertEquals(listOf("EPS", "5GS"), sim.locations.map { it.domain })
        assertEquals("262 03 C3 220 1A H:E6D7F1D0", sim.locations.last().identity)
    }

    @Test
    fun aRadioThatTakesNoFileCommandIsReadOverAChannelToAnyUsim() {
        // MediaTek on Android 8: the file command fails for every file, EF.DIR included; a channel opened by the USIM
        // AID prefix reads the MF files by path.
        val card = Card(
            emptyMap(), listOf(ByteArray(0)),
            onChannel = mapOf("2FE2" to bytes("98 94 22 00 00 00 10 32 54 F6"), "7FFF6F07" to bytes("08 29 26 70 10 32 54 76 98")),
        )
        val sim = ShellSim.read(card)!!
        assertEquals("A0000000871002", card.opened)
        assertEquals("8949220000000123456", sim.iccid)
        assertEquals("262070123456789", sim.imsi)
    }

    @Test
    fun aRadioThatPassesTheCardsOwnDescriptionOn() {
        // MediaTek: GET RESPONSE returns the UICC's FCP template, not a GSM card's 15 bytes.
        val imsi = bytes("08 29 26 70 10 32 54 76 98")
        val dir = bytes("61 0E 4F 07 A0 00 00 00 87 10 02 50 04 55 53 49 4D FF")
        val card = ShellSim.Card { fileId, command, p1, p2, p3, path ->
            val done = byteArrayOf(0x90.toByte(), 0x00)
            when {
                path == "3F00" && fileId == 0x2F00 && command == 192 -> bytes("62 19 82 05 42 21 00 12 01 83 02 2F 00") + done
                path == "3F00" && fileId == 0x2F00 && command == 178 && p1 == 1 -> dir + done
                path == "3F007FFF" && fileId == 0x6F07 && command == 192 -> bytes("62 17 82 02 41 21 83 02 6F 07 80 02 00 09") + done
                path == "3F007FFF" && fileId == 0x6F07 && command == 176 -> imsi.copyOfRange((p1 shl 8) or p2, minOf(imsi.size, ((p1 shl 8) or p2) + p3)) + done
                else -> byteArrayOf(0x6A, 0x82.toByte())
            }
        }
        val sim = ShellSim.read(card)!!
        assertEquals("262070123456789", sim.imsi)
        assertEquals(listOf("USIM"), sim.apps.map { it.kind })
    }

    @Test
    fun aCardThatAnswersNothingSaysWhatItAnswered() {
        val failure = runCatching { ShellSim.read(Card(emptyMap(), listOf(ByteArray(0)))) }.exceptionOrNull()
        assertEquals("the card answered none of its files (last: 6A82)", failure?.message)
        assertEquals("the card answered none of its files (last: no answer)", runCatching { ShellSim.read { _, _, _, _, _, _ -> null } }.exceptionOrNull()?.message)
    }

    @Test
    fun theLastRegistrationOfEveryDomain() {
        val locations = SimFiles.locations(
            loci = bytes("FF FF FF FF 62 F2 30 55 FB FF 01"),
            psLoci = bytes("0A 0B 0C 0D 11 22 33 62 F2 30 55 FB 07 00"),
            epsLoci = bytes("0B F6 FF FF FF FF FF FF FF FF FF FF 62 F2 30 00 2A 02"),
            nrLoci = bytes("00 0B F2 62 F2 30 C3 88 1A E6 D7 F1 D0 62 F2 30 00 00 2A 00"),
        )
        assertEquals(
            listOf(
                SimLocation("CS", null, "262 03 · LAC 22011", "not updated"),
                SimLocation("PS", "H:0A0B0C0D", "262 03 · LAC 22011 · RAC 7", "updated"),
                SimLocation("EPS", null, "262 03 · TAC 42", "roaming not allowed"),
                SimLocation("5GS", "262 03 C3 220 1A H:E6D7F1D0", "262 03 · TAC 42", "updated"),
            ),
            locations,
        )
        assertEquals(emptyList<SimLocation>(), SimFiles.locations(ByteArray(11) { 0xFF.toByte() }, null, ByteArray(18) { 0xFF.toByte() }, ByteArray(3)))
    }

    @Test
    fun aCardThatConcealsItselfIsAskedForASuci() {
        // Services 124 and 125 (byte 15, bits 3 and 4): the card calculates the SUCI and withholds EF.SUCI_Calc_Info.
        val ust = ByteArray(16).also { it[15] = 0x18 }
        val card = Card(
            mapOf(
                "3F007FFF/6F07" to bytes("08 29 26 70 10 32 54 76 98"),
                "3F007FFF/6F38" to ust,
            ),
            listOf(bytes("61 0E 4F 07 A0 00 00 00 87 10 02 50 04 55 53 49 4D FF")),
            onChannel = emptyMap(),
            // A1: SUCI, 262 03, routing indicator 0, Profile A, key 5, then (part of) the scheme output.
            identity = bytes("A1 0B 01 62 F2 30 F0 FF 01 05 AA BB CC"),
        )
        val sim = ShellSim.read(card)!!
        assertEquals(Suci.BY_SIM, sim.suci)
        assertEquals(SuciScheme(1, 5), sim.cardSuci)
        assertEquals(true, sim.suciConcealed)
        // A channel opened for it alone, to the USIM from EF.DIR, and closed.
        assertEquals("A0000000871002", card.opened)
        assertEquals(1, card.closed)
    }
}
