package com.efira.app.ui.modem

import com.efira.app.modem.qc.CaCombo
import com.efira.app.modem.qc.CaComboSet
import com.efira.app.modem.qc.ComboBand
import com.efira.app.modem.qc.ComboRate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Where shared lists come from: the [app], the phone ("Samsung SM-S928B"), its modem firmware, when the lists were
 * written, and their source ("0xB0CD v41, 0xB826 v14", or Shannon files). [model] names the files; [sent] is set for
 * lists read from a UE Capability Information instead of the modem.
 */
internal class ComboSource(
    val app: String,
    val device: String,
    val baseband: String,
    val at: Long,
    val from: String,
    val model: String = device,
    val sent: ComboSent? = null,
)

/**
 * Lists the phone sent in a UE Capability Information: what one network was told, cut down to the bands it asked
 * about, so possibly fewer than the modem supports. [network]: "Vodafone (262 02)", empty if unknown; [asked]: "B1 B3 B7 n78",
 * empty if the network named no bands; [message]: the containers the lists come from as one UE Capability
 * Information (CapabilityMessage), null where it could not be made.
 */
internal class ComboSent(val network: String, val asked: String, val message: ByteArray? = null) {
    /** "sent to Vodafone (262 02)". */
    val words: String get() = "sent to " + network.ifEmpty { "the network" }
}

/** Share scope: every list, the visible one, or its filtered rows. */
internal enum class ComboScope { ALL, LIST, FOUND }

/**
 * A list as displayed: name, full length, remaining rows (each with its list index), and the filter as the shared text
 * words it ("“n78 40c” · without n78+n78"); empty [filter]: unfiltered.
 */
internal class ComboShown(val name: String, val total: Int, val rows: List<IndexedValue<CaCombo>>, val filter: String) {
    val narrowed: Boolean get() = filter.isNotEmpty()
}

/** A list to share, or its matching part: name, rows, and the whole list's length. */
internal class ComboPart(val name: String, val rows: List<IndexedValue<CaCombo>>, val total: Int = rows.size)

/**
 * The combinations as other apps receive them (list texts in English): a summary and one
 * line per combination for a message, the column text file, CSV, a single web page with search, and the source logs.
 */
internal object ComboShareText {
    /** Longer messages go as a file: messengers cut messages at about 4096 characters. */
    const val MESSAGE_MAX = 4_000

    fun parts(set: CaComboSet, scope: ComboScope, shown: ComboShown?): List<ComboPart> {
        val all = lists(set).map { (name, list) -> ComboPart(name, list.withIndex().toList()) }
        return when {
            shown == null || scope == ComboScope.ALL -> all
            scope == ComboScope.LIST -> all.filter { it.name == shown.name }.ifEmpty { all }
            else -> listOf(ComboPart(shown.name, shown.rows, shown.total))
        }
    }

    /** "Samsung SM-S928B · LTE CA 1583 · EN-DC 7808": the lists in one line, for a file caption. */
    fun caption(source: ComboSource, parts: List<ComboPart>): String =
        (listOf(source.device) + parts.map { "${it.name} ${it.rows.size}" } + listOfNotNull(source.sent?.words)).joinToString(" · ")

