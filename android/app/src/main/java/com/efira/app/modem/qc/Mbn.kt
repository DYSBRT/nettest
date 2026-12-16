package com.efira.app.modem.qc

/**
 * A modem carrier configuration (MBN file, QMI PDC). The modem loads software configurations (one per carrier and
 * variant: VoLTE, VoWiFi, bands…) and one platform (hardware) configuration; each SIM has an active one and may have
 * one pending until the modem's next start.
 *
 * Seen on a Snapdragon 750G: PDC answers each request with an indication carrying the data (the QMI helper passes on
 * both); ids are 20-byte hashes for software configurations and the file path for the platform one. Registering for
 * PDC indications isn't needed: a Snapdragon 8+ Gen 1 refuses it and answers anyway.
 */
data class MbnConfig(
    /** The id as hex (what PDC takes back to select it). */
    val id: String,
    val platform: Boolean,
    val name: String?,
    val version: Long?,
    val size: Long?,
    /** File path on the phone (/…/mcfg_sw/generic/EU/DT/VoLTE/Commercial/mcfg_sw.mbn). */
    val path: String?,
) {
    /** The carrier part of the path: "generic/EU/DT/VoLTE/Commercial". */
    val where: String?
        get() {
            val p = path ?: return null
            val marker = listOf("/mcfg_sw/", "/mcfg_hw/").firstOrNull { it in p } ?: return p.substringBeforeLast('/').ifEmpty { null }
            return p.substringAfter(marker).substringBeforeLast('/').ifEmpty { null }
        }

    /** The version as PDC reports it (0x0A011F30). */
    val versionText: String? get() = version?.let { "0x%08X".format(it) }
}

class MbnState(
    val software: List<MbnConfig>,
    val platform: MbnConfig?,
    /** Active configuration per SIM, by 0-based slot; null where none. */
    val active: Map<Int, String?>,
    /** Configuration that takes over at the modem's next start, by slot; null where none. */
    val pending: Map<Int, String?>,
    /** The modem's own default (used when nothing is selected): name and version. */
    val defaultName: String?,
    /**
     * The modem's automatic selection by SIM, per slot (NV item mcfg_autoselect_by_uim: bit 0 by ICCID, 1 flex
     * mapping, 2 by IMSI; 0 off); null where the item is missing. While on, the modem may reapply its own pick when
     * the SIM is read again.
     */
    val autoSelect: Map<Int, Int?> = emptyMap(),
) {
    fun byId(id: String?): MbnConfig? = id?.let { wanted -> software.firstOrNull { it.id == wanted } }
}

/** PDC requests the app sends and the indications they return. */
object Mbn {
    private const val SOFTWARE = 1
    private const val PLATFORM = 0

    private fun tlv(type: Int, value: ByteArray): String =
        "%02x%02x%02x".format(type, value.size and 0xFF, value.size shr 8) + value.joinToString("") { "%02x".format(it) }

    private fun u32(v: Long): ByteArray = ByteArray(4) { ((v shr (8 * it)) and 0xFF).toByte() }

    private fun typeAndId(type: Int, id: ByteArray): ByteArray = u32(type.toLong()) + byteArrayOf(id.size.toByte()) + id

    /** "MMMM:PAYLOAD" for the helper; [token] tells indications apart. */
    private fun op(message: Int, token: Int, vararg tlvs: String): String = "%04x:".format(message) + tlvs.joinToString("") + tlv(0x10, u32(token.toLong()))

    /**
     * Requests for the lists and both SIMs' selections. The software list is requested with 1 in TLV 0x12: a modem
     * holds more configurations than the 25 one indication carries and returns them in parts.
     */
    fun listOps(): List<String> = listOf(
        op(0x24, 1, tlv(0x11, u32(SOFTWARE.toLong())), tlv(0x12, byteArrayOf(1))),
        op(0x24, 2, tlv(0x11, u32(PLATFORM.toLong()))),
        op(0x22, 3, tlv(0x01, u32(SOFTWARE.toLong())), tlv(0x11, u32(0))),
        op(0x22, 4, tlv(0x01, u32(SOFTWARE.toLong())), tlv(0x11, u32(1))),
        op(0x22, 5, tlv(0x01, u32(PLATFORM.toLong()))),
        op(0x2A, 6, tlv(0x01, u32(SOFTWARE.toLong()))),
    )

    /** Requests for each configuration's name, version, size and file. */
    fun infoOps(ids: List<Pair<Int, ByteArray>>): List<String> =
        ids.mapIndexed { index, (type, id) -> op(0x28, 100 + index, tlv(0x01, typeAndId(type, id))) }

    /**
     * Selects [id] for the SIM in [slot]: deactivate the current one (0x2B), select the new one (0x23), then activate
     * it (0x27). An X52 applies it in place: a few seconds without service, no modem or phone restart.
     */
    fun selectOps(slot: Int, id: ByteArray): List<String> = listOf(
        op(0x2B, 200, tlv(0x01, u32(SOFTWARE.toLong())), tlv(0x11, u32(slot.toLong()))),
        op(0x23, 201, tlv(0x01, typeAndId(SOFTWARE, id)), tlv(0x11, u32(slot.toLong()))),
        op(0x27, 202, tlv(0x01, u32(SOFTWARE.toLong())), tlv(0x11, u32(0)), tlv(0x12, u32(slot.toLong()))),
    )

