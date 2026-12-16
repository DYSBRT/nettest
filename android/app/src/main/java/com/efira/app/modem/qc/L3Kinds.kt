package com.efira.app.modem.qc

/** Signalling filter groups; only protocols the app decodes. */
enum class L3Group(val title: String) { NAS("NAS"), GERAN("RRC GERAN"), UMTS("RRC UMTS"), LTE_RRC("RRC EUTRA"), NR_RRC("RRC NR"), IMS("IMS") }

/**
 * A message kind in the signalling filter: group, then protocol (NAS), channel (RRC; [L3Kinds.PDU] for a configuration
 * piece logged on its own) or nothing (IMS), then name.
 */
data class L3Kind(val group: L3Group, val sub: String, val name: String) {
    val id: String get() = "${group.name}|$sub|$name"
}

/** A filter protocol or channel with its kinds; [title] is empty for IMS, whose methods sit under the group. */
class L3FilterSub(val group: L3Group, val title: String, val kinds: List<L3Kind>) {
    val wildcard: String get() = "${group.name}|$title|*"
}

class L3FilterGroup(val group: L3Group, val subs: List<L3FilterSub>) {
    val kinds: List<L3Kind> get() = subs.flatMap { it.kinds }
    val wildcard: String get() = "${group.name}|*"
}

/** Tri-state of a filter node: all shown, none, or some. */
enum class Tick { ON, OFF, SOME }

object L3Kinds {
    const val PDU = "PDU"

    fun of(message: L3Message): L3Kind = when (message.layer) {
        L3Layer.LTE_EMM, L3Layer.LTE_ESM, L3Layer.NR_MM, L3Layer.NR_SM, L3Layer.GMM, L3Layer.GSM_SM, L3Layer.GSM_MM, L3Layer.GSM_CC,
        L3Layer.SMS, L3Layer.SS ->
            L3Kind(L3Group.NAS, message.layer.label, message.name)
        L3Layer.UMTS_RRC -> L3Kind(L3Group.UMTS, message.channel ?: "RRC", message.name)
        // GERAN is split by protocol, not channel: RR (with broadcast) and RLC/MAC.
        L3Layer.GSM_RR, L3Layer.GSM_RMAC -> L3Kind(L3Group.GERAN, message.layer.label, message.name)
        L3Layer.LTE_RRC -> L3Kind(L3Group.LTE_RRC, message.channel ?: "RRC", message.name)
        L3Layer.NR_RRC -> L3Kind(L3Group.NR_RRC, message.channel ?: PDU, message.name)
        // Responses go under the method they answer (from CSeq).
        L3Layer.SIP -> L3Kind(L3Group.IMS, "", message.detail ?: message.name)
    }

    /**
     * Whether every one of [words] (lower case) occurs in the message's protocol, channel, name, inner message, detail
     * or hints ([facts]): "nr reconf" finds NR reconfigurations, "release" releases of either RAT.
     */
    fun matches(message: L3Message, words: List<String>, facts: String? = null): Boolean {
        if (words.isEmpty()) return true
        val text = listOfNotNull(message.layer.label, message.channel, message.name, message.inside, message.detail, facts).joinToString(" ").lowercase()
        return words.all { it in text }
    }

    /** Lower-case words of a search. */
    fun words(query: String): List<String> = query.trim().lowercase().split(' ', '\t').filter { it.isNotEmpty() }

