package com.efira.app.modem.asn1

/**
 * Decodes NAS capability IEs from attach, registration and routing area update (LTE and 5G UE network and security
 * capabilities, 5GMM and 5GSM capabilities, 2G/3G MS network capability, classmarks, codecs) and network feature
 * support: each flag is its own field ("lpp : supported"), algorithms are lists ("128-EEA1, 128-EEA2"). One decoder per
 * IE, shared by every RAT that sends it.
 *
 * Bit layouts per TS 24.301, 24.501 and 24.008. Octets added by later releases stay bytes ("more"); a shorter IE just
 * ends early.
 */
internal object NasCapabilities {

    // ── LTE (24.301) ──────────────────────────────────────────────────

    /** UE network capability (§9.9.3.34), also used as 5G's S1 UE network capability. */
    fun ueNetworkCapability(name: String, b: ByteArray): AsnNode {
        val parts = ArrayList<AsnNode>()
        if (b.isNotEmpty()) parts += list("eea", u8(b, 0), EEA)
        if (b.size > 1) {
            parts += list("eia", u8(b, 1) and 0xFE, EIA)
            parts += flag("epsUpip", u8(b, 1) and 0x01 != 0)
        }
        if (b.size > 2) parts += list("uea", u8(b, 2), UEA)
        if (b.size > 3) {
            parts += leaf("ucs2", if (u8(b, 3) and 0x80 != 0) "no preference" else "default alphabet preferred")
            parts += list("uia", u8(b, 3) and 0x7F, UIA)
        }
        parts += octets(b, 4, UE_NETWORK_FLAGS)
        return AsnNode(name, null, parts)
    }

    /**
     * Replayed UE security capability in a security mode command (§9.9.3.36; 5G's replayed S1 UE security
     * capabilities, §9.11.3.48A): the EPS, UMTS and GPRS algorithms the phone reported.
     */
    fun securityCapability(name: String, b: ByteArray): AsnNode {
        val parts = ArrayList<AsnNode>()
        if (b.isNotEmpty()) parts += list("eea", u8(b, 0), EEA)
        if (b.size > 1) {
            parts += list("eia", u8(b, 1) and 0xFE, EIA)
            parts += flag("epsUpip", u8(b, 1) and 0x01 != 0)
        }
        if (b.size > 2) parts += list("uea", u8(b, 2), UEA)
        if (b.size > 3) parts += list("uia", u8(b, 3) and 0x7F, UIA)
        if (b.size > 4) parts += list("gea", u8(b, 4) and 0x7F, GEA_1_7)
        if (b.size > 5) parts += leaf("more", AsnSchema.hex(b.copyOfRange(5, b.size)))
        return AsnNode(name, null, parts)
    }

    /** UE additional security capability (§9.9.3.53): an LTE phone's 5G algorithms, for a move to 5G. */
    fun additionalSecurityCapability(name: String, b: ByteArray): AsnNode {
        val parts = ArrayList<AsnNode>()
        if (b.size > 1) parts += leaf("5g-ea", joined(names(u8(b, 0), NEA) + names(u8(b, 1), (8..15).map { "5G-EA$it" })))
        if (b.size > 3) parts += leaf("5g-ia", joined(names(u8(b, 2), NIA) + names(u8(b, 3), (8..15).map { "5G-IA$it" })))
        if (b.size > 4) parts += leaf("more", AsnSchema.hex(b.copyOfRange(4, b.size)))
        return if (parts.isEmpty()) leaf(name, AsnSchema.hex(b)) else AsnNode(name, null, parts)
    }

    /** EPS network feature support (§9.9.3.12A). Field names are read by the signalling hints. */
    fun epsNetworkFeatureSupport(name: String, b: ByteArray): AsnNode {
        val parts = ArrayList<AsnNode>()
        if (b.isNotEmpty()) {
            val first = u8(b, 0)
            parts += flag("cpCiot", first and 0x80 != 0)
            parts += flag("erWithoutPdn", first and 0x40 != 0)
            parts += flag("extendedServiceRequestForPs", first and 0x20 != 0)
            parts += leaf("csLcs", listOf("no information", "supported", "not supported", "reserved")[(first shr 3) and 3])
            parts += flag("epcLcs", first and 0x04 != 0)
            parts += flag("emergencyBearerServices", first and 0x02 != 0)
            parts += flag("imsVoiceOverPs", first and 0x01 != 0)
        }
        if (b.size > 1) {
            val second = u8(b, 1)
            parts += flag("bearers15", second and 0x80 != 0)
            parts += flag("interworkingWithoutN26", second and 0x40 != 0)
            // The subscriber may not use EN-DC.
            parts += leaf("restrictDcnr", if (second and 0x20 != 0) "restricted" else "not restricted")
            parts += flag("epco", second and 0x08 != 0)
            parts += flag("hcCpCiot", second and 0x04 != 0)
            parts += flag("s1uData", second and 0x02 != 0)
            parts += flag("upCiot", second and 0x01 != 0)
        }
        parts += octets(b, 2, listOf(listOf(null, "ohrCpCiot", "edc", "ptcc", "pagingRestriction", "rejectPagingRequest", "pagingIndicationForVoice", "nasSignallingConnectionRelease")))
        return AsnNode(name, null, parts)
    }

