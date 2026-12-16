package com.efira.app.modem.qc

import com.efira.app.modem.Rat
import com.efira.app.modem.RtpStream
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToLong

/**
 * Serializes the statistics in the form [DiagStats.parse] reads back, rounded to 0.001. `exact` marks every figure as
 * explicit, where the helper's JSON leaves some to be derived. Only fields listed here are written, so a new field
 * stays out of anonymous logs ([com.efira.app.modem.log.AnonymousLog]) until added. [code] maps a cell's PCI to its
 * stand-in.
 * Never written: an RTP stream's SSRC and a GSM channel's training sequence (the last digit of the BSIC).
 */
internal fun DiagStats.toJson(code: (Rat, Int) -> Int = { _, pci -> pci }): JSONObject {
    val out = JSONObject().put("exact", 1).put("ms", windowMs)
    out.put("carriers", JSONArray().also { list -> for (carrier in carriers) list.put(json(carrier, code)) })
    if (nr.isNotEmpty()) out.put("nr", JSONArray().also { list -> for (carrier in nr) list.put(json(carrier, code)) })
    out.int("lte_ta", lteTimingAdvance).int("nr_ta", nrTimingAdvance)
    val layers = JSONObject()
    val physical = JSONObject()
    for ((key, rates) in listOf("nr" to nrLayers, "lte" to lteLayers)) {
        rates ?: continue
        layers.put(key, numbers(listOf(rates.macDown, rates.macUp, rates.rlcDown, rates.rlcUp, rates.pdcpDown, rates.pdcpUp)))
        physical.number(key, rates.phyDown)
    }
    if (layers.length() > 0) out.put("layers", layers).put("phy_down", physical)
    nrNeighbours?.let { beams ->
        out.put("nr_nb", JSONArray().also { list -> for (b in beams) list.put(JSONArray().put(b.arfcn).put(code(Rat.NR, b.pci)).put(b.beam ?: JSONObject.NULL).put(round(b.rsrp)).put(round(b.rsrq)).also { a -> b.sinr?.let { a.put(round(it)) } }) })
    }
    if (lteNeighbours.isNotEmpty()) {
        out.put("lte_nb", JSONArray().also { list ->
            for (n in lteNeighbours) list.put(JSONArray().put(n.earfcn).put(code(Rat.LTE, n.pci)).put(round(n.rsrp)).put(orNull(n.rsrq)).put(orNull(n.sinr)))
        })
    }
    rtpDown?.let { out.put("rtp_down", json(it)) }
    rtpUp?.let { out.put("rtp_up", json(it)) }
    speech?.let { out.put("speech", JSONArray().put(it.down ?: JSONObject.NULL).put(it.up ?: JSONObject.NULL)) }
    callLink?.let { link ->
        link.roundTripMs?.let { out.put("rtt", it) }
        com.efira.app.modem.CallLink.ratOf(link.access)?.let { out.put("rtp_rat", it) }
        if (link.rohcDown != null || link.rohcUp != null) out.put("rohc", JSONArray().put(link.rohcDown?.let(::round) ?: JSONObject.NULL).put(link.rohcUp?.let(::round) ?: JSONObject.NULL))
    }
    out.text("nr_rrc", nrRrcState)
    nrPrachPower?.let { out.put("nr_prach", round(it)) }
    debug?.let { out.put("dbg", it.toJson()) }
    gprs?.let { out.put("gprs", json(it)) }
    gsm?.let { out.put("gsm", json(it)) }
    wcdma?.let {
        out.put(
            "wcdma",
            JSONObject().number("tx", it.txPower).number("sir", it.sir).number("bler", it.bler).number("tpc_dl", it.tpcDown)
                .int("rach_max", it.rachMaxPreambles).int("rach_offset", it.rachPowerOffset).number("rach_tx", it.rachTxPower).int("rach_max_tx", it.rachMaxTxPower)
                .text("rrc", it.rrcState),
        )
    }
    if (nrRatesByCarrier) out.put("nr_by_cc", true)
    if (nrDownByCarrier) out.put("nr_down_by_cc", true)
    if (nrUpByCarrier) out.put("nr_up_by_cc", true)
    subscriptions?.let { subs ->
        out.put("subs", JSONArray(subs.counts))
        if (subs.logs.isNotEmpty()) out.put("sub_logs", JSONArray().also { list -> for (l in subs.logs) list.put(JSONArray().put(l.subscription).put(l.code).put(l.count)) })
    }
    return out
}

