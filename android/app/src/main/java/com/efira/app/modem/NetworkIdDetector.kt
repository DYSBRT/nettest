package com.efira.app.modem

import com.efira.app.modem.asn1.AsnNode
import kotlin.math.roundToInt

/**
 * Ported from NSG-Network-ID 1.1.4 (SignalingParser + NetworkIdEngine).
 * Extracts equipment vendor (设备方), TDD slot ratio (TDD配比), builder operator (承建方),
 * and broadcast connectable operators (可连接运营商) from decoded ASN.1 LTE/NR RRC trees.
 */
data class NetworkIdClues(
    /** Broadcast PLMNs from SIB1 in exact broadcast order (e.g. ["46001", "46011"]). */
    val broadcastPlmns: List<String> = emptyList(),
    /** LTE SIB1 tdd-Config subframeAssignment (e.g. "sa2"). */
    val lteTddSa: String? = null,
    /** LTE SIB2 deltaFList-PUCCH [f1, f1b, f2, f2a, f2b]. */
    val lteDeltaF: List<Int>? = null,

    // NR vendor clues (NSG-Network-ID scoring engine)
    val nrPci: Int? = null,
    val p0Nominal: Int? = null,
    val p0NominalWithGrant: Int? = null,
    val msg1FrequencyStart: Int? = null,
    val hasSib1Sul: Boolean = false,
    val hasRanac: Boolean = false,
    val imsEmergencySupport: Boolean = false,
    val useFullResumeId: Boolean = false,
    val ssbBeamCount: Int? = null,
    val nrPucchDeltaF: List<Int?> = listOf(null, null, null, null, null),
    val rrcSetupMissingPucchPowerControl: Boolean = false,
    val requestedNrBands: Set<Int> = emptySet(),
    val hasSulBandRequest: Boolean = false,
    val hasZteBandHint: Boolean = false,
    val hasNokiaBandHint: Boolean = false,
    val hasEricssonMfbi: Boolean = false,
    val hasMaxCarriersRequested: Boolean = false,
    val hasOmitEnDc: Boolean = false,
    val hasRrcSegAllowed: Boolean = false,
    val pdcchDmrsScramblingIds: Set<Int> = emptySet(),
    val hasPuschAlpha1: Boolean = false,
    val hasPuschPartialAlpha: Boolean = false,
    val hasEricssonSr31: Boolean = false,
    val hasEricssonPucchSets: Boolean = false,
    val hasEricssonZpCsiRs: Boolean = false,
    val hasEricssonBetaOffsets: Boolean = false,
    val hasEricssonSrs: Boolean = false,
    val hasEricssonMac: Boolean = false,
    val hasEricssonAperiodicCsi: Boolean = false,
)

object NetworkIdDetector {

    private val SUL_BANDS = setOf(80, 81, 82, 83, 84, 86, 89, 95, 97, 98, 99)

    /** Normalize a PLMN string to digits only (e.g. "460-01" or "460 / 01" -> "46001"). */
    fun normalizePlmn(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val digits = raw.filter(Char::isDigit)
        return digits.takeIf { it.length in 5..6 }
    }

    /** Short operator name for 承建方 (matches NSG-Network-ID: 移动 / 联通 / 电信 / 广电, or raw PLMN). */
    fun shortOperatorOf(plmn: String?): String? {
        val norm = normalizePlmn(plmn) ?: return null
        return when (norm) {
            "46000", "46002", "46004", "46007", "46008", "46013" -> "移动"
            "46001", "46006", "46009", "46010" -> "联通"
            "46003", "46005", "46011", "46012" -> "电信"
            "46015" -> "广电"
            else -> null
        }
    }

    /** Full Chinese operator name for 可连接运营商; unknown PLMNs (e.g. 46029) return raw PLMN. */
    fun fullOperatorOf(plmn: String?): String? {
        val norm = normalizePlmn(plmn) ?: return null
        return when (norm) {
            "46000", "46002", "46004", "46007", "46008", "46013" -> "中国移动"
            "46001", "46006", "46009", "46010" -> "中国联通"
            "46003", "46005", "46011", "46012" -> "中国电信"
            "46015" -> "中国广电"
            else -> norm
        }
    }