    /** Totals: list lengths and maxima, EN-DC bands, 4×4 MIMO, and each list's fastest. */
    fun summary(source: ComboSource, set: CaComboSet): String = buildString {
        appendLine(listOf(source.device, source.baseband).filter { it.isNotEmpty() }.joinToString(" · "))
        if (source.sent == null) appendLine("Combinations written ${date(source.at)}" + if (source.from.isNotEmpty()) " · ${source.from}" else "")
        else sentLines(source, source.sent).forEach(::appendLine)
        appendLine()
        val lists = lists(set)
        for ((name, list) in lists) {
            appendLine(
                "$name: " + if (list.isEmpty()) "none" else
                    "${list.size} · up to ${list.maxOf { it.dlCarriers }} carriers" +
                    (if (list.any { it.layersSaid }) ", ${list.maxOf { it.dlStreams }} layers" else "") + " · UL up to ${list.maxOf { it.ulCarriers }}",
            )
        }
        set.endc?.takeIf { it.isNotEmpty() }?.let { endc ->
            val bands = endc.flatMap { it.bands }
            appendLine("NR in EN-DC: " + bands.filter { it.nr }.map { it.band }.distinct().sorted().joinToString(" ") { "n$it" })
            appendLine("LTE in EN-DC: " + bands.filter { !it.nr }.map { it.band }.distinct().sorted().joinToString(" ") { "B$it" })
        }
        set.lte?.takeIf { it.isNotEmpty() }?.let { lte ->
            val four = lte.flatMap { it.bands }.filter { band -> band.dlLayers.any { it >= 4 } }.map { it.band }.distinct().sorted()
            if (four.isNotEmpty()) appendLine("4×4 MIMO: " + four.joinToString(" ") { "B$it" })
        }
        for ((rx, bands) in manyRx(set)) appendLine("4×$rx MIMO: " + bands.joinToString(" "))
        val fastest = lists.filter { (_, list) -> list.any { it.layersSaid } }
        if (fastest.isNotEmpty()) {
            appendLine()
            appendLine("Fastest down:")
            for ((name, list) in fastest) {
                val best = list.maxBy { ComboRate.dlMbps(it) }
                appendLine("$name: ${raised(best)} · ${best.dlStreams} layers · ${ComboRate.short(ComboRate.dlMbps(best))}")
            }
        }
        appendLine()
        append(source.app)
    }

    /** One line per combination with its list index: "#478  1A⁴ 3A⁴ 40C⁴⁴ n78A⁴₁₀₀ · 24 · 4.4G · UL 7A-n78A". */
    fun lines(source: ComboSource, parts: List<ComboPart>, filter: String): String = buildString {
        appendLine((listOf(source.device, parts.joinToString(", ") { it.name }) + listOfNotNull(source.sent?.words)).joinToString(" · "))
        if (filter.isNotEmpty() && parts.size == 1) appendLine(found(parts.single(), filter))
        for (part in parts) {
            if (parts.size > 1) {
                appendLine()
                appendLine("${part.name}: ${part.rows.size}")
            }
            for ((index, combo) in part.rows) {
                appendLine("#${index + 1}  ${raised(combo)} · ${streams(combo)} · ${peak(combo)} · UL ${combo.uplink.ifEmpty { "—" }}")
            }
        }
    }.trimEnd()

    /**
     * The page's columns: number, downlink with each carrier's layers (and MHz after "@"
     * where the modem reports them), total layers, peak rate, uplink; then incomplete lists, and logs of unparsed
     * layouts with their bytes.
     */
    fun text(source: ComboSource, set: CaComboSet, parts: List<ComboPart>, filter: String): String = buildString {
        appendLine("${source.app} — " + listOf(source.device, source.baseband).filter { it.isNotEmpty() }.joinToString(", "))
        if (source.sent == null) appendLine(date(source.at) + if (source.from.isNotEmpty()) " · ${source.from}" else "")
        else sentLines(source, source.sent).forEach(::appendLine)
        if (filter.isNotEmpty() && parts.size == 1) appendLine(found(parts.single(), filter))
        for (part in parts) {
            appendLine()
            appendLine("${part.name}: ${part.rows.size}")
            for ((index, combo) in part.rows) appendLine(columns(index, combo))
        }
        for (short in set.partial) appendLine("${short.name}: ${short.got} of ${short.total} records came")
        if (set.unknown.isNotEmpty()) {
            appendLine()
            appendLine("Unknown layouts: " + set.unknown.joinToString(", "))
            for (raw in set.raw.filter { log -> set.unknown.any { it.startsWith("0x%04X".format(log.code)) } }) {
                appendLine("0x%04X ".format(raw.code) + hex(raw.payload))
            }
        }
    }

    /** One CSV row per combination; within a cell bands are separated by "-", a band's carriers by "+". */
    fun csv(parts: List<ComboPart>): String = buildString {
        appendLine("list,no,combination,dl_layers,dl_mhz,layers,dl_peak_mbps,uplink,ul_layers,ul_qam,ul_peak_mbps")
        for (part in parts) {
            for ((index, combo) in part.rows) {
                val down = combo.downBands
                val up = combo.bands.filter { it.ulClass != null }
                val mhz = if (down.any { it.dlMhz.isNotEmpty() }) down.joinToString("-") { it.mhzText } else ""
                val qam = if (up.any { it.ulQam.isNotEmpty() }) up.joinToString("-") { it.ulQamText } else ""
                append(part.name).append(',').append(index + 1).append(',').append(combo.notation).append(',')
                append(down.joinToString("-") { it.dlLayers.joinToString("+") }).append(',').append(mhz).append(',')
                append(combo.dlStreams).append(',').append(Math.round(ComboRate.dlMbps(combo))).append(',')
                append(combo.uplink).append(',').append(up.joinToString("-") { it.ulLayers.joinToString("+") }).append(',')
                append(qam).append(',').append(Math.round(ComboRate.ulMbps(combo))).append('\n')
            }
        }
    }