    /** UE status (24.301 §9.9.3.?, 24.501 §9.11.3.56): whether the phone is registered with the other core. */
    fun ueStatus(name: String, b: ByteArray): AsnNode {
        if (b.isEmpty()) return leaf(name, "")
        return AsnNode(name, null, listOf(
            leaf("n1Mode", if (u8(b, 0) and 0x02 != 0) "registered" else "not registered"),
            leaf("s1Mode", if (u8(b, 0) and 0x01 != 0) "registered" else "not registered"),
        ))
    }

    /** TMSI based NRI container (§9.9.3.54): the first ten bits of the last core node's NRI. */
    fun nriContainer(name: String, b: ByteArray): AsnNode =
        if (b.size < 2) leaf(name, AsnSchema.hex(b)) else AsnNode(name, null, listOf(leaf("nri", ((u8(b, 0) shl 2) or (u8(b, 1) shr 6)).toString())))

    // ── 5G (24.501) ───────────────────────────────────────────────────

    /** 5GMM capability (§9.11.3.1). */
    fun mmCapability(name: String, b: ByteArray): AsnNode = AsnNode(name, null, octets(b, 0, MM_CAPABILITY_FLAGS))

    /** UE security capability (§9.11.3.54): 5G algorithms, then LTE ones if present. */
    fun ueSecurityCapability(name: String, b: ByteArray): AsnNode {
        val parts = ArrayList<AsnNode>()
        if (b.isNotEmpty()) parts += list("5g-ea", u8(b, 0), NEA)
        if (b.size > 1) parts += list("5g-ia", u8(b, 1), NIA)
        if (b.size > 2) parts += list("eea", u8(b, 2), EEA)
        if (b.size > 3) parts += list("eia", u8(b, 3), EIA + "EIA7")
        if (b.size > 4) parts += leaf("more", AsnSchema.hex(b.copyOfRange(4, b.size)))
        return AsnNode(name, null, parts)
    }

    /**
     * 5GS network feature support (§9.11.3.5): IMS voice, emergency services, interworking without N26 (field names
     * read by the hints), then later octets.
     */
    fun networkFeatureSupport(name: String, b: ByteArray): AsnNode {
        val first = if (b.isNotEmpty()) u8(b, 0) else 0
        val parts = arrayListOf(
            leaf("imsVoiceOverPs3gpp", supported(first and 0x01 != 0)),
            leaf("imsVoiceOverPsNon3gpp", supported(first and 0x02 != 0)),
            leaf("emergencyServices", EMERGENCY[(first shr 2) and 3]),
            leaf("emergencyFallback", EMERGENCY[(first shr 4) and 3]),
            leaf("interworkingWithoutN26", supported(first and 0x40 != 0)),
            flag("mpsi", first and 0x80 != 0),
        )
        if (b.size > 1) {
            val second = u8(b, 1)
            parts += flag("upCiot", second and 0x80 != 0)
            parts += flag("iphcCpCiot", second and 0x40 != 0)
            parts += flag("n3Data", second and 0x20 != 0)
            parts += flag("cpCiot", second and 0x10 != 0)
            parts += leaf("restrictEc", ((second shr 2) and 3).toString())
            parts += flag("mcsi", second and 0x02 != 0)
            parts += flag("emergencyOverNon3gpp", second and 0x01 != 0)
        }
        parts += octets(b, 2, listOf(
            listOf("unavailabilityPeriod", "pagingRestriction", "rejectPagingRequest", "pagingIndicationForVoice", "n1NasSignallingConnectionRelease", "ehcCpCiot", "atsss", "lcs5g"),
            listOf(null, null, "ef5l", "mlcsup", "rslp", "supl", "lcsUpp", "naps"),
        ))
        return AsnNode(name, null, parts)
    }

    /** 5GS update type (§9.11.3.9A). */
    fun updateType(name: String, b: ByteArray): AsnNode {
        if (b.isEmpty()) return leaf(name, "")
        val octet = u8(b, 0)
        return AsnNode(name, null, listOf(
            leaf("epsPnbCiot", ((octet shr 4) and 3).toString()),
            leaf("pnbCiot5gs", ((octet shr 2) and 3).toString()),
            flag("ngRanRadioCapabilityUpdate", octet and 0x02 != 0, "needed", "not needed"),
            flag("smsOverNas", octet and 0x01 != 0, "requested", "not requested"),
        ))
    }