    /** Map Efira's RanVendor enum to Chinese as fallback when NSG-Network-ID has no match yet. */
    fun vendorToChinese(vendor: RanVendor?): String? = when (vendor) {
        RanVendor.HUAWEI -> "华为"
        RanVendor.ERICSSON -> "爱立信"
        RanVendor.NOKIA -> "诺基亚"
        RanVendor.SAMSUNG -> "三星"
        RanVendor.ZTE -> "中兴"
        RanVendor.RAKUTEN -> "乐天"
        null -> null
    }

    /**
     * Builder operator (承建方): the first PLMN in SIB1's broadcast PLMN list that maps to a known
     * operator (exact NSG-Network-ID rule); if none is known, falls back to the first raw PLMN.
     */
    fun resolveBuilder(broadcastPlmns: List<String>): String? {
        if (broadcastPlmns.isEmpty()) return null
        for (plmn in broadcastPlmns) {
            shortOperatorOf(plmn)?.let { return it }
        }
        return normalizePlmn(broadcastPlmns.first())
    }

    /**
     * Connectable operators (可连接运营商) formatted as "运营商名(PLMN)" with ASCII parentheses,
     * keeping each distinct PLMN visible (e.g. "中国移动(46000)、中国广电(46015)、中国移动(46013)").
     * Unknown PLMNs (e.g. 46029) display raw PLMN directly. Builder operator (first in SIB1) is always first.
     */
    fun resolveConnectableOperators(broadcastPlmns: List<String>): String? {
        if (broadcastPlmns.isEmpty()) return null
        val orderedPlmns = LinkedHashSet<String>()
        for (raw in broadcastPlmns) {
            normalizePlmn(raw)?.let { orderedPlmns.add(it) }
        }
        if (orderedPlmns.isEmpty()) return null
        val builderPlmn = orderedPlmns.firstOrNull { shortOperatorOf(it) != null }
        val sorted = if (builderPlmn != null) {
            listOf(builderPlmn) + orderedPlmns.filter { it != builderPlmn }
        } else {
            orderedPlmns.toList()
        }
        return sorted.joinToString("、") { plmn ->
            val name = fullOperatorOf(plmn)
            if (name != null && name != plmn) "$name($plmn)" else plmn
        }
    }

    /**
     * Exact NSG-Network-ID NR TDD ratio calculation from pattern1 (+ optional pattern2) and SCS (kHz).
     * Returns e.g. "8:2", "7:3", etc.
     */
    fun resolveNrTddRatio(patterns: List<TddPattern>, scsKhz: Int?): String? {
        if (patterns.isEmpty()) return null
        val scs = scsKhz ?: -1
        var totalSlots = 0
        var dlEquivalent = 0
        for (p in patterns) {
            val knownSlots = p.downSlots + p.upSlots
            val specialSlots = if (scs > 0 && p.periodMs > 0.0) {
                val periodSlots = (p.periodMs * (scs.toDouble() / 15.0)).roundToInt()
                if (periodSlots > knownSlots) periodSlots - knownSlots else 0
            } else {
                if (p.downSymbols > 0 || p.upSymbols > 0) 1 else 0
            }
            totalSlots += knownSlots + specialSlots
            dlEquivalent += p.downSlots
            if (specialSlots > 0 && p.downSymbols >= p.upSymbols && (p.downSymbols > 0 || p.upSymbols == 0)) {
                dlEquivalent += specialSlots
            }
        }
        if (totalSlots <= 0) return null
        val dlRatio = (dlEquivalent.toDouble() * 10.0 / totalSlots.toDouble()).roundToInt().coerceIn(0, 10)
        return "$dlRatio:${10 - dlRatio}"
    }