    /**
     * A single web page with the lists, search and table (assets/combo_page.html, styled like efira.app/combos). Lists
     * go in as JSON, a band as [number, NR, class, layers per carrier, MHz, uplink class or null, uplink layers, uplink
     * QAM].
     */
    fun page(template: String, source: ComboSource, parts: List<ComboPart>, filter: String): String {
        val data = "{\"lists\":" + lists(parts) + "}"
        val title = "${source.device} — band combinations"
        val origin = source.sent?.let { sent -> listOf("${sent.words} on ${date(source.at)}", asked(sent), "the phone may support more") }
            ?: listOf("written ${date(source.at)}", source.from)
        val meta = (listOf(source.baseband) + origin).filter { it.isNotEmpty() }.joinToString(" · ") +
            if (filter.isNotEmpty() && parts.size == 1) " · " + found(parts.single(), filter) else ""
        return template
            .replace("{{TITLE}}", html(title))
            .replace("{{DEVICE}}", html(source.device))
            .replace("{{META}}", html(meta))
            .replace("{{APP}}", html(source.app))
            // Nothing may close the <script> element: "<" becomes its JSON escape, which parses the same.
            .replace("{{DATA}}", data.replace("<", "\\u003c"))
    }

    /**
     * The lists as the link server takes them (efira.app/api/combos, version 1), with their source: phone, firmware,
     * time, log and filter; for lists from a UE Capability Information also the network they went to ("sent", never
     * empty: the server tells such lists by it) and the bands it asked about. No SIM data.
     */
    fun upload(source: ComboSource, parts: List<ComboPart>, filter: String): String =
        "{\"v\":1,\"device\":${json(source.device)},\"baseband\":${json(source.baseband)},\"written\":${source.at}," +
            "\"source\":${json(source.from)},\"filter\":${json(if (parts.size == 1) filter else "")}," +
            (source.sent?.let { sent -> "\"sent\":${json(sent.network.ifEmpty { "the network" })},\"asked\":${json(sent.asked)}," } ?: "") +
            "\"lists\":${lists(parts)}}"

    /**
     * {"LTE CA":[{"n":1,"d":398,"u":98,"b":[[1,0,"A",[4],[],"A",[1],[256],0,[]]]}, …]}: d and u are the peak down and
     * up, Mbps; "s":1 when the uplink switches between its bands ([CaCombo.ulSwitched]); "q":[125,14] the phone's DL
     * 1024-QAM limit for the LTE carriers, a layer's weight ×100 and weighted layers ([CaCombo.qam1024Limit]). A band is
     * [number, NR, class, layers per carrier, MHz, uplink class or null, uplink layers, uplink QAM, NR subcarrier spacing
     * kHz (0: unknown), uplink MHz], and where the phone gave its DL modulation (UE Capability Information) two more: DL
     * QAM per carrier and the NR 1024-QAM rate factor ×100 (0: not given). The service takes 8, 10 or 12 fields.
     */
    private fun lists(parts: List<ComboPart>): String {
        val data = StringBuilder("{")
        parts.forEachIndexed { at, part ->
            if (at > 0) data.append(',')
            data.append(json(part.name)).append(":[")
            part.rows.forEachIndexed { row, (index, combo) ->
                if (row > 0) data.append(',')
                data.append("{\"n\":").append(index + 1).append(",\"d\":").append(Math.round(ComboRate.dlMbps(combo)))
                    .append(",\"u\":").append(Math.round(ComboRate.ulMbps(combo)))
                if (combo.ulSwitched) data.append(",\"s\":1")
                combo.qam1024Limit?.let { data.append(",\"q\":[").append(Math.round(it.scale * 100)).append(',').append(it.layers).append(']') }
                data.append(",\"b\":[")
                combo.bands.forEachIndexed { b, band ->
                    if (b > 0) data.append(',')
                    data.append('[').append(band.band).append(',').append(if (band.nr) 1 else 0).append(",\"").append(band.dlClass).append("\",")
                    ints(data, band.dlLayers).append(',')
                    ints(data, band.dlMhz).append(',')
                    data.append(band.ulClass?.let { "\"$it\"" } ?: "null").append(',')
                    ints(data, band.ulLayers).append(',')
                    ints(data, band.ulQam).append(',').append(band.scs).append(',')
                    ints(data, band.ulMhz)
                    if (band.dlQam.isNotEmpty() || band.qam1024Scale != null) {
                        data.append(',')
                        ints(data, band.dlQam).append(',').append(Math.round((band.qam1024Scale ?: 0.0) * 100))
                    }
                    data.append(']')
                }
                data.append("]}")
            }
            data.append(']')
        }
        return data.append('}').toString()
    }

