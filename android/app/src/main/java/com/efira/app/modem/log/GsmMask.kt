package com.efira.app.modem.log

import com.efira.app.modem.asn1.GsmRrTree
import com.efira.app.modem.asn1.GsmTrace
import com.efira.app.modem.asn1.RlcMacTree

/**
 * Walks a 2G RR or RLC/MAC message value by value for a [Work] to mask. Values are matched by the names the decoders
 * give them: [KEPT] ones stay, identities are replaced, all others are zeroed; what the decoders don't read is
 * overwritten with filler.
 */
internal object GsmMask {
    /** False if the decoders don't read this message (nothing is done then). */
    fun walk(work: Work, packet: Boolean, channel: String?, uplink: Boolean?): Boolean {
        val trace = GsmTrace()
        val message = work.data.copyOf()
        val tree = if (packet) RlcMacTree.decode(message, uplink == true, trace) else GsmRrTree.decode(message, channel, uplink, trace)
        if (tree == null) return false
        trace.close()
        for (value in trace.values) value(work, value.name, value.at, value.bits)
        val left = message.size * 8 - trace.end
        if (left > 0) work.bits(Rule.PADDING, trace.end, left)
        return true
    }

    /** A 2G RR message inside another's [bits] from [at] (a paging response in a 3G direct transfer); false if none. */
    fun walkInside(work: Work, at: Int, bits: Int, uplink: Boolean?): Boolean =
        walk(Inside(Octets.read(work.data, at, bits), work, at), packet = false, channel = null, uplink = uplink)

    /** A message nested in another's bits: changes to its fields are applied there. */
    private class Inside(data: ByteArray, private val outer: Work, private val base: Int) : Work(data) {
        override fun integer(rule: Rule, at: Int, bits: Int, minimum: Long?, value: Long) = outer.integer(rule, base + at, bits, minimum, value)
        override fun bits(rule: Rule, at: Int, bits: Int) = outer.bits(rule, base + at, bits)
        override fun digit(name: String, value: Long) = outer.digit(name, value)
        override fun identity(digits: String) = outer.identity(digits)
        override fun address(octets: ByteArray) = outer.address(octets)
    }

    private fun value(work: Work, name: String, at: Int, bits: Int) {
        val plain = name.trimEnd { it.isDigit() }
        when {
            // The training sequence in a three-octet channel description is the cell's colour code.
            name == "channelType" && bits == 24 -> work.bits(Rule.ZERO, at + 8, 3)
            name in KEPT || plain in KEPT -> work.bits(Rule.KEEP, at, bits)
            name == "cellIdentity" -> work.bits(Rule.CELL, at, bits)
            name == "locationAreaIdentification" && bits == 40 -> work.bits(Rule.LOCATION_AREA, at + 24, 16)
            name == "routingAreaIdentification" && bits == 48 -> {
                work.bits(Rule.LOCATION_AREA, at + 24, 16)
                work.bits(Rule.ZERO, at + 40, 8)
            }
            plain == "tmsi" || name == "ptmsi" || name == "tlli" || name == "contentionResolutionTlli" -> work.bits(if (bits == 32) Rule.TMSI else Rule.ZERO, at, bits)
            name == "bsic" -> work.bits(if (bits == 6) Rule.BSIC else Rule.ZERO, at, bits)
            // A cell description: two ARFCN bits, the colour codes, the rest of the ARFCN.
            name == "ncc" && bits == 16 -> work.bits(Rule.BSIC, at + 2, 6)
            plain == "mobileIdentity" -> {
                val temporary = bits == 40 && Octets.get(work.data, at + 5, 3) == 4L
                if (temporary) return work.bits(Rule.TMSI, at + 8, 32)
                // IMSI, IMEI, IMEISV: reported by their digits (the first sits next to the type).
                if (bits >= 16 && Octets.get(work.data, at + 5, 3) in 1L..3L) {
                    val octets = Octets.read(work.data, at, bits)
                    work.identity(Digits.bcd(octets, 1, octets.size, first = octets[0].toInt() shr 4 and 0x0F))
                }
                // The type stays.
                work.bits(Rule.ZERO, at, minOf(4, bits))
                if (bits > 8) work.bits(Rule.ZERO, at + 8, bits - 8)
            }
            name in UNREAD -> work.bits(Rule.PADDING, at, bits)
            else -> work.bits(Rule.ZERO, at, bits)
        }
    }

    /** Parts shown as raw bytes: their content is unknown. */
    private val UNREAD = setOf("contents", "rest", "bytes", "si2terRestOctets", "si6RestOctets", "iarRestOctets")