    /** Additional 5G security information (§9.11.3.12). */
    fun additionalSecurityInformation(name: String, b: ByteArray): AsnNode {
        if (b.isEmpty()) return leaf(name, "")
        return AsnNode(name, null, listOf(
            flag("retransmitInitialNasMessage", u8(b, 0) and 0x02 != 0, "requested", "not requested"),
            flag("horizontalDerivation", u8(b, 0) and 0x01 != 0, "required", "not required"),
        ))
    }

    /** 5GSM capability (§9.11.4.1). */
    fun smCapability(name: String, b: ByteArray): AsnNode {
        val parts = ArrayList<AsnNode>()
        if (b.isNotEmpty()) {
            val first = u8(b, 0)
            parts += flag("tpmic", first and 0x80 != 0)
            parts += leaf("atsssSt", ((first shr 3) and 0x0F).toString())
            parts += flag("ethernetPdnInS1Mode", first and 0x04 != 0)
            parts += flag("multiHomedIpv6", first and 0x02 != 0)
            parts += flag("reflectiveQos", first and 0x01 != 0)
        }
        if (b.size > 1) {
            val second = u8(b, 1)
            parts += flag("mpquicIp", second and 0x80 != 0)
            parts += flag("mpquicUdp", second and 0x40 != 0)
            parts += flag("mptcp", second and 0x20 != 0)
            parts += leaf("atsssLl", ((second shr 3) and 3).toString())
            parts += flag("rtpmmii", second and 0x04 != 0)
            parts += flag("sdnaepc", second and 0x02 != 0)
            parts += flag("apmqf", second and 0x01 != 0)
        }
        parts += octets(b, 2, listOf(listOf(null, null, null, null, null, null, "e8pcpdei", "mpquicE")))
        return AsnNode(name, null, parts)
    }

    // ── 2G and 3G (24.008), also in LTE and 5G messages ───────────────

    /**
     * MS network capability (§10.5.5.12): GEA/1 leads the first octet and GEA/2…7 are in the second; other
     * features take one bit each.
     */
    fun msNetworkCapability(name: String, b: ByteArray): AsnNode {
        if (b.isEmpty()) return leaf(name, "")
        val first = u8(b, 0)
        val second = if (b.size > 1) u8(b, 1) else 0
        val gea = listOfNotNull("GEA/1".takeIf { first and 0x80 != 0 }) + if (b.size > 1) names(second and 0x7E, listOf("", "GEA/2", "GEA/3", "GEA/4", "GEA/5", "GEA/6", "GEA/7", "")) else emptyList()
        val parts = arrayListOf(
            leaf("gea", joined(gea)),
            leaf("smsOverDedicatedChannels", supported(first and 0x40 != 0)), leaf("smsOverGprsChannels", supported(first and 0x20 != 0)),
            leaf("ucs2", if (first and 0x10 != 0) "no preference" else "default alphabet preferred"),
            leaf("ssScreeningIndicator", ((first shr 2) and 0x03).toString()), leaf("solsa", supported(first and 0x02 != 0)),
            leaf("revisionLevel", if (first and 0x01 != 0) "R99 or later" else "before R99"),
        )
        if (b.size > 1) {
            parts += leaf("pfcFeatureMode", supported(second and 0x80 != 0))
            parts += leaf("lcsVaCapability", supported(second and 0x01 != 0))
        }
        if (b.size > 2) parts += flags(u8(b, 2), listOf("psHandoverToUtranIu", "psHandoverToEutranS1", "emmCombinedProcedures", "isr", "srvccToGeranUtran", "epc", "nf", "geranNetworkSharing"))
        if (b.size > 3) {
            val fourth = u8(b, 3)
            parts += flag("userPlaneIntegrityProtection", fourth and 0x80 != 0)
            parts += leaf("gia", joined(names(fourth and 0x78, listOf("", "GIA/4", "GIA/5", "GIA/6", "GIA/7", "", "", ""))))
            parts += flag("epcoIe", fourth and 0x04 != 0)
            parts += flag("restrictEnhancedCoverage", fourth and 0x02 != 0)
            parts += flag("dcEutraNr", fourth and 0x01 != 0)
        }
        if (b.size > 4) parts += leaf("more", AsnSchema.hex(b.copyOfRange(4, b.size)))
        return AsnNode(name, null, parts)
    }

    /** First octet of every classmark (§10.5.1.5): revision level, early classmark sending, A5/1, RF power class. */
    fun classmarkHead(octet: Int): List<AsnNode> {
        val power = octet and 0x07
        return listOf(
            leaf("revisionLevel", listOf("0 (phase 1)", "1 (phase 2)", "2 (R99 or later)", "3")[(octet shr 5) and 0x03]),
            leaf("earlyClassmarkSending", if (octet and 0x10 != 0) "implemented" else "not implemented"),
            // The bit means the algorithm is NOT available.
            leaf("a51", available(octet and 0x08 == 0)),
            leaf("rfPowerCapability", if (power == 7) "7 (irrelevant)" else "$power (class ${power + 1})"),
        )
    }

