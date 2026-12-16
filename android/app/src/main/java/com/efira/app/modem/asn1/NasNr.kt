package com.efira.app.modem.asn1

import com.efira.app.modem.Pco

/**
 * 5G NAS (TS 24.501) decoder: the header (security type, message type) and, for informative messages, their IEs:
 * registration (type, identity, slices, network feature support, where IMS voice over 3GPP = VoNR), service,
 * authentication and security mode, de-registration, network name and time, transports (the nested session message or
 * UE policies/URSP via UePolicy, with DNN and slice) and sessions (type, address, AMBR, QoS rules and flows, mapped EPS
 * bearers, PCOs via ConfigurationOptions). The rest stays bytes ("informationElements").
 *
 * Optional IEs follow TS 24.007 §11.2.4 as used by 24.501: IEI 0x80 and up is a half octet (type 1), 0x70–0x7F has a
 * two-octet length (TLV-E), the few fixed-length ones (TV) are known by IEI, all others have a one-octet length (TLV).
 * An IEI means different IEs in different messages (0x34: emergency numbers in a registration accept, additional
 * request result in a service accept), so messages with many IEs have their own table.
 */
internal object NasNr {
    fun decode(message: ByteArray, trace: NasTrace? = null): AsnNode? {
        if (message.size < 3) return null
        val parts = ArrayList<AsnNode>()
        when (u8(message, 0)) {
            SM -> {
                if (message.size < 4) return null
                parts += leaf("extendedProtocolDiscriminator", "5GS session management")
                parts += leaf("pduSessionIdentity", u8(message, 1).toString())
                parts += leaf("procedureTransactionIdentity", u8(message, 2).toString())
                val type = u8(message, 3)
                parts += leaf("messageType", "0x%02x".format(type))
                body(parts, message, 4, trace) { sm(type, it) }
                return AsnNode("5GSM", null, parts)
            }
            MM -> {
                parts += leaf("extendedProtocolDiscriminator", "5GS mobility management")
                val security = u8(message, 1) and 0x0F
                parts += leaf("securityHeaderType", SECURITY.getOrElse(security) { security.toString() })
                if (security == 0) {
                    val type = u8(message, 2)
                    parts += leaf("messageType", "0x%02x".format(type))
                    body(parts, message, 3, trace) { mm(type, it) }
                } else {
                    if (message.size < 7) return null
                    parts += leaf("messageAuthenticationCode", AsnSchema.hex(message.copyOfRange(2, 6)))
                    parts += leaf("sequenceNumber", u8(message, 6).toString())
                    trace?.element("messageAuthenticationCode", 2, 4)
                    trace?.end(7)
                    val inner = if (security == 1 || security == 3) decode(message.copyOfRange(7, message.size), trace?.shifted(7)) else null
                    if (inner == null) trace?.done()
                    if (inner != null) parts += AsnNode("message", null, inner.children) else rest(parts, message, 7, "ciphered")
                }
                return AsnNode("5GMM", null, parts)
            }
            else -> return null
        }
    }

    /**
     * A message's fields from [from]; anything not described stays bytes. On a parse failure the fields before the IE
     * that doesn't fit are kept, followed by the bytes from that IE on.
     */
    private fun body(parts: MutableList<AsnNode>, message: ByteArray, from: Int, trace: NasTrace?, read: (Reader) -> Unit) {
        trace?.end(from)
        val reader = Reader(message, from, trace)
        try {
            read(reader)
        } catch (_: IndexOutOfBoundsException) {
            parts += reader.out
            rest(parts, message, reader.read)
            return
        }
        parts += reader.out
        trace?.done()
        rest(parts, message, reader.at)
    }

    private class Reader(val b: ByteArray, var at: Int, val trace: NasTrace?) {
        val out = ArrayList<AsnNode>()

        /** Start of the last octets read (a field's value). */
        private var valueAt = at
        private var valueSize = 0

        /** End of the last successfully read field. */
        var read = at
        fun u8(): Int = (b[at++].toInt() and 0xFF).also { value(1) }
        fun take(count: Int): ByteArray {
            if (count < 0 || at + count > b.size) throw IndexOutOfBoundsException()
            return b.copyOfRange(at, at + count).also {
                at += count
                value(count)
            }
        }
        private fun value(size: Int) {
            valueAt = at - size
            valueSize = size
        }
        fun lv(): ByteArray = take(u8())
        fun lve(): ByteArray = take((u8() shl 8) or u8())
        fun add(node: AsnNode) {
            out += node
            read = at
            trace?.element(node.name, valueAt, valueSize)
            trace?.end(at)
        }

        /** A field in the low nibble of the last octet read; the high nibble is its IEI. */
        fun half(node: AsnNode) {
            out += node
            read = at
            trace?.half(node.name, valueAt, upper = false)
            trace?.end(at)
        }
    }

    // ── 5GMM ──────────────────────────────────────────────────────────