    /** LTE TDD ratio from SIB1 tdd-Config subframeAssignment (3GPP TS 36.211 Table 4.2-2). */
    fun resolveLteTddRatio(subframeAssignment: String?): String? = when (subframeAssignment?.lowercase()) {
        "sa0" -> "4:6"
        "sa1" -> "6:4"
        "sa2" -> "8:2"
        "sa3" -> "7:3"
        "sa4" -> "8:2"
        "sa5" -> "9:1"
        "sa6" -> "5:5"
        else -> null
    }

    /** Exact NSG-Network-ID LTE SIB2 deltaFList-PUCCH vendor match. */
    fun matchLteVendor(deltaF: List<Int>?): String? {
        if (deltaF == null || deltaF.size < 5) return null
        val f1 = deltaF[0]
        val f1b = deltaF[1]
        val f2 = deltaF[2]
        val f2a = deltaF[3]
        val f2b = deltaF[4]
        return when {
            f1 == 0 && f1b == 3 && f2 == 0 && f2a == 0 && f2b == 0 -> "爱立信"
            f1 == 0 && f1b == 3 && f2 == 1 && f2a == 2 && f2b == 2 -> "华为"
            f1 == 0 && f1b == 1 && f2 == 0 && f2a == 0 && f2b == 0 -> "诺基亚/鼎桥"
            f1 == 2 && f1b == 3 && f2 == 1 && f2a == 2 && f2b == 2 -> "中兴"
            f1 == 2 && f1b == 3 && f2 == -2 && f2a == 0 && f2b == 0 -> "诺基亚"
            f1 == 0 && f1b == 1 && f2 == 2 && f2a == 2 && f2b == 2 -> "三星"
            else -> null
        }
    }

    /** Exact NSG-Network-ID NR vendor scoring algorithm (resolveNrVendor). */
    fun resolveNrVendor(c: NetworkIdClues, currentPci: Int? = null): String? {
        // 1. Huawei
        var huawei = when {
            c.hasMaxCarriersRequested && c.hasSulBandRequest -> 5
            c.hasSulBandRequest -> 3
            else -> 0
        }
        if (c.hasSib1Sul) huawei += 3
        if (c.nrPucchDeltaF.getOrNull(2) == 1 && c.nrPucchDeltaF.getOrNull(3) == 3) huawei += 4
        if (isHuaweiP0(c)) huawei += 2
        if (c.msg1FrequencyStart in setOf(8, 11, 13)) huawei += 1

        // 2. Datang
        var datang = when {
            c.imsEmergencySupport && c.hasMaxCarriersRequested && !c.hasSulBandRequest && !c.hasSib1Sul -> 5
            c.imsEmergencySupport && !c.hasSulBandRequest && !c.hasSib1Sul -> 1
            else -> 0
        }
        if (c.useFullResumeId && !c.hasSulBandRequest && !c.hasSib1Sul) datang += 4
        if (isDatangPucch(c.nrPucchDeltaF)) datang += 4
        if (c.p0Nominal == -100 && c.p0NominalWithGrant == -74) datang += 2

        // 3. ZTE
        var zte = if (isZteP0Pair(c.p0Nominal, c.p0NominalWithGrant)) 4 else 0
        if (isZtePucch(c.nrPucchDeltaF)) zte += 5
        if (c.msg1FrequencyStart in setOf(1, 2, 4)) zte += 2
        if (c.hasRanac) zte += 1
        if (isZteBandHintEffective(c)) zte += 1

        // 4. Ericsson
        var ericsson = if (hasEricssonPdcchScrambling(c, currentPci)) 8 else 0
        if (c.hasEricssonMfbi) ericsson += 5
        if (c.hasOmitEnDc) ericsson += 3
        if (c.rrcSetupMissingPucchPowerControl) ericsson += 3
        if (isEricssonAlpha1(c)) {
            if (isEricssonLowPuschP0(c)) ericsson += 2
            else if (c.p0NominalWithGrant == null) ericsson += 1
        }
        if (c.hasEricssonSr31) ericsson += 2
        if (c.hasEricssonPucchSets) ericsson += 2
        if (c.hasEricssonZpCsiRs) ericsson += 2
        if (c.hasEricssonBetaOffsets) ericsson += 2
        if (c.hasEricssonSrs) ericsson += 2
        if (c.hasEricssonMac) ericsson += 2
        if (c.hasRrcSegAllowed) ericsson += 1
        if (c.ssbBeamCount == 1) ericsson += 1
        if (c.hasEricssonAperiodicCsi && ericsson > 0) ericsson += 1

        // 5. Nokia
        var nokia = if (c.p0Nominal == -110 && c.p0NominalWithGrant == -100) 5 else 0
        if (isNokiaBandHintEffective(c)) nokia += 1
        if (c.hasRrcSegAllowed) nokia += 1

        if (huawei > 0 && huawei == datang && huawei > zte && huawei > ericsson && huawei > nokia) {
            return "华为/大唐"
        }

        val names = arrayOf("华为", "中兴", "爱立信", "大唐", "诺基亚")
        val scores = intArrayOf(huawei, zte, ericsson, datang, nokia)
        var bestIdx = -1
        var bestScore = 0
        var secondScore = 0
        for (i in scores.indices) {
            val s = scores[i]
            if (s > bestScore) {
                bestIdx = i
                secondScore = bestScore
                bestScore = s
            } else if (s > secondScore) {
                secondScore = s
            }
        }
        if (bestIdx < 0) return null
        if (bestScore >= 3 && bestScore - secondScore >= 2) return names[bestIdx]
        if (bestScore >= 1 && bestScore > secondScore) return "疑似${names[bestIdx]}"
        return null
    }