    /** Mobile station classmark 2 (§10.5.1.6): classmark 1's octet, then CS capabilities. */
    fun classmark2(name: String, b: ByteArray): AsnNode {
        if (b.isEmpty()) return leaf(name, "")
        val parts = ArrayList(classmarkHead(u8(b, 0)))
        if (b.size > 1) {
            val second = u8(b, 1)
            parts += flag("pseudoSynchronisation", second and 0x40 != 0)
            parts += leaf("ssScreeningIndicator", ((second shr 4) and 3).toString())
            parts += leaf("mtSms", supported(second and 0x08 != 0))
            parts += flag("vbsNotification", second and 0x04 != 0, "wanted", "not wanted")
            parts += flag("vgcsNotification", second and 0x02 != 0, "wanted", "not wanted")
            parts += flag("eGsmOrRGsm", second and 0x01 != 0)
        }
        if (b.size > 2) {
            val third = u8(b, 2)
            parts += leaf("classmark3", available(third and 0x80 != 0))
            parts += leaf("lcsVaCapability", supported(third and 0x20 != 0))
            parts += leaf("ucs2", if (third and 0x10 != 0) "no preference" else "default alphabet preferred")
            parts += leaf("solsa", supported(third and 0x08 != 0))
            parts += leaf("cmServicePrompt", supported(third and 0x04 != 0))
            parts += leaf("a53", available(third and 0x02 != 0))
            parts += leaf("a52", available(third and 0x01 != 0))
        }
        if (b.size > 3) parts += leaf("more", AsnSchema.hex(b.copyOfRange(3, b.size)))
        return AsnNode(name, null, parts)
    }

    /**
     * Mobile station classmark 3 (§10.5.1.7): CSN.1 bits from R99 bands and A5 algorithms to Rel-8 E-UTRA support and
     * Rel-12 extended EARFCNs, each release's part read as far as the phone sent it.
     */
    fun classmark3(name: String, b: ByteArray): AsnNode {
        val out = ArrayList<AsnNode>()
        val r = GsmBits(b)
        fun bit(name: String, yes: String = "supported", no: String = "not supported") { out += leaf(name, if (r.flag()) yes else no) }
        fun value(name: String, bits: Int) { out += leaf(name, r.bits(bits).toString()) }
        fun optional(name: String, bits: Int) { if (r.flag()) value(name, bits) }
        try {
            r.skip(1)
            val multiband = r.bits(3)
            out += leaf("bands", joined(names(multiband shl 5, listOf("GSM 1800", "E-GSM or R-GSM", "P-GSM", "", "", "", "", ""))))
            out += leaf("a5", joined(names(r.bits(4) shl 4, listOf("A5/7", "A5/6", "A5/5", "A5/4", "", "", "", ""))))
            when (multiband) {
                1, 2, 4 -> {
                    r.skip(4)
                    value("associatedRadioCapability1", 4)
                }
                5, 6 -> {
                    value("associatedRadioCapability2", 4)
                    value("associatedRadioCapability1", 4)
                }
            }
            if (r.flag()) value("rGsmAssociatedRadioCapability", 3) else out += leaf("rGsm", "not supported")
            optional("hscsdMultislotClass", 5)
            out += leaf("ucs2", if (r.flag()) "no preference" else "default alphabet preferred")
            bit("extendedMeasurement")
            if (r.flag()) {
                value("smsValue", 4)
                value("smValue", 4)
            }
            if (r.flag()) out += leaf("positioningMethods", joined(names(r.bits(5) shl 3, listOf("MS assisted E-OTD", "MS based E-OTD", "MS assisted GPS", "MS based GPS", "conventional GPS", "", "", ""))))
            optional("ecsdMultislotClass", 5)
            if (r.flag()) {
                out += leaf("8pskModulation", if (r.flag()) "uplink and downlink" else "downlink only")
                optional("8pskRfPowerCapability1", 2)
                optional("8pskRfPowerCapability2", 2)
            }
            if (r.flag()) {
                out += leaf("gsm400Bands", listOf("", "GSM 480", "GSM 450", "GSM 450 and 480")[r.bits(2)])
                value("gsm400AssociatedRadioCapability", 4)
            }
            optional("gsm850AssociatedRadioCapability", 4)
            optional("gsm1900AssociatedRadioCapability", 4)
            bit("umtsFdd")
            bit("umts384Tdd")
            bit("cdma2000")
            if (r.flag()) {
                value("dtmGprsMultislotClass", 2)
                bit("singleSlotDtm")
                optional("dtmEgprsMultislotClass", 2)
            }
            // Release 4.
            optional("singleBand", 4)
            optional("gsm750AssociatedRadioCapability", 4)
            bit("umts128Tdd")
            bit("geranFeaturePackage1")
            if (r.flag()) {
                value("extendedDtmGprsMultislotClass", 2)
                value("extendedDtmEgprsMultislotClass", 2)
            }
            // Release 5.
            optional("highMultislotCapability", 2)
            if (r.flag()) {
                val length = r.bits(4)
                out += leaf("geranIuMode", "supported")
                if (length > 0) {
                    bit("floIu")
                    r.skip(length - 1)
                }
            }
            bit("geranFeaturePackage2")
            value("gmskMultislotPowerProfile", 2)
            value("8pskMultislotPowerProfile", 2)
            // Release 6.
            if (r.flag()) {
                out += leaf("tGsm400Bands", listOf("", "T-GSM 380", "T-GSM 410", "T-GSM 380 and 410")[r.bits(2)])
                value("tGsm400AssociatedRadioCapability", 4)
            }
            optional("tGsm900AssociatedRadioCapability", 4)
            value("downlinkAdvancedReceiverPerformance", 2)
            bit("dtmEnhancements")
            if (r.flag()) {
                value("dtmGprsHighMultislotClass", 3)
                bit("offsetRequired", "required", "not required")
                optional("dtmEgprsHighMultislotClass", 3)
            }
            bit("repeatedAcch")
            // Release 7.
            optional("gsm710AssociatedRadioCapability", 4)
            optional("tGsm810AssociatedRadioCapability", 4)
            bit("cipheringModeSetting")
            bit("additionalPositioning")
            // Release 8.
            bit("eutraFdd")
            bit("eutraTdd")
            bit("eutraMeasurementAndReporting")
            bit("priorityBasedReselection")
            // Release 9.
            bit("utraCsgCellsReporting")
            value("vamosLevel", 2)
            // Release 10.
            value("tighterCapability", 2)
            bit("selectiveCipheringOfDownlinkSacch")
            // Release 11.
            value("csToPsSrvccFromGeranToUtra", 2)
            value("csToPsSrvccFromGeranToEutra", 2)
            bit("geranNetworkSharing")
            bit("eutraWidebandRsrq")
            // Release 12.
            bit("erBand")
            bit("utraMultipleFrequencyBandIndicators")
            bit("eutraMultipleFrequencyBandIndicators")
            bit("extendedTscSet")
            bit("extendedEarfcnValueRange")
        } catch (_: GsmBits.Short) {
            // An earlier-release phone stops where its release does.
        }
        return if (out.isEmpty()) leaf(name, AsnSchema.hex(b)) else AsnNode(name, null, out)
    }