    private fun mm(type: Int, r: Reader) {
        when (type) {
            0x41 -> {
                val octet = r.u8()
                r.add(leaf("registrationType", REGISTRATION_TYPES.getOrElse(octet and 7) { (octet and 7).toString() } + if (octet and 8 != 0) ", follow-on request pending" else ""))
                r.add(leaf("ngKsi", keySet(octet shr 4)))
                r.add(identity("mobileIdentity", r.lve()))
                optional(r, REGISTRATION_REQUEST, REGISTRATION_REQUEST_HALVES)
            }
            0x42 -> {
                r.add(leaf("registrationResult", registrationResult(r.lv())))
                optional(r, REGISTRATION_ACCEPT, REGISTRATION_ACCEPT_HALVES)
            }
            // Rejects, authentication failure (UE side) and status: the 5GMM cause comes first.
            0x44, 0x4D, 0x59, 0x5F, 0x64 -> {
                r.add(leaf("mmCause", mmCause(r.u8())))
                optional(r, when (type) { 0x44 -> REGISTRATION_REJECT; 0x4D -> SERVICE_REJECT; 0x59 -> AUTHENTICATION; else -> MM_OPTIONS })
            }
            0x45 -> {
                val octet = r.u8()
                r.add(leaf("deregistrationType", deregistration(octet and 0x0F)))
                r.add(leaf("ngKsi", keySet(octet shr 4)))
                r.add(identity("mobileIdentity", r.lve()))
                optional(r, mapOf(0x71 to nasMessageContainer))
            }
            0x47 -> {
                r.add(leaf("deregistrationType", deregistration(r.u8() and 0x0F)))
                optional(r, MM_OPTIONS)
            }
            0x4C -> {
                val octet = r.u8()
                r.add(leaf("ngKsi", keySet(octet and 0x0F)))
                r.add(leaf("serviceType", SERVICE_TYPES.getOrElse(octet shr 4) { "${octet shr 4}" }))
                r.add(identity("sTmsi", r.lve()))
                optional(r, SERVICE_REQUEST)
            }
            0x4E -> optional(r, SERVICE_ACCEPT)
            // Network slice-specific authentication (§8.2.31–8.2.33): the slice, and EAP.
            0x50, 0x51, 0x52 -> {
                r.add(leaf("sNssai", slice(r.lv())))
                r.add(leaf("eapMessage", AsnSchema.hex(r.lve())))
            }
            0x54 -> optional(r, CONFIGURATION_UPDATE, CONFIGURATION_UPDATE_HALVES)
            // Authentication (§8.2.1–8.2.5): ngKSI and ABBA, then the challenge (RAND, AUTN) or EAP; the phone's RES*.
            0x56 -> {
                r.half(leaf("ngKsi", keySet(r.u8() and 0x0F)))
                r.add(leaf("abba", AsnSchema.hex(r.lv())))
                optional(r, AUTHENTICATION, fixed = AUTHENTICATION_FIXED)
            }
            0x57, 0x58 -> optional(r, AUTHENTICATION)
            0x5A -> {
                r.half(leaf("ngKsi", keySet(r.u8() and 0x0F)))
                r.add(leaf("eapMessage", AsnSchema.hex(r.lve())))
                optional(r, AUTHENTICATION)
            }
            0x5B -> r.add(leaf("identityType", IDENTITY_TYPES.getOrElse(r.u8() and 7) { "?" }))
            0x5C -> r.add(identity("mobileIdentity", r.lve()))
            0x5D -> {
                val algorithms = r.u8()
                r.add(AsnNode("selectedNasSecurityAlgorithms", null, listOf(leaf("ciphering", "5G-EA${algorithms shr 4}"), leaf("integrity", "5G-IA${algorithms and 0x0F}"))))
                r.add(leaf("ngKsi", keySet(r.u8() and 0x0F)))
                r.add(NasCapabilities.ueSecurityCapability("replayedUeSecurityCapabilities", r.lv()))
                optional(r, SECURITY_OPTIONS, SECURITY_HALVES)
            }
            // IMEISV if requested, and the initial registration or service request, now complete and unciphered.
            0x5E -> optional(r, SECURITY_MODE_COMPLETE)
            0x67, 0x68 -> {
                val kind = r.u8() and 0x0F
                r.add(leaf("payloadContainerType", payloadType(kind)))
                r.add(payload(kind, r.lve()))
                if (type == 0x67) optional(r, UL_NAS_TRANSPORT, UL_NAS_TRANSPORT_HALVES) else optional(r, DL_NAS_TRANSPORT)
            }
        }
    }

    // ── 5GSM ──────────────────────────────────────────────────────────

    private fun sm(type: Int, r: Reader) {
        // PCO containers differ by direction.
        val options = if (type in SM_UPLINK) SM_UP else SM_DOWN
        when (type) {
            0xC1 -> {
                r.add(integrityRate("integrityProtectionMaximumDataRate", r.take(2)))
                optional(r, options, SM_HALVES)
            }
            0xC2 -> {
                val octet = r.u8()
                r.add(leaf("selectedPduSessionType", sessionType(octet and 7)))
                r.add(leaf("selectedSscMode", "SSC mode ${(octet shr 4) and 7}"))
                r.add(qosRules("authorizedQosRules", r.lve()))
                r.add(ambr("sessionAmbr", r.lv()))
                optional(r, options, SM_HALVES)
            }
            0xC3, 0xCA, 0xCD, 0xD2, 0xD3, 0xD6 -> {
                r.add(leaf("smCause", smCause(r.u8())))
                optional(r, options, SM_HALVES)
            }
            0xC9, 0xCB, 0xCC, 0xD1, 0xD4 -> optional(r, options, SM_HALVES)
        }
    }

    // ── Optional IEs ──────────────────────────────────────────────────

    private class Element(val name: String, val show: (String, ByteArray) -> AsnNode = { name, b -> leaf(name, AsnSchema.hex(b)) })

    /** Fixed lengths (IEI included) of the TV IEs in these messages. */
    private val FIXED = mapOf(0x12 to 2, 0x58 to 2, 0x59 to 2, 0x56 to 2, 0x55 to 3, 0x52 to 7, 0x46 to 2, 0x47 to 8, 0x57 to 2, 0x13 to 3)

    private fun optional(r: Reader, known: Map<Int, Element>, halves: Map<Int, String> = emptyMap(), fixed: Map<Int, Int> = FIXED) {
        // A registration request's payload is decoded by the type given in the preceding half octet.
        var payloadKind: Int? = null
        while (r.at < r.b.size) {
            val iei = r.u8()
            if (iei >= 0x80) {
                // Half octet: the high nibble is the IEI, the low one the value.
                val element = halves[iei shr 4]
                if (element == "payloadContainerType") payloadKind = iei and 0x0F
                r.half(leaf(element ?: "element 0x%X".format(iei shr 4), HALF_VALUES[element]?.invoke(iei and 0x0F) ?: (iei and 0x0F).toString()))
                continue
            }
            val value = when {
                iei in fixed -> r.take(fixed.getValue(iei) - 1)
                iei in 0x70..0x7F -> r.lve()
                else -> r.lv()
            }
            val element = known[iei]
            r.add(
                when {
                    element == null -> leaf("element 0x%02x".format(iei), AsnSchema.hex(value))
                    element.name == "payloadContainer" && payloadKind != null -> payload(payloadKind, value)
                    else -> element.show(element.name, value)
                },
            )
        }
    }

    /** Payload container (§9.11.3.39), decoded in place: a session message, an SMS, or a UE policy message (URSP, UE state). */
    private fun payload(kind: Int, b: ByteArray): AsnNode {
        val inner = when (kind) {
            1 -> decode(b)?.children
            2 -> NasGsm.sms("payloadContainer", b)?.children
            5 -> UePolicy.decode(b)
            else -> null
        }
        return if (inner != null) AsnNode("payloadContainer", null, inner) else leaf("payloadContainer", AsnSchema.hex(b))
    }

    private fun payloadType(kind: Int): String = PAYLOAD_TYPES.getOrElse(kind) { kind.toString() }

    /**
     * Names for half-octet IE values (others are shown as numbers): request types (§9.11.3.47) and NSSAI inclusion
     * modes (§9.11.3.37A).
     */
    private val HALF_VALUES: Map<String, (Int) -> String> = mapOf(
        "requestType" to { value ->
            listOf("", "initial request", "existing PDU session", "initial emergency request", "existing emergency PDU session", "modification request", "MA PDU request")
                .getOrNull(value)?.takeIf { it.isNotEmpty() }?.let { "$value ($it)" } ?: value.toString()
        },
        "nssaiInclusionMode" to { value -> "ABCD"[value and 3].toString() },
        "payloadContainerType" to ::payloadType,
    )

    /** Half-octet IEIs in session messages, which differ from those in mobility messages. */
    private val SM_HALVES = mapOf(0x8 to "alwaysOnPduSessionIndication", 0x9 to "pduSessionType", 0xA to "sscMode", 0xB to "alwaysOnPduSessionRequested", 0xC to "controlPlaneOnlyIndication")