    private fun isHuaweiP0(c: NetworkIdClues): Boolean =
        (c.p0Nominal == -100 && c.p0NominalWithGrant != -74)

    private fun isZteP0Pair(p0: Int?, p0Grant: Int?): Boolean {
        if (p0 == null || p0Grant == null) return false
        val low = setOf(-96, -100, -104)
        return (p0 == -76 && p0Grant in low) || (p0Grant == -76 && p0 in low)
    }

    private fun isZtePucch(f: List<Int?>): Boolean {
        val exact = f.getOrNull(0) == 0 && f.getOrNull(1) == -6 && f.getOrNull(2) == 7 && f.getOrNull(3) == 0 && f.getOrNull(4) == 0
        val pair = f.getOrNull(1) == -6 && f.getOrNull(2) == 7
        return exact || pair
    }

    private fun isDatangPucch(f: List<Int?>): Boolean {
        if (f.getOrNull(3) != 6) return false
        var anyNonNull = false
        for (idx in intArrayOf(0, 1, 2, 4)) {
            val v = f.getOrNull(idx)
            if (v != null) {
                if (v != 0) return false
                anyNonNull = true
            }
        }
        return anyNonNull
    }

    private fun isEricssonAlpha1(c: NetworkIdClues): Boolean = c.hasPuschAlpha1 && !c.hasPuschPartialAlpha

    private fun isEricssonLowPuschP0(c: NetworkIdClues): Boolean {
        val g = c.p0NominalWithGrant ?: return false
        return g in -104..-92 && !isZteP0Pair(c.p0Nominal, g)
    }

    private fun hasEricssonPdcchScrambling(c: NetworkIdClues, currentPci: Int?): Boolean {
        val pci = currentPci ?: c.nrPci ?: return false
        return pci in 0..1007 && c.pdcchDmrsScramblingIds.contains(pci + 1008)
    }

    private fun isNokiaBandHintEffective(c: NetworkIdClues): Boolean {
        if (!c.hasNokiaBandHint) return false
        if (c.hasZteBandHint && !c.requestedNrBands.contains(65) && c.requestedNrBands.contains(8)) return false
        return true
    }