    /**
     * Kinds listed before any message arrives: every message name the app uses, each group's protocols or channels in
     * the order below, names alphabetical (IMS: methods in the order below).
     */
    private val CATALOGUE: Map<L3Group, List<Pair<String, List<String>>>> = mapOf(
        L3Group.NAS to listOf(
            "MM5G" to L3.NR_MM.values + listOf("5GMM message", "5GMM message (protected)"),
            "SM5G" to L3.NR_SM.values + listOf("5GSM message"),
            "CC" to L3.GSM_CC_TYPES.values + listOf("CC message"),
            "MM" to L3.GSM_MM_TYPES.values + listOf("MM message"),
            "GMM" to L3.GMM.values + listOf("GMM message"),
            "EMM" to L3.LTE_EMM.values + listOf("Service Request", "EMM message", "EMM message (protected)"),
            "ESM" to L3.LTE_ESM.values + listOf("ESM message"),
            "SMS" to L3.SMS_TYPES.values + listOf("SMS message"),
            "SM" to L3.GSM_SM_TYPES.values.distinct() + listOf("SM message"),
            "SS" to L3.SS_TYPES.values + listOf("SS message"),
        ),
        L3Group.UMTS to listOf(
            "DL-DCCH" to L3.UMTS_DL_DCCH,
            "UL-DCCH" to L3.UMTS_UL_DCCH + L3.UMTS_UL_DCCH_LATER,
            "DL-CCCH" to L3.UMTS_DL_CCCH,
            "UL-CCCH" to L3.UMTS_UL_CCCH + L3.UMTS_UL_CCCH_LATER,
            "PCCH" to listOf("Paging Type 1"),
            "BCCH-BCH" to L3.UMTS_BROADCAST,
            "BCCH-FACH" to L3.UMTS_BCCH_FACH,
        ),
        L3Group.GERAN to listOf(
            "RR" to L3.GSM_RR.values + listOf("Channel Request"),
            "RMAC" to L3.GPRS_DL.values + L3.GPRS_UL.values + listOf("Unknown DL RLC/MAC Message", "Unknown UL RLC/MAC Message"),
        ),
        L3Group.LTE_RRC to listOf(
            "BCCH-BCH" to listOf("Master Information Block"),
            "BCCH-DL-SCH" to listOf("System Information Block Type 1", "System Information"),
            "BCCH-DL-SCH-BR" to L3.LTE_BR,
            "MCCH" to L3.LTE_MCCH,
            "PCCH" to listOf("Paging"),
            "DL-CCCH" to L3.LTE_DL_CCCH,
            "DL-DCCH" to L3.LTE_DL_DCCH,
            "UL-CCCH" to L3.LTE_UL_CCCH + L3.LTE_UL_CCCH_LATER,
            "UL-DCCH" to L3.LTE_UL_DCCH + L3.LTE_UL_DCCH_LATER,
        ),
        L3Group.NR_RRC to listOf(
            "BCCH-BCH" to listOf("MIB"),
            // Qualcomm logs the SIBs after SIB1 on their own, split out of the System Information.
            "BCCH-DL-SCH" to listOf("SIB1", "System Information") + (2..9).map { "SIB$it" },
            "PCCH" to listOf("Paging"),
            "DL-CCCH" to L3.NR_DL_CCCH,
            "DL-DCCH" to L3.NR_DL_DCCH,
            "UL-CCCH" to L3.NR_UL_CCCH,
            "UL-CCCH1" to listOf(L3.NR_UL_CCCH1),
            "UL-DCCH" to L3.NR_UL_DCCH + L3.NR_UL_DCCH_LATER,
            PDU to L3.NR_PIECES.values.map { it.title },
        ),
        L3Group.IMS to listOf(
            "" to listOf("REGISTER", "INVITE", "PRACK", "CANCEL", "ACK", "BYE", "SUBSCRIBE", "NOTIFY", "UPDATE", "REFER", "MESSAGE", "INFO", "PUBLISH", "OPTIONS"),
        ),
    )

    /** The filter tree: the catalogue plus any [seen] kinds missing from it (sorted in; new channels last). */
    fun tree(seen: Collection<L3Kind>): List<L3FilterGroup> = L3Group.entries.map { group ->
        val known = CATALOGUE[group].orEmpty()
        val extra = seen.filter { it.group == group }.groupBy { it.sub }
        val subs = known.map { it.first } + extra.keys.filter { sub -> known.none { it.first == sub } }
        L3FilterGroup(group, subs.map { sub ->
            val names = known.firstOrNull { it.first == sub }?.second.orEmpty()
            val more = extra[sub].orEmpty().map { it.name }.filter { it !in names }.distinct()
            // IMS keeps the method order with extras after it; elsewhere all alphabetical.
            val all = if (group == L3Group.IMS) names + more.sorted() else (names + more).distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
            L3FilterSub(group, sub, all.map { L3Kind(group, sub, it) })
        })
    }
}

/**
 * Hidden signalling kinds: kind ids, plus "group|channel|*" / "group|*" for a whole protocol, channel or group, so a
 * kind first seen later stays hidden with it.
 */
class L3Filter(val hidden: Set<String>) {
    val active: Boolean get() = hidden.isNotEmpty()

    fun hides(kind: L3Kind): Boolean =
        kind.id in hidden || "${kind.group.name}|${kind.sub}|*" in hidden || "${kind.group.name}|*" in hidden

    fun tick(kinds: List<L3Kind>): Tick {
        val off = kinds.count(::hides)
        return when (off) {
            0 -> Tick.ON
            kinds.size -> Tick.OFF
            else -> Tick.SOME
        }
    }

    /** Shows a whole group if it was partly or fully hidden; hides it if it was fully shown. */
    fun toggle(group: L3FilterGroup): L3Filter {
        val within = hidden.filterTo(HashSet()) { it.startsWith("${group.group.name}|") }
        return if (tick(group.kinds) == Tick.ON) L3Filter(hidden - within + group.wildcard) else L3Filter(hidden - within)
    }