    /** Security mode command IEs (§8.2.25); the EPS algorithms for a move to LTE are two octets without a length. */
    private val SECURITY_HALVES = mapOf(0xE to "imeisvRequest")
    private val SECURITY_OPTIONS = mapOf(
        0x57 to Element("selectedEpsNasSecurityAlgorithms") { name, b ->
            AsnNode(name, null, listOf(leaf("ciphering", "EEA${(u8(b, 0) shr 4) and 7}"), leaf("integrity", "EIA${u8(b, 0) and 7}")))
        },
        0x36 to Element("additional5gSecurityInformation", NasCapabilities::additionalSecurityInformation),
        // More than 5 octets: the network replayed the phone's whole S1 UE network capability.
        0x19 to Element("replayedS1UeSecurityCapabilities") { name, b -> if (b.size > 5) NasCapabilities.ueNetworkCapability(name, b) else NasCapabilities.securityCapability(name, b) },
        0x78 to Element("eapMessage"), 0x38 to Element("abba"),
    )

    // IEs shared by several messages.
    private val guti = Element("guti") { name, b -> identity(name, b) }
    private val mmCauseElement = Element("mmCause") { name, b -> leaf(name, mmCause(u8(b, 0))) }
    private val pduSessionStatus = Element("pduSessionStatus", ::sessions)
    private val uplinkDataStatus = Element("uplinkDataStatus", ::sessions)
    private val allowedPduSessionStatus = Element("allowedPduSessionStatus", ::sessions)
    private val reactivationResult = Element("pduSessionReactivationResult") { name, b ->
        leaf(name, sessionIds(b).let { if (it.isEmpty()) "none failed" else "failed: ${it.joinToString(", ")}" })
    }
    private val nasMessageContainer = Element("nasMessageContainer", ::container)
    private val taiList = Element("taiList") { name, b -> NasLte.taiList(name, b, tac = 3) }
    private val allowedNssai = Element("allowedNssai", ::nssai)
    private val configuredNssai = Element("configuredNssai", ::nssai)
    private val epsBearerContextStatus = Element("epsBearerContextStatus", NasLte::bearers)
    private val networkNames = mapOf(
        0x43 to Element("fullNameForNetwork", NasLte::networkName), 0x45 to Element("shortNameForNetwork", NasLte::networkName),
        0x46 to Element("localTimeZone", NasLte::timeZone), 0x47 to Element("universalTimeAndLocalTimeZone", NasLte::timeAndZone),
        0x49 to Element("networkDaylightSavingTime", NasLte::daylightSaving),
    )

    /** IEs of messages without their own table: 5GMM cause, back-off timer. */
    private val MM_OPTIONS = mapOf(
        0x58 to mmCauseElement, 0x5F to Element("t3346Value", ::timer2), 0x6B to Element("t3448Value", ::timer2), 0x78 to Element("eapMessage"),
    )

    /** Registration request (§8.2.6). */
    private val REGISTRATION_REQUEST = mapOf(
        0x10 to Element("mmCapability", NasCapabilities::mmCapability), 0x2E to Element("ueSecurityCapability", NasCapabilities::ueSecurityCapability),
        0x2F to Element("requestedNssai", ::nssai), 0x52 to Element("lastVisitedRegisteredTai", ::tai),
        0x17 to Element("s1UeNetworkCapability", NasCapabilities::ueNetworkCapability), 0x40 to uplinkDataStatus, 0x50 to pduSessionStatus,
        0x2B to Element("ueStatus", NasCapabilities::ueStatus), 0x77 to Element("additionalGuti") { name, b -> identity(name, b) }, 0x25 to allowedPduSessionStatus,
        0x18 to Element("ueUsageSetting") { name, b -> leaf(name, if (u8(b, 0) and 0x01 != 0) "data centric" else "voice centric") },
        0x51 to Element("requestedDrxParameters", ::drx),
        // Registration from LTE: the attach or TAU request that would have been sent there (integrity protected only).
        0x70 to Element("epsNasMessageContainer") { name, b -> NasLte.decode(b, uplink = true)?.let { AsnNode(name, null, it.children) } ?: leaf(name, AsnSchema.hex(b)) },
        0x74 to Element("ladnIndication"), 0x7B to Element("payloadContainer"), 0x53 to Element("updateType", NasCapabilities::updateType),
        0x41 to Element("mobileStationClassmark2", NasCapabilities::classmark2), 0x42 to Element("supportedCodecs", NasCapabilities::supportedCodecs), 0x71 to nasMessageContainer, 0x60 to epsBearerContextStatus, 0x6E to Element("requestedExtendedDrxParameters"),
        0x6A to Element("t3324Value", ::timer3), 0x67 to Element("ueRadioCapabilityId"), 0x35 to Element("requestedMappedNssai"),
        0x48 to Element("additionalInformationRequested"), 0x29 to Element("ueRequestType"), 0x28 to Element("pagingRestriction"),
        0x3B to Element("requestedT3512Value", ::timer3),
    )
    private val REGISTRATION_REQUEST_HALVES = mapOf(0xC to "nonCurrentNativeNasKeySetIdentifier", 0xB to "micoIndication", 0x8 to "payloadContainerType", 0x9 to "networkSlicingIndication", 0xA to "n5gcIndication")

    /** Registration accept (§8.2.7). */
    private val REGISTRATION_ACCEPT = networkNames + mapOf(
        0x77 to guti, 0x4A to Element("equivalentPlmns") { name, b -> NasLte.plmnList(name, b) }, 0x54 to taiList, 0x15 to allowedNssai,
        0x11 to Element("rejectedNssai"), 0x31 to configuredNssai, 0x21 to Element("networkFeatureSupport", NasCapabilities::networkFeatureSupport), 0x50 to pduSessionStatus,
        0x26 to reactivationResult, 0x72 to Element("pduSessionReactivationResultErrorCause"), 0x79 to Element("ladnInformation"),
        0x27 to Element("serviceAreaList"), 0x5E to Element("t3512Value", ::timer3), 0x5D to Element("nonThreeGppDeregistrationTimer", ::timer2),
        0x16 to Element("t3502Value", ::timer2), 0x34 to Element("emergencyNumberList", NasLte::emergencyNumbers), 0x7A to Element("extendedEmergencyNumberList"),
        0x73 to Element("sorTransparentContainer"), 0x78 to Element("eapMessage"), 0x76 to Element("operatorDefinedAccessCategoryDefinitions"),
        0x51 to Element("negotiatedDrxParameters", ::drx), 0x60 to epsBearerContextStatus, 0x6E to Element("negotiatedExtendedDrxParameters"),
        0x6C to Element("t3447Value", ::timer3), 0x6B to Element("t3448Value", ::timer2), 0x6A to Element("t3324Value", ::timer3),
        0x67 to Element("ueRadioCapabilityId"), 0x39 to Element("pendingNssai", ::nssai), 0x74 to Element("cipheringKeyData"),
        0x75 to Element("cagInformationList"), 0x1B to Element("truncated5gSTmsiConfiguration"), 0x68 to Element("extendedRejectedNssai"),
        0x70 to Element("nssrgInformation"), 0x71 to Element("extendedCagInformationList"),
    )
    private val REGISTRATION_ACCEPT_HALVES = mapOf(0xB to "micoIndication", 0x9 to "networkSlicingIndication", 0xA to "nssaiInclusionMode", 0xD to "non3gppNwProvidedPolicies", 0xE to "radioCapabilityIdDeletion")