    /** Supported codec list (§10.5.4.32): speech codecs per system (GSM, UMTS). */
    fun supportedCodecs(name: String, b: ByteArray): AsnNode {
        val out = ArrayList<AsnNode>()
        var at = 0
        while (at + 2 <= b.size) {
            val system = u8(b, at)
            val length = u8(b, at + 1)
            if (at + 2 + length > b.size) break
            val codecs = (0 until length).flatMap { index -> names(u8(b, at + 2 + index), CODECS.getOrNull(index) ?: List(8) { "" }) }
            out += leaf(when (system) { 0x00 -> "gsm"; 0x04 -> "umts"; else -> "system 0x%02x".format(system) }, joined(codecs))
            at += 2 + length
        }
        if (at < b.size) out += leaf("more", AsnSchema.hex(b.copyOfRange(at, b.size)))
        return AsnNode(name, null, out)
    }

    /** PS LCS capability (§10.5.5.22): supported PS positioning methods. */
    fun psLcsCapability(name: String, b: ByteArray): AsnNode =
        if (b.isEmpty()) leaf(name, "")
        else AsnNode(name, null, listOf(leaf("methods", joined(names(u8(b, 0) and 0x3F, listOf("", "", "APC", "OTD-A", "OTD-B", "GPS-A", "GPS-B", "GPS-C"))))))

    /**
     * MS radio access capability (§10.5.5.12a): per supported 2G band group, power class, A5 algorithms, GPRS/EGPRS/DTM
     * multislot classes, 8-PSK, supported 3G and LTE, later-release features; each record as long as its length says
     * (earlier-release phones end sooner). Additional bands carry only their power classes.
     */
    fun msRadioAccessCapability(name: String, b: ByteArray): AsnNode {
        val r = GsmBits(b)
        val out = ArrayList<AsnNode>()
        try {
            do {
                val type = r.bits(4)
                val record = GsmBits(slice(r, r.bits(7)))
                if (type == 0xF) {
                    val bands = ArrayList<String>()
                    try {
                        while (record.flag()) {
                            val band = technology(record.bits(4))
                            bands += "$band (GMSK class ${record.bits(3)}, 8-PSK class ${record.bits(2)})"
                        }
                    } catch (_: GsmBits.Short) {
                        // The list ends with the record.
                    }
                    out += leaf("additionalAccessTechnologies", joined(bands))
                } else {
                    out += AsnNode(technology(type), null, accessCapabilities(record))
                }
            } while (r.flag())
        } catch (_: GsmBits.Short) {
            // Truncated: keep what was read.
        }
        return if (out.isEmpty()) leaf(name, AsnSchema.hex(b)) else AsnNode(name, null, out)
    }