    /** An indication frame's TLVs (header: flags 0x04, txid, message, length); null if not one. */
    fun indication(bytes: ByteArray?): Map<Int, ByteArray>? {
        if (bytes == null || bytes.size < 7 || bytes[0].toInt() != 0x04) return null
        val tlvs = HashMap<Int, ByteArray>()
        var p = 7
        while (p + 3 <= bytes.size) {
            val type = bytes[p].toInt() and 0xFF
            val length = (bytes[p + 1].toInt() and 0xFF) or ((bytes[p + 2].toInt() and 0xFF) shl 8)
            if (p + 3 + length > bytes.size) return null
            tlvs[type] = bytes.copyOfRange(p + 3, p + 3 + length)
            p += 3 + length
        }
        return tlvs
    }

    /** PDC's configuration list request; a modem holds more than one answer carries. */
    const val LIST = 0x24

    /**
     * Registers this client for PDC indications. Answers arrive without it (a Snapdragon 8+ Gen 1 refuses it yet
     * answers everything else), so a refusal is only noted.
     */
    internal val REGISTER: QmiRequest = qmiRequest(0x20) { value(0x10) { u8(1) } }

    /** Why [REGISTER] failed; null if the modem accepted it. */
    internal fun registerRefusal(answer: QmiPipe.Answer): String? {
        val reply = answer.reply ?: return answer.failure ?: "no answer"
        return if (reply.ok) null else "QMI error ${reply.error}"
    }

    /**
     * How long to wait for the indication after a request's answer: PDC answers most requests twice, at once and then
     * with the data. Limits and the default configuration come in the answer itself (0); activation takes longest.
     */
    fun indicationMs(message: Int): Int = when (message) {
        0x29, 0x2A -> 0
        0x27 -> 8_000
        else -> 3_000
    }

    /** Whether a list indication says more configurations remain (TLV 0x12 non-zero); repeat the request for them. */
    fun more(indication: ByteArray): Boolean = indication(indication)?.get(0x12)?.firstOrNull()?.let { it.toInt() != 0 } == true

    /** Two list indications with identical configurations: the modem restarted its list instead of continuing. */
    fun sameList(one: ByteArray, other: ByteArray): Boolean {
        val first = indication(one)?.get(0x11) ?: return false
        return indication(other)?.get(0x11)?.contentEquals(first) == true
    }

    /** Whether the indication reports success (TLV 0x01, u16 0). */
    fun indicationOk(tlvs: Map<Int, ByteArray>?): Boolean = tlvs?.get(0x01)?.let { it.size >= 2 && it[0].toInt() == 0 && it[1].toInt() == 0 } == true

    /** A list indication (0x24): (type, id) of every configuration. */
    fun configs(tlvs: Map<Int, ByteArray>?): List<Pair<Int, ByteArray>> {
        val value = tlvs?.get(0x11) ?: return emptyList()
        return runCatching {
            val r = QmiValue(value)
            List(r.u8()) {
                val type = r.u32().toInt()
                type to r.bytes(r.u8())
            }
        }.getOrDefault(emptyList())
    }

    /** A selected-config indication (0x22): the active id and the pending one. */
    fun selected(tlvs: Map<Int, ByteArray>?): Pair<ByteArray?, ByteArray?> {
        fun id(type: Int) = tlvs?.get(type)?.takeIf { it.isNotEmpty() }?.let { v -> v.copyOfRange(1, minOf(v.size, 1 + (v[0].toInt() and 0xFF))) }?.takeIf { it.isNotEmpty() }
        return id(0x11) to id(0x12)
    }

    /** A config-info indication (0x28): size (0x11), name (0x12), version (0x13), file (0x15). */
    fun info(id: String, platform: Boolean, tlvs: Map<Int, ByteArray>?): MbnConfig {
        fun u32(type: Int) = tlvs?.get(type)?.takeIf { it.size >= 4 }?.let { QmiValue(it).u32() }
        val name = tlvs?.get(0x12)?.takeIf { it.isNotEmpty() }?.let { v -> readable(String(v, 1, minOf(v.size - 1, v[0].toInt() and 0xFF), Charsets.UTF_8).trim()) }
        // A byte ('0' / '1'), then the path and a NUL.
        val path = tlvs?.get(0x15)?.let { v -> String(v, Charsets.UTF_8).trimEnd('\u0000').let { text -> text.substring(text.indexOf('/').coerceAtLeast(0)) } }?.ifEmpty { null }
        return MbnConfig(id, platform, name?.ifEmpty { null }, u32(0x13), u32(0x11), path)
    }

    /** The default-config indication (0x2A): its name (0x13, a length byte and the text). */
    fun defaultName(tlvs: Map<Int, ByteArray>?): String? =
        tlvs?.get(0x13)?.takeIf { it.isNotEmpty() }?.let { v -> readable(String(v, 1, minOf(v.size - 1, v[0].toInt() and 0xFF), Charsets.UTF_8).trim()) }?.ifEmpty { null }

    /**
     * Makes a name readable. An SM8975 (X105) names every configuration by its character codes in
     * decimal ("86 70 95 68 69 85" for VF_DEU); such a name, two or more printable codes and nothing else, is decoded.
     * Any other name stays as is.
     */
    internal fun readable(name: String): String {
        if (!DECIMAL_CODES.matches(name)) return name
        val codes = name.split(' ').map { it.toInt() }
        return if (codes.all { it in 0x20..0x7E }) codes.joinToString("") { it.toChar().toString() } else name
    }

    private val DECIMAL_CODES = Regex("\\d{2,3}( \\d{2,3})+")

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /** NV item path of the modem's automatic selection by SIM, per slot. */
    fun autoSelectPath(slot: Int) = "/nv/item_files/mcfg/mcfg_autoselect_by_uim" + if (slot == 0) "" else "_Subscription01"
}