    /** Registration reject (§8.2.9), after the cause. */
    private val REGISTRATION_REJECT = MM_OPTIONS + mapOf(
        0x16 to Element("t3502Value", ::timer2), 0x69 to Element("rejectedNssai"), 0x75 to Element("cagInformationList"), 0x68 to Element("extendedRejectedNssai"),
        0x3A to Element("lowerBoundTimerValue", ::timer3), 0x62 to Element("extended5gmmCause"),
    )

    /** Service request (§8.2.16): non-cleartext IEs go ciphered in the NAS message container. */
    private val SERVICE_REQUEST = mapOf(
        0x40 to uplinkDataStatus, 0x50 to pduSessionStatus, 0x25 to allowedPduSessionStatus, 0x71 to nasMessageContainer,
        0x29 to Element("ueRequestType"), 0x28 to Element("pagingRestriction"),
    )

    /** Service accept (§8.2.17): which sessions are active and which failed to reactivate. */
    private val SERVICE_ACCEPT = MM_OPTIONS + mapOf(
        0x50 to pduSessionStatus, 0x26 to reactivationResult, 0x72 to Element("pduSessionReactivationResultErrorCause"),
        0x34 to Element("additionalRequestResult"),
    )

    /** Service reject (§8.2.18), after the cause. */
    private val SERVICE_REJECT = MM_OPTIONS + mapOf(0x50 to pduSessionStatus, 0x75 to Element("cagInformationList"), 0x3A to Element("lowerBoundTimerValue", ::timer3))

    /** Configuration update command (§8.2.19). */
    private val CONFIGURATION_UPDATE = networkNames + mapOf(
        0x77 to guti, 0x54 to taiList, 0x15 to allowedNssai, 0x27 to Element("serviceAreaList"), 0x79 to Element("ladnInformation"),
        0x31 to configuredNssai, 0x11 to Element("rejectedNssai"), 0x76 to Element("operatorDefinedAccessCategoryDefinitions"),
        0x6C to Element("t3447Value", ::timer3), 0x75 to Element("cagInformationList"), 0x67 to Element("ueRadioCapabilityId"),
        0x44 to Element("registrationResult") { name, b -> leaf(name, registrationResult(b)) }, 0x1B to Element("truncated5gSTmsiConfiguration"),
        0x68 to Element("extendedRejectedNssai"), 0x70 to Element("nssrgInformation"), 0x71 to Element("extendedCagInformationList"),
    )
    private val CONFIGURATION_UPDATE_HALVES = mapOf(
        0xD to "configurationUpdateIndication", 0xB to "micoIndication", 0x9 to "networkSlicingIndication", 0xF to "smsIndication",
        0xA to "radioCapabilityIdDeletion", 0xC to "additionalConfigurationIndication", 0xE to "priorityIndication",
    )

    /**
     * Authentication request, response, reject, failure and result (§8.2.1–8.2.5): the 5G AKA challenge (RAND, AUTN)
     * and the response (RES*), or EAP; AUTS on a sequence number mismatch.
     */
    private val AUTHENTICATION = mapOf(
        0x21 to Element("authenticationParameterRand"), 0x20 to Element("authenticationParameterAutn", NasGsm::autn), 0x78 to Element("eapMessage"),
        0x2D to Element("authenticationResponseParameter"), 0x30 to Element("authenticationFailureParameter", NasGsm::auts), 0x38 to Element("abba"),
    )

    /** RAND is 16 octets without a length (TV). */
    private val AUTHENTICATION_FIXED = FIXED + (0x21 to 17)

    /** Security mode complete (§8.2.26). */
    private val SECURITY_MODE_COMPLETE = mapOf(
        0x77 to Element("imeisv") { name, b -> identity(name, b) }, 0x71 to nasMessageContainer,
        0x78 to Element("nonImeisvPei") { name, b -> identity(name, b) },
    )

    /** UL NAS transport (§8.2.10), after the payload. */
    private val UL_NAS_TRANSPORT = mapOf(
        0x12 to Element("pduSessionIdentity") { name, b -> leaf(name, u8(b, 0).toString()) },
        0x59 to Element("oldPduSessionIdentity") { name, b -> leaf(name, u8(b, 0).toString()) },
        0x22 to Element("sNssai") { name, b -> leaf(name, slice(b)) }, 0x25 to Element("dnn") { name, b -> leaf(name, dnn(b)) },
        0x24 to Element("additionalInformation"),
    )
    private val UL_NAS_TRANSPORT_HALVES = mapOf(0x8 to "requestType", 0xA to "maPduSessionInformation", 0xF to "releaseAssistanceIndication", 0x9 to "payloadContainerInformation")

    /** DL NAS transport (§8.2.11), after the payload. */
    private val DL_NAS_TRANSPORT = mapOf(
        0x12 to Element("pduSessionIdentity") { name, b -> leaf(name, u8(b, 0).toString()) }, 0x24 to Element("additionalInformation"),
        0x58 to mmCauseElement, 0x37 to Element("backOffTimerValue", ::timer3), 0x3A to Element("lowerBoundTimerValue", ::timer3),
    )

    private val SM_OPTIONS = mapOf(
        0x59 to Element("smCause") { name, b -> leaf(name, smCause(u8(b, 0))) },
        0x29 to Element("pduAddress", ::pduAddress),
        0x22 to Element("sNssai") { name, b -> leaf(name, slice(b)) },
        0x25 to Element("dnn") { name, b -> leaf(name, dnn(b)) },
        0x2A to Element("sessionAmbr", ::ambr),
        0x79 to Element("qosFlowDescriptions", ::flows),
        0x7A to Element("authorizedQosRules", ::qosRules), 0x75 to Element("mappedEpsBearerContexts", ::mappedBearers), 0x28 to Element("smCapability", NasCapabilities::smCapability),
        0x56 to Element("rqTimerValue", NasLte::timer),
        0x55 to Element("maximumNumberOfSupportedPacketFilters") { name, b -> leaf(name, if (b.size == 2) ((u8(b, 0) shl 3) or (u8(b, 1) shr 5)).toString() else AsnSchema.hex(b)) },
        0x13 to Element("integrityProtectionMaximumDataRate", ::integrityRate),
    )