    fun toggle(group: L3FilterGroup, sub: L3FilterSub): L3Filter {
        val prefix = "${sub.group.name}|${sub.title}|"
        val within = hidden.filterTo(HashSet()) { it.startsWith(prefix) }
        if (tick(sub.kinds) == Tick.ON) return L3Filter(hidden - within + sub.wildcard).collapsed(group)
        var next = hidden - within
        // Showing one channel of a fully hidden group keeps its other channels hidden.
        if (group.wildcard in next) next = next - group.wildcard + group.subs.filter { it !== sub }.map { it.wildcard }
        return L3Filter(next)
    }

    fun toggle(group: L3FilterGroup, sub: L3FilterSub, kind: L3Kind): L3Filter {
        if (!hides(kind)) return L3Filter(hidden + kind.id).collapsed(group)
        var next = hidden - kind.id
        if (group.wildcard in next) next = next - group.wildcard + group.subs.filter { it !== sub }.map { it.wildcard } + sub.wildcard
        if (sub.wildcard in next) next = next - sub.wildcard + sub.kinds.filter { it != kind }.map { it.id }
        return L3Filter(next)
    }

    /** Replaces a channel with all kinds hidden by its wildcard, and a group with all channels hidden by its own. */
    private fun collapsed(group: L3FilterGroup): L3Filter {
        var next = hidden
        for (sub in group.subs) {
            if (sub.kinds.isNotEmpty() && sub.kinds.all { L3Filter(next).hides(it) } && sub.wildcard !in next && group.wildcard !in next) {
                next = next.filterNotTo(HashSet()) { it.startsWith("${sub.group.name}|${sub.title}|") } + sub.wildcard
            }
        }
        if (group.wildcard !in next && group.subs.all { it.wildcard in next }) {
            next = next.filterNotTo(HashSet()) { it.startsWith("${group.group.name}|") } + group.wildcard
        }
        return L3Filter(next)
    }
}

/**
 * A named signalling filter: the kinds it hides ([L3Filter.hidden]). Applying it restores exactly that filter; a kind
 * first seen later is hidden only if its whole channel or group was hidden when saved. Shared by both SIMs, kept in
 * save order.
 */
data class L3FilterTemplate(val id: String, val name: String, val hidden: Set<String>) {
    companion object {
        /** Maximum name length, to fit a filter chip. */
        const val NAME_MAX = 40

        fun newId(): String = java.util.UUID.randomUUID().toString()

        /** Templates parsed from their stored text; empty for missing or broken text. */
        fun read(text: String?): List<L3FilterTemplate> {
            val list = text?.let { runCatching { org.json.JSONArray(it) }.getOrNull() } ?: return emptyList()
            return (0 until list.length()).mapNotNull { index ->
                val json = list.optJSONObject(index) ?: return@mapNotNull null
                val id = json.optString("id").ifEmpty { return@mapNotNull null }
                val hidden = json.optJSONArray("hidden") ?: return@mapNotNull null
                L3FilterTemplate(id, json.optString("name"), (0 until hidden.length()).map { hidden.optString(it) }.filter { it.isNotEmpty() }.toSet())
            }
        }

        fun write(list: List<L3FilterTemplate>): String = org.json.JSONArray(
            list.map { template ->
                org.json.JSONObject().put("id", template.id).put("name", template.name).put("hidden", org.json.JSONArray(template.hidden.sorted()))
            },
        ).toString()

        /**
         * One-line summary of a filter, for a template saved without a name: the groups shown, partly shown ones via
         * [partly] ("RRC NR, NAS (part)"); if fewer are hidden than shown, the hidden ones via [allBut] ("All but IMS,
         * NAS (part)"); [nothing] when every group is hidden.
         */
        fun summary(filter: L3Filter, tree: List<L3FilterGroup>, partly: (String) -> String, allBut: (String) -> String, nothing: String): String {
            val ticks = tree.map { it.group.title to filter.tick(it.kinds) }
            val on = ticks.filter { it.second == Tick.ON }.map { it.first }
            val some = ticks.filter { it.second == Tick.SOME }.map { it.first }
            val off = ticks.filter { it.second == Tick.OFF }.map { it.first }
            return when {
                on.isEmpty() && some.isEmpty() -> nothing
                off.size + some.size in 1 until on.size -> allBut((off + some.map(partly)).joinToString(", "))
                else -> (on + some.map(partly)).joinToString(", ")
            }
        }
    }
}