    private fun isZteBandHintEffective(c: NetworkIdClues): Boolean =
        c.hasZteBandHint && !c.hasSulBandRequest && !c.hasEricssonMfbi && !c.hasOmitEnDc &&
            !c.hasMaxCarriersRequested && !isNokiaBandHintEffective(c)

    // ── ASN.1 Tree Extraction Helpers ────────────────────────────────────────

    /**
     * Extract all broadcast PLMNs from NR SIB1 `plmn-IdentityInfoList` in exact broadcast order,
     * carrying `lastMcc` when subsequent entries omit `mcc` (TS 38.331) and excluding `npn-IdentityInfoList`.
     */
    fun extractNrSib1Plmns(sib1: AsnNode): List<String> {
        val list = sib1.find("plmn-IdentityInfoList") ?: return emptyList()
        val result = ArrayList<String>()
        var lastMcc: String? = null
        for (entry in list.children) {
            val plmns = entry.children.firstOrNull { it.name == "plmn-IdentityList" }?.children.orEmpty()
            for (plmn in plmns) {
                val mcc = digitsStr(plmn.children.firstOrNull { it.name == "mcc" })?.also { lastMcc = it } ?: lastMcc
                val mnc = digitsStr(plmn.children.firstOrNull { it.name == "mnc" })
                if (!mcc.isNullOrEmpty() && !mnc.isNullOrEmpty()) {
                    val code = mcc + mnc
                    if (code !in result) result.add(code)
                }
            }
        }
        return result
    }

    /**
     * Extract all (mcc, mnc, nci) entries from NR SIB1 `plmn-IdentityInfoList`, carrying `lastMcc`
     * so shared cells (where 2nd PLMN omits `mcc`) get indexed for EVERY operator's SIM.
     */
    fun extractNrSib1Identities(sib1: AsnNode): List<Triple<String, String, Long>> {
        val list = sib1.find("plmn-IdentityInfoList") ?: return emptyList()
        val result = ArrayList<Triple<String, String, Long>>()
        var lastMcc: String? = null
        for (entry in list.children) {
            val nci = entry.children.firstOrNull { it.name == "cellIdentity" }?.value?.let(::parseNci36) ?: continue
            val plmns = entry.children.firstOrNull { it.name == "plmn-IdentityList" }?.children.orEmpty()
            for (plmn in plmns) {
                val mcc = digitsStr(plmn.children.firstOrNull { it.name == "mcc" })?.also { lastMcc = it } ?: lastMcc
                val mnc = digitsStr(plmn.children.firstOrNull { it.name == "mnc" })
                if (!mcc.isNullOrEmpty() && !mnc.isNullOrEmpty()) {
                    result.add(Triple(mcc, mnc, nci))
                }
            }
        }
        return result
    }

    /** Extract all broadcast PLMNs from LTE SIB1 `plmn-IdentityList` in exact broadcast order. */
    fun extractLteSib1Plmns(sib1: AsnNode): List<String> {
        val list = sib1.find("cellAccessRelatedInfo")?.children?.firstOrNull { it.name == "plmn-IdentityList" } ?: return emptyList()
        val result = ArrayList<String>()
        var lastMcc: String? = null
        for (entry in list.children) {
            val plmn = entry.children.firstOrNull { it.name == "plmn-Identity" } ?: continue
            val mcc = digitsStr(plmn.children.firstOrNull { it.name == "mcc" })?.also { lastMcc = it } ?: lastMcc
            val mnc = digitsStr(plmn.children.firstOrNull { it.name == "mnc" })
            if (!mcc.isNullOrEmpty() && !mnc.isNullOrEmpty()) {
                val code = mcc + mnc
                if (code !in result) result.add(code)
            }
        }
        return result
    }

