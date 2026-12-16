package com.efira.app.modem

import com.efira.app.modem.qc.lteBandForEarfcn

/**
 * Fills in the band, width, transmit antennas and uplink of LTE carriers that have a cell but lack them. Qualcomm
 * reports a carrier's band and width only in its CA list (B184), which can omit a carrier (seen on X52 and X55; on an
 * X85 the PCell in about half the rounds). The band follows from the EARFCN (36.101); the width is the one RRC gave
 * when adding the cell ([NrFrame.lteWidths] of [frame]), else the SIM's own cell's (QMI; RRC gives a PCell its width
 * only in the MIB). Transmit antennas are the ports RRC gave the cell ([NrFrame.lteTxPorts]): a Dimensity reads them
 * from the PBCH of its PCell only.
 *
 * An SCell's uplink ([com.efira.app.modem.qc.DiagCarrier.ulConfigured]) is the one RRC gave it ([NrFrame.lteUplinks]),
 * else none on a downlink-only band. Qualcomm says nothing of it, and an SCell counted as sending in one window
 * (X85: uplink reports on SCell 1, a B32 cell) would keep its held figures and stay listed as an uplink carrier after
 * RRC takes its uplink away. Modem values win. Also used by efira.app's log viewer.
 */
fun ResolvedSim.withLteBands(frame: NrFrame?): ResolvedSim {
    val diag = sim.diag ?: return this
    // Fast path: called for every reading, and most have nothing to fill in.
    val ports = frame?.lteTxPorts.orEmpty()
    if (diag.carriers.none { it.earfcn != null && (it.band == null || it.bandwidthMhz == null || it.slot > 0 && it.ulConfigured == null || it.txAntennas == null && ports.isNotEmpty()) }) return this
    val widths = frame?.lteWidths.orEmpty()
    val uplinks = frame?.lteUplinks.orEmpty()
    val carriers = diag.carriers.map { c ->
        val earfcn = c.earfcn ?: return@map c
        val band = c.band ?: earfcn.takeIf { it in 0..Int.MAX_VALUE }?.let { lteBandForEarfcn(it.toInt()) }
        val width = c.bandwidthMhz ?: c.pci?.let { pci ->
            widths[LteCellId(earfcn, pci)] ?: sim.cells.firstOrNull { it.isCell(earfcn, pci) }?.bandwidthKhz?.let { it / 1000.0 }
        }
        val uplink = if (c.slot == 0) c.ulConfigured
            else c.ulConfigured ?: c.pci?.let { uplinks[LteCellId(earfcn, it)] } ?: false.takeIf { band in DOWNLINK_ONLY }
        val tx = c.txAntennas ?: c.pci?.let { ports[LteCellId(earfcn, it)] }
        if (band == c.band && width == c.bandwidthMhz && uplink == c.ulConfigured && tx == c.txAntennas) c
            else c.copy(band = band, bandwidthMhz = width, ulConfigured = uplink, txAntennas = tx)
    }
    if (carriers.indices.all { carriers[it] === diag.carriers[it] }) return this
    return ResolvedSim(sim.copy(diag = diag.copy(carriers = carriers)), operator, primary, secondary, neighbours)
}

/** LTE bands without an uplink (36.101 Table 5.5-1: supplemental downlink, LTE-U). */
private val DOWNLINK_ONLY = setOf(29, 32, 67, 69, 75, 76, 252, 255)

/** Whether this is the serving or aggregated LTE cell on [earfcn] with [pci]. */
private fun RadioCell.isCell(earfcn: Long, pci: Int): Boolean =
    rat == Rat.LTE && role != CellRole.NEIGHBOUR && arfcn?.toLong() == earfcn && this.pci == pci