    /** Uplink session messages; the rest are downlink (§8.3). */
    private val SM_UPLINK = setOf(0xC1, 0xC6, 0xC9, 0xCC, 0xCD, 0xD1, 0xD4)
    private val SM_UP = SM_OPTIONS + (0x7B to Element("extendedProtocolConfigurationOptions") { name, b -> ConfigurationOptions.decode(name, b, uplink = true) })
    private val SM_DOWN = SM_OPTIONS + (0x7B to Element("extendedProtocolConfigurationOptions") { name, b -> ConfigurationOptions.decode(name, b, uplink = false) })

    // ── Values ────────────────────────────────────────────────────────

    /**
     * 5GS mobile identity (§9.11.3.4): SUCI (with protection scheme; MSIN in clear for the null scheme), 5G-GUTI,
     * 5G-S-TMSI, IMEI(SV).
     */
    internal fun identity(name: String, b: ByteArray): AsnNode {
        if (b.isEmpty()) return leaf(name, "none")
        val kind = u8(b, 0) and 7
        val parts = ArrayList<AsnNode>()
        parts += leaf("type", IDENTITY_TYPES.getOrElse(kind) { kind.toString() })
        when (kind) {
            1 -> if (b.size >= 8) {
                val format = (u8(b, 0) shr 4) and 7
                parts += leaf("supiFormat", if (format == 0) "IMSI" else if (format == 1) "network specific identifier" else format.toString())
                if (format == 0) {
                    parts += leaf("plmn", NasLte.plmn(b, 1))
                    val scheme = u8(b, 6) and 0x0F
                    parts += leaf("protectionScheme", SCHEMES.getOrElse(scheme) { "scheme $scheme" })
                    parts += leaf("homeNetworkPublicKeyIdentifier", u8(b, 7).toString())
                    val output = b.copyOfRange(8, b.size)
                    parts += leaf("schemeOutput", if (scheme == 0) bcd(output) else AsnSchema.hex(output))
                }
            }
            2 -> if (b.size >= 11) {
                parts += leaf("plmn", NasLte.plmn(b, 1))
                parts += leaf("amfRegionId", u8(b, 4).toString())
                parts += leaf("amfSetId", ((u8(b, 5) shl 2) or (u8(b, 6) shr 6)).toString())
                parts += leaf("amfPointer", (u8(b, 6) and 0x3F).toString())
                parts += leaf("tmsi", AsnSchema.hex(b.copyOfRange(7, 11)))
            }
            4 -> if (b.size >= 7) {
                parts += leaf("amfSetId", ((u8(b, 1) shl 2) or (u8(b, 2) shr 6)).toString())
                parts += leaf("amfPointer", (u8(b, 2) and 0x3F).toString())
                parts += leaf("tmsi", AsnSchema.hex(b.copyOfRange(3, 7)))
            }
            3, 5 -> parts += leaf("digits", ((u8(b, 0) shr 4).takeIf { it < 10 }?.toString() ?: "") + bcd(b.copyOfRange(1, b.size)))
            else -> parts += leaf("bytes", AsnSchema.hex(b))
        }
        return AsnNode(name, null, parts)
    }

    /** NSSAI: consecutive length-prefixed S-NSSAIs. */
    private fun nssai(name: String, b: ByteArray): AsnNode {
        val out = ArrayList<AsnNode>()
        var at = 0
        while (at < b.size) {
            val length = u8(b, at)
            if (at + 1 + length > b.size) break
            out += leaf("[${out.size}]", slice(b.copyOfRange(at + 1, at + 1 + length)))
            at += 1 + length
        }
        return AsnNode(name, null, out)
    }

    /** An S-NSSAI as "eMBB" or "eMBB · SD 000001" (standard SSTs by name, TS 23.501 §5.15.2.2). */
    internal fun slice(b: ByteArray): String {
        if (b.isEmpty()) return "?"
        val sst = when (val value = u8(b, 0)) {
            1 -> "eMBB"
            2 -> "URLLC"
            3 -> "MIoT"
            4 -> "V2X"
            5 -> "HMTC"
            6 -> "HDLLC"
            else -> "SST $value"
        }
        return if (b.size >= 4) "$sst · SD ${AsnSchema.hex(b.copyOfRange(1, 4))}" else sst
    }

    /** 5GS DRX parameters (§9.11.3.2A): requested or assigned paging cycle, in radio frames. */
    private fun drx(name: String, b: ByteArray): AsnNode {
        val value = if (b.isNotEmpty()) u8(b, 0) and 0x0F else return leaf(name, "")
        return leaf(name, when (value) {
            0 -> "not specified"
            in 1..4 -> "${16 shl value} radio frames"
            else -> value.toString()
        })
    }

    private fun pduAddress(name: String, b: ByteArray): AsnNode {
        if (b.isEmpty()) return leaf(name, "none")
        val kind = u8(b, 0) and 7
        val value = b.copyOfRange(1, b.size)
        val parts = arrayListOf(leaf("type", sessionType(kind)))
        when (kind) {
            1 -> if (value.size >= 4) parts += leaf("ipv4", value.take(4).joinToString(".") { (it.toInt() and 0xFF).toString() })
            2 -> if (value.size >= 8) parts += leaf("ipv6InterfaceIdentifier", AsnSchema.hex(value.copyOfRange(0, 8)))
            3 -> if (value.size >= 12) {
                parts += leaf("ipv6InterfaceIdentifier", AsnSchema.hex(value.copyOfRange(0, 8)))
                parts += leaf("ipv4", value.copyOfRange(8, 12).joinToString(".") { (it.toInt() and 0xFF).toString() })
            }
        }
        return AsnNode(name, null, parts)
    }

    /**
     * Integrity protection maximum data rate (§9.11.4.7): the user-plane rate per direction up to which the phone can
     * verify integrity: 64 kbit/s, none, or full rate.
     */
    private fun integrityRate(name: String, b: ByteArray): AsnNode {
        if (b.size < 2) return leaf(name, AsnSchema.hex(b))
        fun way(octet: Int) = when (octet) {
            0x01 -> "NULL"
            0xFF -> "full data rate"
            else -> "64 kbps"
        }
        return AsnNode(name, null, listOf(leaf("uplink", way(u8(b, 0))), leaf("downlink", way(u8(b, 1)))))
    }

    /** Session-AMBR (§9.11.4.14): unit and value per direction, as Kbps / Mbps / Tbps. */
    internal fun ambr(name: String, b: ByteArray): AsnNode {
        if (b.size < 6) return leaf(name, AsnSchema.hex(b))
        return AsnNode(name, null, listOf(leaf("downlink", rate(u8(b, 0), (u8(b, 1) shl 8) or u8(b, 2))), leaf("uplink", rate(u8(b, 3), (u8(b, 4) shl 8) or u8(b, 5)))))
    }

    /**
     * A rate in §9.11.4.14 units (1, 4, 16, 64, 256 Kbps, then the same in Mbps, Gbps…), formatted as for LTE
     * ("2200 Mbps" for 34375 × 64 Kbps).
     */
    private fun rate(unit: Int, value: Int): String {
        if (unit == 0) return "$value (unit not used)"
        // Units above 256 Pbps (25) count as 256 Pbps.
        val known = minOf(unit, 25)
        var kbps = value.toDouble() * (1L shl (2 * ((known - 1) % 5)))
        repeat((known - 1) / 5) { kbps *= 1000 }
        return NasLte.rate(kbps)
    }