    /** Merge NR SIB1 clues into an existing [NetworkIdClues]. */
    fun mergeNrSib1(base: NetworkIdClues, sib1: AsnNode, pci: Int?): NetworkIdClues {
        val plmns = extractNrSib1Plmns(sib1)
        val scc = sib1.find("servingCellConfigCommon")
        val p0Nom = sib1.find("pucch-ConfigCommon")?.find("p0-nominal")?.value?.toIntOrNull()
        val p0Grant = sib1.find("pusch-ConfigCommon")?.find("p0-NominalWithGrant")?.value?.toIntOrNull()
        val msg1Start = sib1.find("rach-ConfigGeneric")?.find("msg1-FrequencyStart")?.value?.toIntOrNull()
        val sul = scc?.find("supplementaryUplink") != null && scc.find("supplementaryUplink")?.value != "release"
        val ranac = sib1.find("ranac") != null
        val imsEmerg = sib1.find("ims-EmergencySupport")?.value?.equals("true", ignoreCase = true) == true
        val fullResume = sib1.find("useFullResumeID")?.value?.equals("true", ignoreCase = true) == true
        val beams = countSsbBeams(sib1.find("ssb-PositionsInBurst"))

        return base.copy(
            broadcastPlmns = plmns.ifEmpty { base.broadcastPlmns },
            nrPci = pci ?: base.nrPci,
            p0Nominal = p0Nom ?: base.p0Nominal,
            p0NominalWithGrant = p0Grant ?: base.p0NominalWithGrant,
            msg1FrequencyStart = msg1Start ?: base.msg1FrequencyStart,
            hasSib1Sul = base.hasSib1Sul || sul,
            hasRanac = base.hasRanac || ranac,
            imsEmergencySupport = base.imsEmergencySupport || imsEmerg,
            useFullResumeId = base.useFullResumeId || fullResume,
            ssbBeamCount = beams ?: base.ssbBeamCount,
        )
    }