    private val KEPT = (
        "a51 accessBurstType accessTechnologiesRequest accessType accessTypeControl acs additionalMsgType additionalUnknownMsgType address allocation allocationBitmap alpha aracRetransmissionRequest arfcn arfcnIndexes arfcns assignment " +
            "assigns attachDetach baInd baInd3g baUsed baUsed3g bandIndicator barredAccessClasses bcchArfcn bcchChangeMark bcchFreqIndex beginningOfWindow bepPeriod bepPeriod2 bsAgBlksRes bsCvMax " +
            "bsPaMfrms bssPagingCoordination btsPwrCtrlMode cValue callReestablishment cbchMobileAllocation ccchConf ccnActive cellBarAccess cellBarQualify cellChannelDescription " +
            "cellReselectHysteresis cellReselectOffset changeMark channelCodingCommand channelMode channelModeOfSecondChannel channelNeeded channelType cipherModeSetting cipherResponse " +
            "cipheringKeySequenceNumber compressedBitmap compressedBitmapStartingColour controlAck controlAckType count ctrlAck descriptionOfSecondChannel downlinkEgprsWindowSize downlinkRelease " +
            "downlinkRlcMode downlinkTfi downlinkTfiAssignment downlinkTimeslotAllocation downlinkTimingAdvanceIndex downlinkTimingAdvanceTimeslot drxTimerMax dtmEnhancementsCapability dtmSupport " +
            "dtx dtxUsed early3gClassmarkSending earlyClassmarkSending egprs egprsChannelCodingCommand egprsPacketChannelRequest egprsWindowSize emergencyCalls emlppPriority endOfWindow extInd " +
            "extUtbfNodata extendedDynamicAllocation extendedRa finalAckIndication format frameNumber gamma gammaTn globalTfi gmskCvBep gmskMeanBep gmskMeanBepTn gprsMobileAllocation hsn iLevelTn " +
            "immediateRel index instancesReceived intMeasChannelListAvail linkQualityMeasurementMode llcPduType maBitmap maFrequencyList maNumber macMode maio maxRetransmissions measValid measurementBitmap " +
            "measurementInterval measurementStartingTime messRec messageType mobileAllocation mobileAllocationBeforeTime mobileStationClassmark2 mobileStationClassmark3 mpChangeMark msOutOfMemory msRacAdditionalInformationAvailable msTxpwrMaxCch mscRelease " +
            "multiRateConfiguration multipleTbfCapability multislotAllocation nAvgI nchPosition neci neighbours networkControlOrder nln nlnPch nlnStatus nmo nwExtUtbf p0 packetExtendedTimingAdvance " +
            "packetPageIndication packetRequestReference pageMode pagedFor panDec panInc panMax pb pbcchDescription pcMeasChan pd peakThroughputClass penaltyTime persistenceLevel pfcFeatureMode pfi " +
            "pmoCount pmoIndex polling powerLevel powerOffset prMode preEmptiveTransmission priority priorityAccessThr prrRetransmissionRequest psRelReq pscsiSupport psi1RepeatPeriod psi5ChangeMark pskCvBep pskMeanBep " +
            "pskMeanBepTn pwrc radioBlocksAllocated radioLinkTimeout radioPriority randomAccess receivedBlockBitmap resegment retransmissionOfPrr revisionLevel rfPowerCapability rflNumbers rlcDataBlocksGranted " +
            "rlcMode rlcOctetCount rrCause rxlev rxlevAccessMin rxlevFullServingCell rxlevSubServingCell rxqual rxqualFullServingCell rxqualSubServingCell schedulingWhere sgsnRelease si13ChangeMark " +
            "si13Position si2quaterPosition si2terIndicator siChangeField siMessageType sixChangeMark sixCount siStatusInd signVar spgcCcchSup startingSequenceNumber startingTime suspensionCause t3168 t3192 t3212 tAvgT tAvgW taValid " +
            "tbfEst tbfReleaseCause tbfStartingTime temporaryOffset tfiAssignment timeDifference timeslot timeslotAllocation timeslotILevelTn timeslotsAvailable timingAdvance timingAdvanceIndex timingAdvanceTimeslot " +
            "timingAdvanceValue tlliBlockChannelCoding tqi twoMessageAssignment txInteger typeOfAck uncompressedBitmap uplinkEgprsWindowSize uplinkRelease uplinkTfi uplinkTfiAssignment " +
            "uplinkTimingAdvanceIndex uplinkTimingAdvanceTimeslot usf usfGranularity usfTn waitIndication"
        ).split(' ').toSet()
}