    /**
     * QoS flow descriptions (§9.11.4.12): per flow the QFI, operation code and parameters (5QI, GBR/MBR of a GBR flow,
     * averaging window, mapped EPS bearer).
     */
    internal fun flows(name: String, b: ByteArray): AsnNode {
        val out = ArrayList<AsnNode>()
        var at = 0
        while (at + 3 <= b.size) {
            val qfi = u8(b, at) and 0x3F
            val operation = u8(b, at + 1) shr 5
            val count = u8(b, at + 2) and 0x3F
            at += 3
            val params = arrayListOf(leaf("qfi", qfi.toString()), leaf("operation", FLOW_OPERATIONS.getOrElse(operation) { operation.toString() }))
            repeat(count) {
                if (at + 2 > b.size) return@repeat
                val id = u8(b, at)
                val length = u8(b, at + 1)
                if (at + 2 + length > b.size) return@repeat
                params += flowParameter(id, b.copyOfRange(at + 2, at + 2 + length))
                at += 2 + length
            }
            out += AsnNode("[${out.size}]", null, params)
        }
        return AsnNode(name, null, out)
    }

    private fun flowParameter(id: Int, v: ByteArray): AsnNode = when {
        id == 1 && v.isNotEmpty() -> leaf("fiveQi", u8(v, 0).toString())
        id in 2..5 && v.size == 3 -> leaf(FLOW_RATES[id - 2], rate(u8(v, 0), (u8(v, 1) shl 8) or u8(v, 2)))
        id == 6 && v.size == 2 -> leaf("averagingWindow", "${(u8(v, 0) shl 8) or u8(v, 1)} ms")
        id == 7 && v.size == 1 -> leaf("epsBearerIdentity", (u8(v, 0) shr 4).toString())
        else -> leaf("parameter 0x%02x".format(id), AsnSchema.hex(v))
    }

    private val FLOW_OPERATIONS = listOf("0", "create new QoS flow description", "delete existing QoS flow description", "modify existing QoS flow description")
    private val FLOW_RATES = listOf("gfbrUplink", "gfbrDownlink", "mfbrUplink", "mfbrDownlink")

    /**
     * QoS rules (§9.11.4.13): packet-to-flow mapping. Each rule: operation code, default-rule flag, packet filters
     * (direction and match: addresses, ports, protocol…), precedence and QFI. Unparseable rules leave the IE as bytes.
     */
    internal fun qosRules(name: String, b: ByteArray): AsnNode {
        val rules = ArrayList<AsnNode>()
        var at = 0
        while (at < b.size) {
            if (at + 3 > b.size) return leaf(name, AsnSchema.hex(b))
            val length = (u8(b, at + 1) shl 8) or u8(b, at + 2)
            val end = at + 3 + length
            if (length == 0 || end > b.size) return leaf(name, AsnSchema.hex(b))
            rules += qosRule("[${rules.size}]", u8(b, at), b.copyOfRange(at + 3, end)) ?: return leaf(name, AsnSchema.hex(b))
            at = end
        }
        return AsnNode(name, null, rules)
    }

    private fun qosRule(name: String, id: Int, r: ByteArray): AsnNode? {
        val head = u8(r, 0)
        val operation = head shr 5
        val parts = arrayListOf(leaf("identifier", id.toString()), leaf("operation", RULE_OPERATIONS.getOrElse(operation) { operation.toString() }))
        if (head and 0x10 != 0) parts += leaf("defaultQosRule", "yes")
        val filters = ArrayList<AsnNode>()
        var at = 1
        repeat(head and 0x0F) {
            // "Delete packet filters" lists only IDs; other operations give full filters.
            if (operation == 5) {
                if (at >= r.size) return null
                filters += leaf("[${filters.size}]", "identifier ${u8(r, at) and 0x0F}")
                at++
            } else {
                if (at + 2 > r.size) return null
                val octet = u8(r, at)
                val length = u8(r, at + 1)
                if (at + 2 + length > r.size) return null
                val filter = arrayListOf(leaf("direction", FILTER_DIRECTIONS[(octet shr 4) and 3]), leaf("identifier", (octet and 0x0F).toString()))
                filter += components(r.copyOfRange(at + 2, at + 2 + length))
                filters += AsnNode("[${filters.size}]", null, filter)
                at += 2 + length
            }
        }
        if (filters.isNotEmpty()) parts += AsnNode("packetFilters", null, filters)
        // A deleted rule ends here; others continue with precedence and QFI.
        if (at < r.size) parts += leaf("precedence", u8(r, at++).toString())
        if (at < r.size) {
            val octet = u8(r, at++)
            parts += leaf("qfi", (octet and 0x3F).toString())
            if (octet and 0x40 != 0) parts += leaf("segregation", "requested")
        }
        if (at < r.size) parts += leaf("more", AsnSchema.hex(r.copyOfRange(at, r.size)))
        return AsnNode(name, null, parts)
    }

    /**
     * Packet filter components (§9.11.4.13, Table 9.11.4.13.1; LTE and 2G/3G TFTs, 24.008 §10.5.6.12, are the same plus
     * their own IPv6 remote address/mask), all of which a packet must match. An unknown one ends the list, as bytes.
     */
    internal fun components(b: ByteArray): List<AsnNode> {
        val out = ArrayList<AsnNode>()
        var at = 0
        while (at < b.size) {
            val type = u8(b, at)
            val size = COMPONENT_SIZES[type]
            if (size == null || at + 1 + size > b.size) {
                out += leaf(if (size == null) "component 0x%02x".format(type) else "more", AsnSchema.hex(b.copyOfRange(if (size == null) at + 1 else at, b.size)))
                break
            }
            out += component(type, b.copyOfRange(at + 1, at + 1 + size))
            at += 1 + size
        }
        return out
    }