    /** Merge NR RRC Setup / Resume / Reconfiguration clues (excluding SCell blocks). */
    fun mergeNrDedicated(base: NetworkIdClues, tree: AsnNode, isSetupOrResume: Boolean): NetworkIdClues {
        // Walk tree while skipping sCellToAddModList / sCellToReleaseList
        val deltaF = base.nrPucchDeltaF.toMutableList()
        var foundAnyDeltaF = false
        var hasPucchPowerControl = false
        var hasDedicatedRoot = false
        val scramblingIds = base.pdcchDmrsScramblingIds.toMutableSet()
        var hasAlpha1 = base.hasPuschAlpha1
        var hasPartialAlpha = base.hasPuschPartialAlpha
        var p0Grant = base.p0NominalWithGrant
        var sr31 = base.hasEricssonSr31
        val zpIds = HashSet<Int>()
        var betaAck1: Int? = null
        var betaAck2: Int? = null
        var betaAck3: Int? = null
        var srsComb2 = false
        var srsStart4 = false
        var srsSeq0 = false
        var macSr16 = false
        var macRetx1280 = false
        var macPhrPer100 = false
        var macPhrProh50 = false
        var macPhrDb3 = false
        var macPhrReal = false
        var csiAperiodic = false
        var csiNonAperiodic = false
        var csiTimeRestrOff = false

        fun walk(node: AsnNode) {
            when (node.name) {
                "sCellToAddModList", "sCellToReleaseList" -> return
                "masterCellGroup", "spCellConfig", "rlc-BearerToAddModList", "radioBearerConfig" -> hasDedicatedRoot = true
                "pucch-PowerControl" -> hasPucchPowerControl = true
                "deltaF-PUCCH-f0" -> node.value?.toIntOrNull()?.let { deltaF[0] = it; foundAnyDeltaF = true }
                "deltaF-PUCCH-f1" -> node.value?.toIntOrNull()?.let { deltaF[1] = it; foundAnyDeltaF = true }
                "deltaF-PUCCH-f2" -> node.value?.toIntOrNull()?.let { deltaF[2] = it; foundAnyDeltaF = true }
                "deltaF-PUCCH-f3" -> node.value?.toIntOrNull()?.let { deltaF[3] = it; foundAnyDeltaF = true }
                "deltaF-PUCCH-f4" -> node.value?.toIntOrNull()?.let { deltaF[4] = it; foundAnyDeltaF = true }
                "p0-NominalWithGrant" -> node.value?.toIntOrNull()?.let { p0Grant = it }
                "pdcch-DMRS-ScramblingID" -> node.value?.toIntOrNull()?.let { scramblingIds.add(it) }
                "alpha" -> when (node.value) {
                    "alpha1" -> hasAlpha1 = true
                    "alpha0", "alpha04", "alpha05", "alpha06", "alpha07", "alpha08", "alpha09" -> hasPartialAlpha = true
                }
                "schedulingRequestResourceConfig", "SchedulingRequestResourceConfig" -> {
                    if (node.find("resource")?.value == "31") sr31 = true
                }
                "zp-CSI-RS-ResourceId" -> node.value?.toIntOrNull()?.let { zpIds.add(it) }
                "betaOffsetACK-Index1" -> node.value?.toIntOrNull()?.let { betaAck1 = it }
                "betaOffsetACK-Index2" -> node.value?.toIntOrNull()?.let { betaAck2 = it }
                "betaOffsetACK-Index3" -> node.value?.toIntOrNull()?.let { betaAck3 = it }
                "transmissionComb" -> if (node.find("n2") != null || node.value == "n2") srsComb2 = true
                "startPosition" -> if (node.value == "4") srsStart4 = true
                "sequenceId" -> if (node.value == "0") srsSeq0 = true
                "sr-ProhibitTimer" -> if (node.value == "ms16") macSr16 = true
                "retxBSR-Timer" -> if (node.value == "sf1280") macRetx1280 = true
                "phr-PeriodicTimer" -> if (node.value == "sf100") macPhrPer100 = true
                "phr-ProhibitTimer" -> if (node.value == "sf50") macPhrProh50 = true
                "phr-Tx-PowerFactorChange" -> if (node.value == "dB3") macPhrDb3 = true
                "phr-ModeOtherCG" -> if (node.value == "real") macPhrReal = true
                "reportConfigType" -> {
                    if (node.find("aperiodic") != null) csiAperiodic = true
                    if (node.find("periodic") != null || node.find("semiPersistentOnPUCCH") != null || node.find("semiPersistentOnPUSCH") != null) {
                        csiNonAperiodic = true
                    }
                }
                "timeRestrictionForChannelMeasurements" -> if (node.value == "notConfigured") csiTimeRestrOff = true
            }
            for (child in node.children) walk(child)
        }
        walk(tree)

        val missingPucchPc = base.rrcSetupMissingPucchPowerControl ||
            (isSetupOrResume && !foundAnyDeltaF && hasDedicatedRoot && !hasPucchPowerControl)
        val hasZp = base.hasEricssonZpCsiRs || (12 in zpIds && 13 in zpIds && (16..23).all { it in zpIds })
        val hasBeta = base.hasEricssonBetaOffsets || (betaAck1 == 8 && betaAck2 == 10 && betaAck3 == 7)
        val hasSrs = base.hasEricssonSrs || (srsComb2 && srsStart4 && srsSeq0)
        val hasMac = base.hasEricssonMac || (macSr16 && macRetx1280 && macPhrPer100 && macPhrProh50 && macPhrDb3 && macPhrReal)
        val hasAperiodicCsi = base.hasEricssonAperiodicCsi || (csiAperiodic && !csiNonAperiodic && csiTimeRestrOff)

        return base.copy(
            nrPucchDeltaF = deltaF,
            p0NominalWithGrant = p0Grant,
            rrcSetupMissingPucchPowerControl = missingPucchPc,
            pdcchDmrsScramblingIds = scramblingIds,
            hasPuschAlpha1 = hasAlpha1,
            hasPuschPartialAlpha = hasPartialAlpha,
            hasEricssonSr31 = sr31,
            hasEricssonZpCsiRs = hasZp,
            hasEricssonBetaOffsets = hasBeta,
            hasEricssonSrs = hasSrs,
            hasEricssonMac = hasMac,
            hasEricssonAperiodicCsi = hasAperiodicCsi,
        )
    }