private fun json(c: DiagCarrier, code: (Rat, Int) -> Int): JSONObject = JSONObject().put("slot", c.slot)
    .long("earfcn", c.earfcn).int("pci", c.pci?.let { code(Rat.LTE, it) }).int("band", c.band).number("bw", c.bandwidthMhz).int("state", c.state)
    .number("rsrp", c.rsrp).number("rsrq", c.rsrq).number("sinr", c.sinr)
    .put("tb", c.transportBlocks).number("mbps_sched", c.mbps).number("ul_mbps", c.ulMbps)
    .number("bler", c.bler).number("mcs", c.mcs).number("rbs", c.rbs).text("mod", c.modulation)
    .int("rank", c.rank).int("tm", c.transmissionMode).int("tx", c.txAntennas).int("rx", c.rxAntennas).number("layers", c.layers)
    .numbers("rsrp_rx", c.rsrpRx).numbers("rsrq_rx", c.rsrqRx).numbers("sinr_rx", c.sinrRx)
    .number("ul_rbs", c.ulRbs).number("ul_mcs", c.ulMcs).text("ul_mod", c.ulModulation).number("ul_pwr", c.ulPower)
    .number("ul_pucch", c.ulPucch).number("ul_bler", c.ulBler)
    .counts("mods", c.mods).counts("ul_mods", c.ulMods).counts("ranks", c.ranks)
    .number("cqi0", c.cqi0).number("cqi1", c.cqi1).int("pmi", c.pmi).int("ri", c.reportedRank).counts("cp", c.prefixes)
    .apply { c.ulExtendedPrefix?.let { put("ul_ecp", it) } }
    .numbers("mbps_cw", c.cwMbps).numbers("mcs_cw", c.cwMcs)
    .apply { c.cwModulation?.let { words -> put("mod_cw", JSONArray().also { list -> for (word in words) list.put(word ?: JSONObject.NULL) }) } }
    .counts("ft", c.frameTiming).int("ul_hop", c.ulHopping).int("ul_ant", c.ulAntennas)
    .apply { c.ulConfigured?.let { put("ul_conf", it) } }
    .long("ul_earfcn", c.ulEarfcn).number("pathloss", c.pathloss).number("rs_pwr", c.rsPower)

private fun json(c: DiagNrCarrier, code: (Rat, Int) -> Int): JSONObject = JSONObject().put("cc", c.cc)
    .apply { c.pcell?.let { put("pcell", it) } }
    .put("pci", code(Rat.NR, c.pci)).put("arfcn", c.arfcn).long("dl_arfcn", c.dlArfcn).int("band", c.band).int("bw", c.bandwidthMhz)
    .int("scs", c.scsKhz).int("max_layers", c.maxLayers)
    .number("rsrp", c.rsrp).number("rsrq", c.rsrq).number("sinr", c.sinr).int("cqi", c.cqi).int("ri", c.ri)
    .put("tb", c.transportBlocks).number("mbps_sched", c.mbps).number("ul_mbps", c.ulMbps)
    .number("bler", c.bler).number("mcs", c.mcs).number("rbs", c.rbs).number("layers", c.layers).text("mod", c.modulation).int("rx", c.rxAntennas)
    .number("bsinr", c.beamSinr).number("csinr", c.csiSinr).int("csi_ports", c.csiPorts).int("bwp", c.bwp)
    .numbers("rsrp_rx", c.rsrpRx).numbers("sinr_rx", c.sinrRx).numbers("csinr_rx", c.csiSinrRx)
    .number("ul_rbs", c.ulRbs).number("ul_mcs", c.ulMcs).text("ul_mod", c.ulModulation).number("ul_layers", c.ulLayers)
    .text("ul_tx_mode", c.ulTxMode).number("ul_pwr", c.ulPower).number("ul_pucch", c.ulPucch).number("ul_bler", c.ulBler)
    .counts("mods", c.mods).counts("ul_mods", c.ulMods).long("ul_arfcn", c.ulArfcn).number("ul_srs", c.ulSrs)
    .number("dl_gr", c.dlGrants).number("ul_gr", c.ulGrants).int("ssb", c.ssb).number("csi_rsrp", c.csiRsrp)
    .number("ul_mac", c.ulMacMbps).number("ul_phy", c.ulPhyMbps).number("dl_phy", c.dlPhyMbps).number("mbps", c.dlMacMbps).number("ul_phr", c.ulHeadroom)
    .apply { if (c.scg) put("scg", true) }