    private fun technology(type: Int) = RlcMacTree.ACCESS_TECHNOLOGIES.getOrNull(type)?.takeIf { it.isNotEmpty() } ?: "access technology $type"

    /** The next [count] bits of [r] as a separate octet-aligned array. */
    private fun slice(r: GsmBits, count: Int): ByteArray {
        val out = ByteArray((count + 7) / 8)
        for (index in 0 until count) if (r.flag()) out[index / 8] = (out[index / 8].toInt() or (0x80 shr (index % 8))).toByte()
        return out
    }

    /** One access technology's Content (§10.5.5.12a), up to the record's end. */
    private fun accessCapabilities(r: GsmBits): List<AsnNode> {
        val out = ArrayList<AsnNode>()
        fun bit(name: String, yes: String = "supported", no: String = "not supported") { out += leaf(name, if (r.flag()) yes else no) }
        fun value(name: String, bits: Int) { out += leaf(name, r.bits(bits).toString()) }
        fun optional(name: String, bits: Int) { if (r.flag()) value(name, bits) }
        try {
            value("rfPowerCapability", 3)
            if (r.flag()) out += leaf("a5", joined(names(r.bits(7) shl 1, listOf("A5/1", "A5/2", "A5/3", "A5/4", "A5/5", "A5/6", "A5/7", ""))))
            bit("earlyClassmarkSending", "implemented", "not implemented")
            bit("pseudoSynchronisation")
            bit("vgcs")
            bit("vbs")
            if (r.flag()) {
                optional("hscsdMultislotClass", 5)
                if (r.flag()) {
                    value("gprsMultislotClass", 5)
                    bit("gprsExtendedDynamicAllocation")
                }
                if (r.flag()) {
                    value("smsValue", 4)
                    value("smValue", 4)
                }
                optional("ecsdMultislotClass", 5)
                if (r.flag()) {
                    value("egprsMultislotClass", 5)
                    bit("egprsExtendedDynamicAllocation")
                }
                if (r.flag()) {
                    value("dtmGprsMultislotClass", 2)
                    bit("singleSlotDtm")
                    optional("dtmEgprsMultislotClass", 2)
                }
            }
            optional("8pskPowerCapability", 2)
            bit("compactInterferenceMeasurement")
            out += leaf("revisionLevel", if (r.flag()) "R99 or later" else "before R99")
            bit("umtsFdd")
            bit("umts384Tdd")
            bit("cdma2000")
            bit("umts128Tdd")
            bit("geranFeaturePackage1")
            if (r.flag()) {
                value("extendedDtmGprsMultislotClass", 2)
                value("extendedDtmEgprsMultislotClass", 2)
            }
            bit("modulationBasedMultislotClass")
            optional("highMultislotCapability", 2)
            if (r.flag()) {
                val length = r.bits(4)
                out += leaf("geranIuMode", "supported")
                if (length > 0) {
                    bit("floIu")
                    r.skip(length - 1)
                }
            }
            value("gmskMultislotPowerProfile", 2)
            value("8pskMultislotPowerProfile", 2)
            bit("multipleTbf")
            value("downlinkAdvancedReceiverPerformance", 2)
            bit("extendedRlcMacControlMessageSegmentation")
            bit("dtmEnhancements")
            if (r.flag()) {
                value("dtmGprsHighMultislotClass", 3)
                bit("offsetRequired", "required", "not required")
                optional("dtmEgprsHighMultislotClass", 3)
            }
            bit("psHandover")
            bit("dtmHandover")
            if (r.flag()) {
                value("multislotCapabilityReductionForDownlinkDualCarrier", 3)
                bit("downlinkDualCarrierForDtm")
            }
            bit("flexibleTimeslotAssignment")
            bit("ganPsHandover")
            bit("rlcNonPersistentMode")
            bit("reducedLatency")
            value("uplinkEgprs2", 2)
            value("downlinkEgprs2", 2)
            bit("eutraFdd")
            bit("eutraTdd")
            value("geranToEutraInPacketTransfer", 2)
            bit("priorityBasedReselection")
            if (r.flag()) {
                value("alternativeEftaMultislotClass", 4)
                value("eftaMultislotCapabilityReductionForDownlinkDualCarrier", 3)
            }
            bit("upperLayerPduStartForRlcUm")
            bit("emst")
            bit("mtti")
            bit("utraCsgCellsReporting")
            bit("eutraCsgCellsReporting")
            bit("dtr")
            bit("emsr")
            bit("fastDownlinkFrequencySwitching")
            value("tighterCapability", 2)
            bit("fanr")
            bit("ipa")
            bit("geranNetworkSharing")
            bit("eutraWidebandRsrq")
            bit("utraMultipleFrequencyBandIndicators")
            bit("eutraMultipleFrequencyBandIndicators")
            if (r.flag()) {
                value("dlmcNonContiguousIntraBandReception", 2)
                bit("dlmcInterBandReception")
                value("dlmcMaximumBandwidth", 2)
                value("dlmcMaximumDownlinkTimeslots", 6)
                value("dlmcMaximumDownlinkCarriers", 3)
            }
            bit("extendedTscSet")
            bit("extendedEarfcnValueRange")
        } catch (_: GsmBits.Short) {
            // The record ends at the phone's release.
        }
        return out
    }