    /** Merge NR UE Capability Enquiry clues into [NetworkIdClues]. */
    fun mergeNrUeCapEnquiry(base: NetworkIdClues, tree: AsnNode): NetworkIdClues {
        val bands = base.requestedNrBands.toMutableSet()
        var sulReq = base.hasSulBandRequest
        var zteHint = base.hasZteBandHint
        var maxCarriers = base.hasMaxCarriersRequested
        var omitEnDc = base.hasOmitEnDc
        var rrcSeg = base.hasRrcSegAllowed

        fun walk(node: AsnNode) {
            if (node.name.startsWith("bandNR")) {
                node.value?.toIntOrNull()?.let { b ->
                    bands.add(b)
                    if (b in SUL_BANDS) sulReq = true
                    if (b >= 257) zteHint = true
                }
            } else when (node.name) {
                "maxCarriersRequestedDL", "maxCarriersRequestedUL" -> maxCarriers = true
                "omitEN-DC" -> if (node.value?.equals("true", ignoreCase = true) == true) omitEnDc = true
                "rrc-SegAllowed-r16" -> if (node.value != "false" && node.value != "0") rrcSeg = true
            }
            for (child in node.children) walk(child)
        }
        walk(tree)

        val ericssonMfbi = base.hasEricssonMfbi || ((14 in bands && 28 in bands) || (41 in bands && 90 in bands))
        val nokiaHint = base.hasNokiaBandHint || (26 in bands || 65 in bands)
        val zteCombo = (28 in bands && 41 in bands && 79 in bands) ||
            (1 in bands && 78 in bands && (5 in bands || 8 in bands))
        if (zteCombo) zteHint = true

        return base.copy(
            requestedNrBands = bands,
            hasSulBandRequest = sulReq,
            hasZteBandHint = zteHint,
            hasNokiaBandHint = nokiaHint,
            hasEricssonMfbi = ericssonMfbi,
            hasMaxCarriersRequested = maxCarriers,
            hasOmitEnDc = omitEnDc,
            hasRrcSegAllowed = rrcSeg,
        )
    }

    private fun digitsStr(node: AsnNode?): String? =
        node?.children?.takeIf { it.isNotEmpty() }?.joinToString("") { it.value.orEmpty() }?.takeIf { it.all(Char::isDigit) }

    private fun parseNci36(value: String): Long? {
        val hex = value.substringBefore(' ')
        if (value.endsWith("(36 bits)") && hex.length == 10) {
            return hex.toLongOrNull(16)?.ushr(4)
        }
        val bits = value.filter { it == '0' || it == '1' }
        return if (bits.length == 36) bits.toLongOrNull(2) else null
    }

    private fun countSsbBeams(node: AsnNode?): Int? {
        if (node == null) return null
        val inOne = node.find("inOneGroup")?.value?.let(::countBitOnes)
        val group = node.find("groupPresence")?.value?.let(::countBitOnes)
        if (inOne != null && group != null) return inOne * group
        if (inOne != null) return inOne
        for (name in arrayOf("shortBitmap", "mediumBitmap", "longBitmap")) {
            node.find(name)?.value?.let(::countBitOnes)?.let { return it }
        }
        return null
    }

    private fun countBitOnes(raw: String): Int? {
        val trimmed = raw.trim()
        // Efira AsnNode bitstring format: e.g. "'10101010'B" or "ff (8 bits)"
        if (trimmed.contains("bits)")) {
            val hex = trimmed.substringBefore(' ').trim()
            val v = hex.toLongOrNull(16) ?: return null
            return java.lang.Long.bitCount(v)
        }
        val bits = trimmed.filter { it == '0' || it == '1' }
        return if (bits.isNotEmpty()) bits.count { it == '1' } else null
    }
}