    private fun component(type: Int, v: ByteArray): AsnNode {
        fun u16(at: Int) = (u8(v, at) shl 8) or u8(v, at + 1)
        fun ipv4(at: Int) = NasLte.ipv4(v, at)
        fun mac(from: Int) = (from until from + 6).joinToString(":") { "%02x".format(u8(v, it)) }
        return when (type) {
            0x01 -> leaf("matchAll", "all traffic")
            0x10 -> leaf("ipv4RemoteAddress", "${ipv4(0)} mask ${ipv4(4)}")
            0x11 -> leaf("ipv4LocalAddress", "${ipv4(0)} mask ${ipv4(4)}")
            0x20 -> leaf("ipv6RemoteAddress", "${Pco.ipv6(v.copyOfRange(0, 16))} mask ${Pco.ipv6(v.copyOfRange(16, 32))}")
            0x21 -> leaf("ipv6RemoteAddress", "${Pco.ipv6(v.copyOfRange(0, 16))}/${u8(v, 16)}")
            0x23 -> leaf("ipv6LocalAddress", "${Pco.ipv6(v.copyOfRange(0, 16))}/${u8(v, 16)}")
            0x30 -> leaf("protocolIdentifier", UePolicy.protocol(u8(v, 0)))
            0x40 -> leaf("localPort", u16(0).toString())
            0x41 -> leaf("localPortRange", "${u16(0)}–${u16(2)}")
            0x50 -> leaf("remotePort", u16(0).toString())
            0x51 -> leaf("remotePortRange", "${u16(0)}–${u16(2)}")
            0x60 -> leaf("securityParameterIndex", AsnSchema.hex(v))
            0x70 -> leaf("typeOfService", "0x%02x mask 0x%02x".format(u8(v, 0), u8(v, 1)))
            0x80 -> leaf("flowLabel", "0x%05x".format(((u8(v, 0) and 0x0F) shl 16) or u16(1)))
            0x81 -> leaf("destinationMacAddress", mac(0))
            0x82 -> leaf("sourceMacAddress", mac(0))
            0x83 -> leaf("cTagVid", (u16(0) and 0x0FFF).toString())
            0x84 -> leaf("sTagVid", (u16(0) and 0x0FFF).toString())
            0x85 -> leaf("cTagPcpDei", "PCP ${(u8(v, 0) shr 1) and 7}, DEI ${u8(v, 0) and 1}")
            0x86 -> leaf("sTagPcpDei", "PCP ${(u8(v, 0) shr 1) and 7}, DEI ${u8(v, 0) and 1}")
            0x87 -> leaf("ethertype", "0x%04x".format(u16(0)))
            0x88 -> leaf("destinationMacAddressRange", "${mac(0)}–${mac(6)}")
            else -> leaf("sourceMacAddressRange", "${mac(0)}–${mac(6)}")
        }
    }

    private val RULE_OPERATIONS = listOf(
        "0", "create new QoS rule", "delete existing QoS rule", "modify existing QoS rule and add packet filters",
        "modify existing QoS rule and replace all packet filters", "modify existing QoS rule and delete packet filters",
        "modify existing QoS rule without modifying packet filters",
    )
    private val FILTER_DIRECTIONS = listOf("0", "downlink only", "uplink only", "bidirectional")

    /** Value length per packet filter component type. */
    private val COMPONENT_SIZES = mapOf(
        0x01 to 0, 0x10 to 8, 0x11 to 8, 0x20 to 32, 0x21 to 17, 0x23 to 17, 0x30 to 1, 0x40 to 2, 0x41 to 4, 0x50 to 2, 0x51 to 4, 0x60 to 4, 0x70 to 2,
        0x80 to 3, 0x81 to 6, 0x82 to 6, 0x83 to 2, 0x84 to 2, 0x85 to 1, 0x86 to 1, 0x87 to 2, 0x88 to 12, 0x89 to 12,
    )

    /**
     * Mapped EPS bearer contexts (§9.11.4.8): the LTE bearers a session maps to on a move to LTE, each with its EBI,
     * operation code, QoS (QCI and bit rates), TFT and APN-AMBR.
     */
    private fun mappedBearers(name: String, b: ByteArray): AsnNode {
        val out = ArrayList<AsnNode>()
        var at = 0
        while (at < b.size) {
            if (at + 4 > b.size) return leaf(name, AsnSchema.hex(b))
            val end = at + 3 + ((u8(b, at + 1) shl 8) or u8(b, at + 2))
            if (end < at + 4 || end > b.size) return leaf(name, AsnSchema.hex(b))
            val head = u8(b, at + 3)
            val parts = arrayListOf(leaf("epsBearerIdentity", (u8(b, at) shr 4).toString()), leaf("operation", BEARER_OPERATIONS.getOrElse(head shr 6) { (head shr 6).toString() }))
            var p = at + 4
            repeat(head and 0x0F) {
                if (p + 2 > end || p + 2 + u8(b, p + 1) > end) return@repeat
                val value = b.copyOfRange(p + 2, p + 2 + u8(b, p + 1))
                parts += when (val id = u8(b, p)) {
                    1 -> NasLte.qos("epsQos", value)
                    2 -> NasLte.extendedQos("extendedEpsQos", value)
                    3 -> NasGsm.trafficFlowTemplate("trafficFlowTemplate", value)
                    4 -> NasLte.ambr("apnAmbr", value)
                    5 -> NasLte.extendedApnAmbr("extendedApnAmbr", value)
                    else -> leaf("parameter 0x%02x".format(id), AsnSchema.hex(value))
                }
                p += 2 + value.size
            }
            if (p < end) parts += leaf("more", AsnSchema.hex(b.copyOfRange(p, end)))
            out += AsnNode("[${out.size}]", null, parts)
            at = end
        }
        return AsnNode(name, null, out)
    }

    private val BEARER_OPERATIONS = listOf("0", "create new EPS bearer", "delete existing EPS bearer", "modify existing EPS bearer")

    /**
     * NAS message container (§9.11.3.33): the phone's complete initial message. In a registration, service or
     * de-registration request it is ciphered (§4.4.6: the outer message carries only cleartext IEs); in a security mode
     * complete it is the plain message, decoded in place.
     */
    private fun container(name: String, b: ByteArray): AsnNode {
        if (b.size >= 3 && u8(b, 0) == MM && u8(b, 1) and 0x0F == 0 && u8(b, 2) in CONTAINED) decode(b)?.let { return AsnNode(name, null, it.children) }
        return AsnNode(name, null, listOf(leaf("ciphered", AsnSchema.hex(b))))
    }

    /** Messages a NAS message container may hold: registration, de-registration and service requests. */
    private val CONTAINED = setOf(0x41, 0x45, 0x4C)

    /** 5GS registration result (§9.11.3.6): access type, SMS over NAS allowed, emergency registration. */
    private fun registrationResult(b: ByteArray): String {
        val octet = if (b.isNotEmpty()) u8(b, 0) else 0
        return listOf("", "3GPP access", "non-3GPP access", "3GPP access and non-3GPP access").getOrElse(octet and 7) { (octet and 7).toString() } +
            (if (octet and 8 != 0) ", SMS over NAS allowed" else "") + (if (octet and 0x20 != 0) ", emergency registered" else "")
    }

    /** PDU session IDs in a bitmap (§9.11.3.44 and similar): bit n of the first two octets; PSI 0 is unused. */
    private fun sessionIds(b: ByteArray): List<Int> = (1 until minOf(b.size, 2) * 8).filter { u8(b, it / 8) and (1 shl (it % 8)) != 0 }

    private fun sessions(name: String, b: ByteArray): AsnNode = leaf(name, sessionIds(b).joinToString(", ").ifEmpty { "none" })

    /** 5GS TAI (§9.11.3.8): PLMN and three-octet TAC. */
    private fun tai(name: String, b: ByteArray): AsnNode =
        if (b.size < 6) leaf(name, AsnSchema.hex(b)) else leaf(name, "${NasLte.plmn(b, 0)} TAC ${(u8(b, 3) shl 16) or (u8(b, 4) shl 8) or u8(b, 5)}")