    /** The logs a Qualcomm modem reported its lists in, one per line: log code, then bytes. */
    /**
     * A UE Capability Information as bare hex, 32 bytes a line: decoders that take a message in hex skip line breaks,
     * and a title or a comment would not read as hex.
     */
    fun messageHex(message: ByteArray): String = hex(message).chunked(64).joinToString("\n", postfix = "\n")

    fun logs(source: ComboSource, set: CaComboSet): String = buildString {
        appendLine("${source.app} — ${source.device}, ${source.baseband}")
        appendLine("The modem's logs of its combinations, written ${date(source.at)}: code, then the payload in hex")
        for (raw in set.raw) appendLine("0x%04X ".format(raw.code) + hex(raw.payload))
    }

    /**
     * "combos_SM-S928B_2026-11-25_EN-DC_found": a shared file name from the phone, the day and the part;
     * "…_ue-capability_…" for lists from a UE Capability Information ([sent]).
     */
    fun fileName(model: String, at: Long, parts: List<ComboPart>, scope: ComboScope, what: String? = null, sent: Boolean = false): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(at))
        val part = when {
            what != null || scope == ComboScope.ALL -> emptyList()
            scope == ComboScope.LIST -> listOfNotNull(parts.singleOrNull()?.name)
            else -> listOfNotNull(parts.singleOrNull()?.name, "found")
        }
        return (listOf("combos", model, day) + listOfNotNull("ue-capability".takeIf { sent }) + part + listOfNotNull(what)).joinToString("_") { it.replace(Regex("[^A-Za-z0-9.-]+"), "-").trim('-') }
    }

    private fun lists(set: CaComboSet): List<Pair<String, List<CaCombo>>> =
        listOf("LTE CA" to set.lte, "EN-DC" to set.endc, "NR CA" to set.nrca, "NR-DC" to set.nrdc).mapNotNull { (name, list) -> list?.let { name to it } }

    /** "EN-DC: 3 of 7808 · “n78 40c 1a 3a 7a” · without n78+n78". */
    private fun found(part: ComboPart, filter: String): String = "${part.name}: ${part.rows.size} of ${part.total} · $filter"

    /**
     * Where lists from a UE Capability Information went, and that they may be fewer than the phone supports (the
     * network asks about some bands, the phone answers for those).
     */
    private fun sentLines(source: ComboSource, sent: ComboSent): List<String> = listOfNotNull(
        "${sent.words.replaceFirstChar { it.uppercase() }} on ${date(source.at)}" + if (source.from.isNotEmpty()) " · ${source.from}" else "",
        asked(sent).ifEmpty { null }?.replaceFirstChar { it.uppercase() },
        "Only what this network was told; the phone may support more",
    )

    /** "asked about B1 B3 B7 n78"; empty if the network named no bands. */
    private fun asked(sent: ComboSent): String = if (sent.asked.isEmpty()) "" else "asked about ${sent.asked}"

    /** "   2  3C(4+4)-7A(4)   12  1.2G  3A": a combination in the page's columns, list number first. */
    fun columns(index: Int, combo: CaCombo): String {
        val down = combo.downBands.joinToString("-") { band ->
            val layers = if (!band.layersSaid) "" else if (band.dlRx.isEmpty()) band.dlLayers.joinToString("+") else band.dlLayersText
            band.name + band.dlClass + (if (layers.isEmpty()) "" else "($layers)") + if (band.dlMhz.isEmpty()) "" else "@" + band.mhzText
        }
        return "%4d  %-40s %3s %5s  %s".format(Locale.US, index + 1, down, streams(combo), peak(combo), combo.uplink.ifEmpty { "-" })
    }

    /** "1A⁴ 3C⁴⁴ n78A⁴₁₀₀": a downlink as the table writes it, each carrier's layers raised, MHz lowered. */
    fun raised(combo: CaCombo): String = combo.downBands.joinToString(" ") { band ->
        band.name + band.dlClass + downLayers(band).map(::up).joinToString("") +
            if (band.dlMhz.isEmpty()) "" else band.mhzText.map(::down).joinToString("")
    }

    /** "44", "22222222 (16)": each carrier's layers, plus their sum from four carriers on (too long to count). */
    fun layers(list: List<Int>): String =
        if (list.none { it > 0 }) "" else list.joinToString("") + if (list.size >= 4) "\u2009(${list.sum()})" else ""

    /** "12": a combination's DL layers; "—" when the modem doesn't report them (0xB0CD version 24). */
    fun streams(combo: CaCombo): String = if (combo.layersSaid) "${combo.dlStreams}" else "—"

    /** "1.2G": a combination's DL peak; "—" without layers to compute it from. */
    fun peak(combo: CaCombo): String = if (combo.layersSaid) ComboRate.short(ComboRate.dlMbps(combo)) else "—"

    /**
     * 6 → "n38 n41 n77 n78": for each Rx antenna count above four (six on an X105, eight), the bands with such a
     * carrier anywhere in the EN-DC, NR CA or NR-DC list, LTE first; four layers each.
     */
    fun manyRx(set: CaComboSet): Map<Int, List<String>> =
        listOfNotNull(set.endc, set.nrca, set.nrdc).flatten().flatMap { it.bands }
            .flatMap { band -> band.dlRx.filter { it > 4 }.distinct().map { it to band } }
            .sortedWith(compareBy({ it.first }, { it.second.nr }, { it.second.band }))
            .groupBy({ it.first }, { (_, band) -> if (band.nr) band.name else "B${band.band}" }).mapValues { (_, names) -> names.distinct() }

    /** A band's DL layers as the sheet shows them: [layers], or "4×6" for a carrier with more Rx antennas. */
    fun downLayers(band: ComboBand): String = if (band.dlRx.isEmpty()) layers(band.dlLayers) else band.dlLayersText

    private fun up(c: Char): Char = when (c) {
        in '0'..'9' -> "⁰¹²³⁴⁵⁶⁷⁸⁹"[c - '0']
        '+' -> '⁺'
        '×' -> 'ˣ'
        '(' -> '⁽'
        ')' -> '⁾'
        else -> c
    }

    private fun down(c: Char): Char = when (c) {
        in '0'..'9' -> "₀₁₂₃₄₅₆₇₈₉"[c - '0']
        '+' -> '₊'
        else -> c
    }

    private fun date(at: Long): String = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US).format(Date(at))

    // Table lookup, not String.format: a flagship's logs run to a million bytes.
    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val value = b.toInt() and 0xFF
            append(HEX[value ushr 4]).append(HEX[value and 0x0F])
        }
    }

    private const val HEX = "0123456789abcdef"

    private fun ints(to: StringBuilder, list: List<Int>): StringBuilder {
        to.append('[')
        list.forEachIndexed { at, value -> if (at > 0) to.append(','); to.append(value) }
        return to.append(']')
    }

    /** A JSON string literal: quotes, backslashes and control characters escaped. */
    private fun json(text: String): String = buildString {
        append('"')
        for (c in text) when {
            c == '"' || c == '\\' -> append('\\').append(c)
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    private fun html(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}

/**
 * The lists as text in the page's columns: number, downlink with each carrier's layers (and MHz after "@" where the
 * modem reports them), total layers, DL peak (ComboRate), uplink.
 */
internal fun combosText(lte: List<CaCombo>?, endc: List<CaCombo>?, nrca: List<CaCombo>?, nrdc: List<CaCombo>? = null): String = buildString {
    for ((title, list) in listOf("LTE CA" to lte, "EN-DC" to endc, "NR CA" to nrca, "NR-DC" to nrdc)) {
        list ?: continue
        appendLine()
        appendLine("$title: ${list.size}")
        list.forEachIndexed { index, combo -> appendLine(ComboShareText.columns(index, combo)) }
    }
}