private fun json(r: RtpStream): JSONArray = JSONArray().put(r.spanMs).put(r.packets).put(r.bytes ?: JSONObject.NULL).put(r.lost).put(r.payloadBytes).put(r.payloadType)
    .put(round(r.jitterMs)).put(r.clockHz).put(r.total ?: JSONObject.NULL).put(r.totalLost).put(r.modemDropped ?: JSONObject.NULL).put(r.modemLate ?: JSONObject.NULL)

private fun json(g: DiagGprs): JSONObject = JSONObject().put("dl_ts", g.dlTimeslots).put("ul_ts", g.ulTimeslots).put("rx", g.rxDbm).int("tx", g.txDbm)
    .int("ta", g.timingAdvance).number("dl_kbps", g.dlKbps).number("ul_kbps", g.ulKbps).number("dl_blocks", g.dlBlocks).number("ul_blocks", g.ulBlocks)
    .number("rlc_retx", g.rlcRetx).number("llc_retx", g.llcRetx).number("llc_bler", g.llcBler).int("ul_cs", g.ulCodingScheme)
    .apply {
        for ((key, tbf) in listOf("dl_tbf" to g.dlTbf, "ul_tbf" to g.ulTbf)) {
            tbf?.let { put(key, JSONArray().put(it.tfi ?: -1).put(it.timeslots).put(if (it.egprs) 1 else 0).put(it.window ?: 0)) }
        }
    }
    .int("dl_cs", g.dlCodingScheme).number("dl_rlc_kbps", g.dlRlcKbps).number("ul_rlc_kbps", g.ulRlcKbps)

private fun json(g: DiagGsm): JSONObject = JSONObject().number("ci", g.ci).int("tx", g.txDbm).int("ta", g.timingAdvance).apply {
    g.dedicated?.let { d ->
        val channel = JSONObject().int("type", d.type).int("sub", d.subchannel).int("tn", d.timeslot).int("hop", d.hopping?.let { if (it) 1 else 0 })
            .int("maio", d.maio).int("hsn", d.hsn).int("arfcn", d.arfcn).int("freqs", d.frequencies).int("cipher", d.cipher).int("mode", d.mode)
            .int("dtx", d.dtx?.let { if (it) 1 else 0 }).int("txlev", d.txLevel).int("ta", d.timingAdvance).int("rlt", d.radioLinkCounter)
        if (d.rxLevFull != null && d.rxLevSub != null) channel.put("rxlev", JSONArray().put(d.rxLevFull).put(d.rxLevSub))
        if (d.rxQualFull != null && d.rxQualSub != null) channel.put("rxqual", JSONArray().put(d.rxQualFull).put(d.rxQualSub))
        put("ded", channel)
    }
    if (g.reselection.isNotEmpty()) put("resel", JSONArray().also { list -> for (r in g.reselection) list.put(JSONArray().put(r.arfcn).put(r.rxLev).put(r.c1).put(r.c2)) })
    if (g.channels.isNotEmpty()) put("chans", JSONArray().also { list -> for (c in g.channels) list.put(JSONArray().put(c.arfcn).put(c.timeslot).put(round(c.rxDbm)).put(orNull(c.ci))) })
    g.speech?.let { s ->
        put("speech", JSONObject().put("ch", s.channel).int("dl", s.dlMode).int("ul", s.ulIndex).int("q", s.quality).put("acs", JSONArray().put(s.acsDl ?: 0).put(s.acsUl ?: 0)))
    }
}

private fun round(value: Double): Any = if (value.isNaN() || value.isInfinite()) JSONObject.NULL else (value * 1000).roundToLong().let { if (it % 1000 == 0L) it / 1000 else it / 1000.0 }
private fun orNull(value: Double?): Any = value?.let(::round) ?: JSONObject.NULL
private fun numbers(values: List<Double?>): JSONArray = JSONArray().also { list -> for (value in values) list.put(orNull(value)) }

private fun JSONObject.number(key: String, value: Double?): JSONObject = apply { if (value != null && !value.isNaN() && !value.isInfinite()) put(key, round(value)) }
private fun JSONObject.int(key: String, value: Int?): JSONObject = apply { if (value != null) put(key, value) }
private fun JSONObject.long(key: String, value: Long?): JSONObject = apply { if (value != null) put(key, value) }
private fun JSONObject.text(key: String, value: String?): JSONObject = apply { if (!value.isNullOrEmpty()) put(key, value) }
private fun JSONObject.numbers(key: String, values: List<Double?>?): JSONObject = apply { if (values != null) put(key, numbers(values)) }
private fun JSONObject.counts(key: String, values: List<Long>?): JSONObject = apply { if (values != null) put(key, JSONArray().also { list -> for (value in values) list.put(value) }) }