    /** A DNN (APN-style labels): "internet", "ims". */
    internal fun dnn(b: ByteArray): String {
        val labels = ArrayList<String>()
        var at = 0
        while (at < b.size) {
            val length = u8(b, at)
            if (at + 1 + length > b.size) return String(b, Charsets.US_ASCII)
            labels += String(b, at + 1, length, Charsets.US_ASCII)
            at += 1 + length
        }
        return labels.joinToString(".")
    }

    /** GPRS timer 3 (24.008 §10.5.7.4a): units of 10 min, 1 h, 10 h, 2 s, 30 s, 1 min, 320 h; 7 = deactivated. */
    private fun timer3(name: String, b: ByteArray): AsnNode {
        val octet = if (b.isNotEmpty()) u8(b, 0) else return leaf(name, "?")
        val value = octet and 0x1F
        return leaf(name, when (octet shr 5) {
            0 -> "${value * 10} min"
            1 -> "$value h"
            2 -> "${value * 10} h"
            3 -> "${value * 2} s"
            4 -> "${value * 30} s"
            5 -> "$value min"
            6 -> "${value * 320} h"
            else -> "deactivated"
        })
    }

    /** GPRS timer 2 (24.008 §10.5.7.4): units of 2 s, 1 min, 6 min; 7 = deactivated. */
    private fun timer2(name: String, b: ByteArray): AsnNode {
        val octet = if (b.isNotEmpty()) u8(b, 0) else return leaf(name, "?")
        val value = octet and 0x1F
        return leaf(name, when (octet shr 5) {
            0 -> "${value * 2} s"
            1 -> "$value min"
            2 -> "${value * 6} min"
            else -> "deactivated"
        })
    }

    private fun deregistration(half: Int): String =
        listOf("", "3GPP access", "non-3GPP access", "3GPP access and non-3GPP access")[half and 3] +
            (if (half and 4 != 0) ", re-registration required" else "") + (if (half and 8 != 0) ", switch off" else "")

    private fun keySet(half: Int): String = if (half and 7 == 7) "no key available" else (half and 7).toString()

    internal fun sessionType(value: Int): String = listOf("?", "IPv4", "IPv6", "IPv4v6", "Unstructured", "Ethernet").getOrElse(value) { value.toString() }

    private fun bcd(b: ByteArray): String = buildString {
        for (octet in b) {
            val low = octet.toInt() and 0x0F
            val high = (octet.toInt() shr 4) and 0x0F
            if (low < 10) append(low)
            if (high < 10) append(high)
        }
    }

    internal fun mmCause(code: Int): String = MM_CAUSES[code]?.let { "$code ($it)" } ?: code.toString()
    internal fun smCause(code: Int): String = SM_CAUSES[code]?.let { "$code ($it)" } ?: code.toString()

    internal val REGISTRATION_TYPES = listOf("0", "1 (initial registration)", "2 (mobility registration updating)", "3 (periodic registration updating)", "4 (emergency registration)", "5 (SNPN onboarding registration)", "6", "7")
    internal val SERVICE_TYPES = listOf(
        "0 (signalling)", "1 (data)", "2 (mobile terminated services)", "3 (emergency services)", "4 (emergency services fallback)",
        "5 (high priority access)", "6 (elevated signalling)",
    )
    private val IDENTITY_TYPES = listOf("no identity", "SUCI", "5G-GUTI", "IMEI", "5G-S-TMSI", "IMEISV", "MAC address", "EUI-64")
    private val SCHEMES = listOf("null scheme", "ECIES profile A", "ECIES profile B")
    private val PAYLOAD_TYPES = listOf(
        "0", "1 (N1 SM information)", "2 (SMS)", "3 (LPP)", "4 (SOR transparent container)", "5 (UE policy container)",
        "6 (UE parameters update transparent container)", "7 (location services)", "8 (CIoT user data container)", "9 (service-level-AA container)",
        "10 (event notification)", "11 (UPP-CMI container)", "12 (SLPP)",
    )

    private val MM_CAUSES = mapOf(
        3 to "illegal UE", 5 to "PEI not accepted", 6 to "illegal ME", 7 to "5GS services not allowed", 9 to "UE identity cannot be derived by the network",
        10 to "implicitly de-registered", 11 to "PLMN not allowed", 12 to "tracking area not allowed", 13 to "roaming not allowed in this tracking area",
        15 to "no suitable cells in tracking area", 20 to "MAC failure", 21 to "synch failure", 22 to "congestion", 23 to "UE security capabilities mismatch",
        24 to "security mode rejected, unspecified", 26 to "non-5G authentication unacceptable", 27 to "N1 mode not allowed", 28 to "restricted service area",
        31 to "redirection to EPC required", 62 to "no network slices available", 65 to "maximum number of PDU sessions reached",
        67 to "insufficient resources for specific slice and DNN", 69 to "insufficient resources for specific slice", 71 to "ngKSI already in use",
        72 to "non-3GPP access to 5GCN not allowed", 73 to "serving network not authorized", 90 to "payload was not forwarded",
        91 to "DNN not supported or not subscribed in the slice", 92 to "insufficient user-plane resources for the PDU session",
        95 to "semantically incorrect message", 96 to "invalid mandatory information", 97 to "message type non-existent or not implemented",
        111 to "protocol error, unspecified",
    )
    private val SM_CAUSES = mapOf(
        8 to "operator determined barring", 26 to "insufficient resources", 27 to "missing or unknown DNN", 28 to "unknown PDU session type",
        29 to "user authentication or authorization failed", 31 to "request rejected, unspecified", 32 to "service option not supported",
        33 to "requested service option not subscribed", 35 to "PTI already in use", 36 to "regular deactivation", 38 to "network failure",
        39 to "reactivation requested", 43 to "invalid PDU session identity", 50 to "PDU session type IPv4 only allowed",
        51 to "PDU session type IPv6 only allowed", 54 to "PDU session does not exist", 67 to "insufficient resources for specific slice and DNN",
        68 to "not supported SSC mode", 69 to "insufficient resources for specific slice", 70 to "missing or unknown DNN in a slice",
        81 to "invalid PTI value", 111 to "protocol error, unspecified",
    )

    private val SECURITY = listOf("plain", "integrity protected", "integrity protected and ciphered", "integrity protected, new security context", "integrity protected and ciphered, new security context")

    private const val MM = 0x7E
    private const val SM = 0x2E

    private fun u8(b: ByteArray, at: Int) = b[at].toInt() and 0xFF

    private fun leaf(name: String, value: String) = AsnNode(name, value, emptyList())

    private fun rest(parts: MutableList<AsnNode>, message: ByteArray, from: Int, name: String = "informationElements") {
        if (from < message.size) parts += leaf(name, AsnSchema.hex(message.copyOfRange(from, message.size)))
    }
}
