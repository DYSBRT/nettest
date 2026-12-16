package com.efira.app.ui.modem

import com.efira.app.modem.asn1.CapabilityCombos
import com.efira.app.modem.asn1.CapabilityMessage
import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Info's CA on a modem without combination files: the SIM's newest UE Capability Information that has combinations. */
class CapsSentTest {
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }

    private fun pdu(name: String): ByteArray {
        val hex = javaClass.getResourceAsStream("/modem/capability/$name.hex")!!.bufferedReader().readText().trim()
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private fun answer(pdu: ByteArray, at: Long, detail: String?) =
        L3Message(1, at, 1, L3Layer.LTE_RRC, true, "UL-DCCH", "UE Capability Information", detail, null, null, pdu, "UL-DCCH-Message")

    private fun other(name: String, at: Long) = L3Message(1, at, 1, L3Layer.LTE_RRC, false, "DL-DCCH", name, null, null, null, ByteArray(0), "DL-DCCH-Message")

    private val full = L3Message(1, 0, 1, L3Layer.NR_RRC, true, "UL-DCCH", "UE Capability Information", null, null, null, pdu("pixel9_nr_ue_capability"), "UL-DCCH-Message")

    /** The full answer as three, one per container (eutra, eutra-nr, nr), 50 ms apart from [at]. */
    private fun split(at: Long): List<L3Message> {
        val containers = decoder.capabilityContainers(full).associate { it }
        return listOf("eutra", "eutra-nr", "nr").mapIndexed { index, rat ->
            answer(CapabilityMessage.lte(listOf(rat to containers.getValue(rat)))!!, at + index * 50, rat)
        }
    }

    /** A later answer with nothing but UTRA, as a network asks before a call. */
    private fun utraOnly(at: Long) = answer(CapabilityMessage.lte(listOf("utra" to ByteArray(12) { 0x11 }))!!, at, "utra")

    @Test
    fun theNewestAnswerWithCombinationsIsShownWithItsExchange() {
        val answers = split(1_000)
        val list = listOf(other("UE Capability Enquiry", 990)) + answers + other("Security Mode Command", 1_200) +
            other("UE Capability Enquiry", 59_990) + utraOnly(60_000)
        val sent = lastSentCapability(list, decoder::decode)!!
        // The UTRA answer is passed over; the newest of the three takes the other two along.
        assertSame(answers[2], sent.message)
        val whole = CapabilityCombos.of(decoder.decode(full)!!)!!
        assertEquals(whole.lte!!.size, sent.overview.lte!!.size)
        assertEquals(whole.endc!!.size, sent.overview.endc!!.size)
        assertEquals(whole.nrca!!.size, sent.overview.nrca!!.size)
        assertEquals(setOf("eutra", "eutra-nr"), sent.overview.joined.flatMap { it.rats }.toSet())
    }

    @Test
    fun aNewerExchangeTakesThePlaceOfTheOlder() {
        val older = split(1_000)
        val newer = split(120_000)
        val sent = lastSentCapability(older + utraOnly(60_000) + newer, decoder::decode)!!
        assertSame(newer[2], sent.message)
        assertTrue(sent.overview.joined.all { joined -> newer.any { it === joined.message } })
    }

    @Test
    fun withoutAnAnswerThatHasCombinationsThereIsNothing() {
        assertNull(lastSentCapability(listOf(other("UE Capability Enquiry", 990), utraOnly(1_000)), decoder::decode))
        assertNull(lastSentCapability(emptyList(), decoder::decode))
    }
}
