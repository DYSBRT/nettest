package com.efira.app.modem.asn1

import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Answers to separate enquiries: the Pixel 9's full UE Capability Information (nr, eutra, eutra-nr in one message)
 * split into one message per container, as a network that asks for each RAT on its own receives them.
 */
class CapabilityExchangeTest {
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }

    private fun pdu(name: String): ByteArray {
        val hex = javaClass.getResourceAsStream("/modem/capability/$name.hex")!!.bufferedReader().readText().trim()
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private fun message(pdu: ByteArray, layer: L3Layer, at: Long = 0, detail: String? = null, sim: Int = 1) =
        L3Message(1, at, sim, layer, true, "UL-DCCH", "UE Capability Information", detail, null, null, pdu, "UL-DCCH-Message")

    private fun other(name: String, at: Long) = L3Message(1, at, 1, L3Layer.LTE_RRC, false, "DL-DCCH", name, null, null, null, ByteArray(0), "DL-DCCH-Message")

    private val full = message(pdu("pixel9_nr_ue_capability"), L3Layer.NR_RRC)

    /** One LTE message per container of the full answer, 50 ms apart in the order eutra, eutra-nr, nr. */
    private fun split(): List<L3Message> {
        val containers = decoder.capabilityContainers(full).associate { it }
        return listOf("eutra", "eutra-nr", "nr").mapIndexed { index, rat ->
            message(CapabilityMessage.lte(listOf(rat to containers.getValue(rat)))!!, L3Layer.LTE_RRC, 1_000L + index * 50, rat)
        }
    }

    @Test
    fun theWrittenMessageCarriesTheContainersAsSent() {
        val containers = decoder.capabilityContainers(full)
        assertEquals(listOf("nr", "eutra", "eutra-nr"), containers.map { it.first })
        for (layer in listOf(L3Layer.LTE_RRC, L3Layer.NR_RRC)) {
            val bytes = if (layer == L3Layer.NR_RRC) CapabilityMessage.nr(containers)!! else CapabilityMessage.lte(containers)!!
            val again = decoder.capabilityContainers(message(bytes, layer))
            assertEquals(containers.map { it.first }, again.map { it.first })
            containers.zip(again).forEach { (sent, read) -> assertArrayEquals(sent.second, read.second) }
            // The whole message decodes, and its overview is the original's.
            val overview = CapabilityCombos.of(decoder.decode(message(bytes, layer))!!)!!
            assertEquals(listOf("NR Rel-16", "LTE Rel-16", "EN-DC"), overview.containers)
            assertEquals(91, overview.endc!!.size)
        }
    }

    @Test
    fun longContainersGoInFragments() {
        // Below 128, below 16K, exactly 16K (then a zero length), and 64K plus a rest.
        for (size in listOf(0, 100, 200, 16_384, 70_000)) {
            val container = ByteArray(size) { (it * 7 + 3).toByte() }
            val bytes = CapabilityMessage.lte(listOf("eutra" to container))!!
            val read = decoder.capabilityContainers(message(bytes, L3Layer.LTE_RRC)).single()
            assertEquals("eutra", read.first)
            assertArrayEquals("$size bytes", container, read.second)
        }
    }

    @Test
    fun anEnDcAnswerTakesItsFeatureSetsFromTheOtherAnswers() {
        val answers = split()
        val endcAnswer = answers[1]
        // Alone it has its combinations but no layers: they are in the nr and eutra containers. Variants that differ
        // only in layers then read the same, so there are fewer rows.
        val alone = CapabilityCombos.of(decoder.decode(endcAnswer)!!)!!
        assertEquals(88, alone.endc!!.size)
        assertTrue(alone.endc!!.none { it.layersSaid })

        val list = listOf(other("UE Capability Enquiry", 990)) + answers + other("Security Mode Command", 1_200)
        val others = CapabilityExchange.answers(list, endcAnswer)
        assertEquals(listOf(answers[0], answers[2]).toSet(), others.toSet())
        val joined = CapabilityCombos.of(decoder.decode(endcAnswer)!!, others.map { answer -> CapabilityCombos.Answer(answer) { decoder.decode(answer) } })!!
        val whole = CapabilityCombos.of(decoder.decode(full)!!)!!
        assertEquals(listOf("EN-DC"), joined.containers)
        assertEquals(listOf("eutra-nr"), joined.rats)
        assertEquals(setOf("LTE Rel-16", "NR Rel-16"), joined.joined.flatMap { it.names }.toSet())
        assertEquals(whole.endc!!.map { it.notation to it.bands.map { band -> band.dlLayers } }, joined.endc!!.map { it.notation to it.bands.map { band -> band.dlLayers } })
        assertEquals(whole.endc!!.map { it.uplink }, joined.endc!!.map { it.uplink })
        // The other answers' own lists come too.
        assertEquals(whole.lte!!.size, joined.lte!!.size)
        assertEquals(whole.nrca!!.size, joined.nrca!!.size)
        assertEquals(whole.requestedNr, joined.requestedNr)
    }

    @Test
    fun answersFarApartOrFromTheOtherSimAreNotTaken() {
        val answers = split()
        val far = message(answers[2].pdu, L3Layer.LTE_RRC, answers[1].at + CapabilityExchange.GAP_MS + 1, "nr")
        val otherSim = message(answers[0].pdu, L3Layer.LTE_RRC, answers[1].at - 10, "eutra", sim = 2)
        assertEquals(emptyList<L3Message>(), CapabilityExchange.answers(listOf(otherSim, answers[1], far), answers[1]))
        // Each answer within the gap of the next one counts.
        val chain = listOf(answers[0], answers[1], message(answers[2].pdu, L3Layer.LTE_RRC, answers[1].at + 9_000, "nr"))
        assertEquals(2, CapabilityExchange.answers(chain, answers[0]).size)
    }

    @Test
    fun anAnswerWithOnlyRatsAlreadyThereIsNotDecoded() {
        val answers = split()
        var decoded = 0
        val again = message(answers[1].pdu, L3Layer.LTE_RRC, answers[1].at + 10, "eutra-nr")
        val overview = CapabilityCombos.of(decoder.decode(answers[1])!!, listOf(CapabilityCombos.Answer(again) { decoded++; decoder.decode(again) }))!!
        assertEquals(0, decoded)
        assertTrue(overview.joined.isEmpty())
    }

    @Test
    fun aContainerOfAnotherBandFilterIsLeftOut() {
        fun filter(vararg bands: String) = AsnNode("appliedFreqBandListFilter", null, bands.mapIndexed { index, band ->
            val entry = if (band.startsWith("n")) AsnNode("bandInformationNR", null, listOf(AsnNode("bandNR", band.drop(1), emptyList())))
            else AsnNode("bandInformationEUTRA", null, listOf(AsnNode("bandEUTRA", band.drop(1), emptyList())))
            AsnNode("[$index]", null, listOf(entry))
        })
        fun answer(rat: String, vararg bands: String) = AsnNode("message", null, listOf(
            AsnNode("ue-CapabilityRAT-ContainerList", null, listOf(AsnNode("[0]", null, listOf(
                AsnNode("rat-Type", rat, emptyList()),
                AsnNode("ue-CapabilityRAT-Container", null, listOf(AsnNode("rf-Parameters", null, listOf(filter(*bands))))),
            )))),
        ))
        val endc = answer("eutra-nr", "B3", "n78")
        val nrOther = message(ByteArray(0), L3Layer.LTE_RRC, 50, "nr")
        val notJoined = CapabilityCombos.of(endc, listOf(CapabilityCombos.Answer(nrOther) { answer("nr", "n78") }))!!
        assertTrue(notJoined.joined.isEmpty())
        val joined = CapabilityCombos.of(endc, listOf(CapabilityCombos.Answer(nrOther) { answer("nr", "B3", "n78") }))!!
        assertEquals(listOf("nr"), joined.joined.single().rats)
    }

    @Test
    fun theSplitAnswersJoinBackIntoOneMessage() {
        val answers = split()
        val all = answers.flatMap { decoder.capabilityContainers(it) }
        val bytes = CapabilityMessage.lte(all)
        assertNotNull(bytes)
        val overview = CapabilityCombos.of(decoder.decode(message(bytes!!, L3Layer.LTE_RRC))!!)!!
        assertEquals(listOf("LTE Rel-16", "EN-DC", "NR Rel-16"), overview.containers)
        assertTrue(overview.endc!!.all { it.layersSaid })
    }
}