    /**
     * Bearer capability (§10.5.4.5): what a call carries (speech or a data type) and, for speech, the supported codec
     * versions in preference order; a data call's later octets stay bytes.
     */
    fun bearerCapability(name: String, b: ByteArray): AsnNode {
        if (b.isEmpty()) return leaf(name, "")
        val first = u8(b, 0)
        val transfer = first and 0x07
        val parts = arrayListOf(
            leaf("radioChannelRequirement", listOf("0", "full rate only", "dual rate, half rate preferred", "dual rate, full rate preferred")[(first shr 5) and 3]),
            leaf("informationTransferCapability", TRANSFER_CAPABILITIES[transfer]),
        )
        var at = 1
        // Octets 3a, 3b…: speech versions, continuing while bit 8 of the previous octet is 0.
        if (first and 0x80 == 0 && (transfer == 0 || transfer == 4 || transfer == 6)) {
            val versions = ArrayList<String>()
            while (at < b.size) {
                val octet = u8(b, at++)
                if (versions.isEmpty() && octet and 0x20 != 0) parts += leaf("ctm", "supported")
                versions += SPEECH_VERSIONS[octet and 0x0F] ?: "version ${octet and 0x0F}"
                if (octet and 0x80 != 0) break
            }
            parts += leaf("speechVersions", joined(versions))
        }
        if (at < b.size) parts += leaf("more", AsnSchema.hex(b.copyOfRange(at, b.size)))
        return AsnNode(name, null, parts)
    }

    private val TRANSFER_CAPABILITIES = listOf("speech", "unrestricted digital information", "3.1 kHz audio", "facsimile group 3", "auxiliary speech", "other", "auxiliary speech", "reserved")
    private val SPEECH_VERSIONS = mapOf(
        0x0 to "GSM FR", 0x2 to "GSM EFR", 0x4 to "FR AMR", 0x6 to "OFR AMR-WB", 0x8 to "FR AMR-WB",
        0x1 to "GSM HR", 0x5 to "HR AMR", 0x7 to "OHR AMR-WB", 0xB to "OHR AMR",
    )

    // ── Helpers ───────────────────────────────────────────────────────

    /** An octet's flags from a table of eight names, bit 8 first; null for spare bits. */
    private fun flags(octet: Int, table: List<String?>): List<AsnNode> =
        table.mapIndexedNotNull { bit, name -> name?.let { flag(it, octet and (0x80 shr bit) != 0) } }

    /** Flags of octets from [from], one table per octet, then the remaining bytes. */
    private fun octets(b: ByteArray, from: Int, tables: List<List<String?>>): List<AsnNode> {
        val out = ArrayList<AsnNode>()
        for ((index, table) in tables.withIndex()) {
            val at = from + index
            if (at >= b.size) return out
            out += flags(u8(b, at), table)
        }
        if (from + tables.size < b.size) out += leaf("more", AsnSchema.hex(b.copyOfRange(from + tables.size, b.size)))
        return out
    }

    /** Labels of the set bits of [octet], bit 8 first; empty labels are skipped. */
    private fun names(octet: Int, labels: List<String>): List<String> = (0..7).filter { octet and (0x80 shr it) != 0 }.mapNotNull { labels.getOrNull(it)?.takeIf(String::isNotEmpty) }

    private fun list(name: String, octet: Int, labels: List<String>) = leaf(name, joined(names(octet, labels)))

    private fun joined(names: List<String>) = names.joinToString(", ").ifEmpty { "none" }

    private fun flag(name: String, on: Boolean, yes: String = "supported", no: String = "not supported") = leaf(name, if (on) yes else no)

    private fun supported(on: Boolean) = if (on) "supported" else "not supported"

    private fun available(on: Boolean) = if (on) "available" else "not available"

    private val EEA = listOf("EEA0", "128-EEA1", "128-EEA2", "128-EEA3", "EEA4", "EEA5", "EEA6", "EEA7")
    private val EIA = listOf("EIA0", "128-EIA1", "128-EIA2", "128-EIA3", "EIA4", "EIA5", "EIA6")
    private val UEA = (0..7).map { "UEA$it" }
    private val UIA = listOf("", "UIA1", "UIA2", "UIA3", "UIA4", "UIA5", "UIA6", "UIA7")
    private val GEA_1_7 = listOf("", "GEA/1", "GEA/2", "GEA/3", "GEA/4", "GEA/5", "GEA/6", "GEA/7")
    private val NEA = listOf("5G-EA0", "128-5G-EA1", "128-5G-EA2", "128-5G-EA3", "5G-EA4", "5G-EA5", "5G-EA6", "5G-EA7")
    private val NIA = listOf("5G-IA0", "128-5G-IA1", "128-5G-IA2", "128-5G-IA3", "5G-IA4", "5G-IA5", "5G-IA6", "5G-IA7")
    private val EMERGENCY = listOf("not supported", "NR connected to 5GCN", "E-UTRA connected to 5GCN", "both")

    /** Codec bitmap per octet (§10.5.4.32; TS 26.103 table 10.5.4.32.1). */
    private val CODECS = listOf(
        listOf("TDMA EFR", "UMTS AMR 2", "UMTS AMR", "HR AMR", "FR AMR", "GSM EFR", "GSM HR", "GSM FR"),
        listOf("", "UMTS EVS", "OHR AMR-WB", "OFR AMR-WB", "OHR AMR", "UMTS AMR-WB", "FR AMR-WB", "PDC EFR"),
    )

    /** Octets 7–12 of the UE network capability (§9.9.3.34). */
    private val UE_NETWORK_FLAGS = listOf(
        listOf("proseDirectDiscovery", "prose", "h245AfterSrvcc", "accessClassControlForCsfb", "lpp", "lcsNotification", "srvccTo1xCs", "notification"),
        listOf("epco", "hcCpCiot", "erWithoutPdn", "s1uData", "upCiot", "cpCiot", "proseRelay", "proseDirectCommunication"),
        listOf("bearers15", "serviceGapControl", "n1Mode", "dcnr", "cpDataBackoff", "restrictEc", "v2xPc5", "multipleDrb"),
        listOf("rejectPagingRequest", "pagingIndicationForVoice", "nasSignallingConnectionRelease", "v2xNrPc5", "upMtEdt", "cpMtEdt", "wakeUpSignalAssistance", "racs"),
        listOf("mintEps", "ohrCpCiot", "sfso", "atuc", "coarseLocationReporting", "edc", "ptcc", "pagingRestriction"),
        listOf(null, null, null, null, null, null, null, "nonSatelliteLowerPlmnSelection"),
    )

    /** 5GMM capability (§9.11.3.1), octet by octet. */
    private val MM_CAPABILITY_FLAGS = listOf(
        listOf("serviceGapControl", "iphcCpCiot", "n3Data", "cpCiot", "restrictEc", "lpp", "hoAttach", "s1Mode"),
        listOf("racs", "nssaa", "lcs5g", "v2xNrPc5", "v2xEutraPc5", "v2x", "upCiot", "srvccToUtran"),
        listOf("proseL2Relay", "proseDirectCommunication", "proseDirectDiscovery", "extendedRejectedNssai", "ehcCpCiot", "multipleUp", "wakeUpSignalAssistance", "cag"),
        listOf("pagingRestriction", "rejectPagingRequest", "pagingIndicationForVoice", "n1NasSignallingConnectionRelease", "nrPagingSubgroups", "proseL3Remote", "proseL2Remote", "proseL3Relay"),
        listOf("mpsIndicatorUpdate", "uas", "nsag", "extendedCag", "sorSnpnSi", "eventNotification", "mint", "nssrg"),
        listOf("sliceBasedTngfSelection", "networkSliceReplacement", "ladnPerDnnAndSlice", "ranTimingReconnection", "enhancedCag", "equivalentSnpns", "rcman", "rcmap"),
        listOf("proseL2End", "proseL3U2uRelay", "proseL2U2uRelay", "slPositioningServer", "sliceBasedN3iwfSelection", "unavailabilityPeriod", "a2xNrPc5", "a2xEutraPc5"),
        listOf("a2xUu", "sliceLocationValidity", "sliceTimeValidity", "supl", "lcsUpp", "partialNetworkSlice", "rangingAndSlPositioning", "proseL3End"),
        listOf("lpWuspsAssistance", "atuc", "rslpWithProseUe", "rslpWithV2xUe", "networkSliceUsageControl", "rslpForLocatedUe", "verifiedLocationOverSatellite", "mcsIndicatorUpdate"),
        listOf("lpWusDisabling", "ef5l", "mintEps", "proseL2IntermediateRelay", "proseL3IntermediateRelay", "mlcsup", "proseMultiHop", "ophpae"),
        listOf(null, null, null, null, "lcsContinuityForDeferredLocation", null, null, "nonSatelliteLowerPlmnSelection"),
    )

    private fun u8(b: ByteArray, at: Int) = b[at].toInt() and 0xFF
    private fun leaf(name: String, value: String) = AsnNode(name, value, emptyList())
}
