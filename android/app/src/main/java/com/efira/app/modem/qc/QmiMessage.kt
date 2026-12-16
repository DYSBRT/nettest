package com.efira.app.modem.qc

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A QMI reply, or one of its values, that doesn't match the format. */
class QmiFormatException(message: String) : Exception(message)

/**
 * A QMI service's reply to one request, as the helper relays it: message type byte (2 = response), transaction ID,
 * message ID and length of the rest, then TLVs (type, length, bytes). Numbers are little-endian. Every reply carries
 * the result as TLV 0x02: result code (0 = success) and the service's error code.
 *
 * All lengths are checked here once, so value readers never read past them. A type sent twice keeps its last value.
 */
class QmiReply private constructor(
    val message: Int,
    /** Values by type in arrival order, the result TLV (0x02) included. */
    val values: Map<Int, ByteArray>,
    val result: Int,
    val error: Int,
) {
    val ok: Boolean get() = result == 0

    fun value(type: Int): ByteArray? = values[type]

    /**
     * Reads a value front to back. Null if absent or shorter than [block] reads, so a value laid out differently loses
     * only that value, not the whole reply.
     */
    inline fun <T> read(type: Int, block: QmiValue.() -> T): T? {
        val bytes = value(type) ?: return null
        return try {
            QmiValue(bytes).block()
        } catch (_: QmiFormatException) {
            null
        }
    }

    companion object {
        private const val HEADER = 7
        private const val ANSWER = 2
        private const val OUTCOME = 0x02

        fun parse(bytes: ByteArray): QmiReply {
            if (bytes.size < HEADER) throw QmiFormatException("${bytes.size} bytes are less than a header")
            val all = QmiValue(bytes)
            if (all.u8() != ANSWER) throw QmiFormatException("not an answer")
            all.skip(2)
            val message = all.u16()
            val length = all.u16()
            if (length != all.left) throw QmiFormatException("the header says $length bytes follow, ${all.left} do")
            val values = LinkedHashMap<Int, ByteArray>()
            while (all.left > 0) {
                val type = all.u8()
                values[type] = all.bytes(all.u16())
            }
            val outcome = values[OUTCOME] ?: throw QmiFormatException("no outcome")
            if (outcome.size != 4) throw QmiFormatException("an outcome of ${outcome.size} bytes")
            return QmiValue(outcome).run { QmiReply(message, values, result = u16(), error = u16()) }
        }
    }
}

/**
 * One value's bytes, read front to back as little-endian numbers (as in QMI and the modem's own files). Reading past
 * the end throws [QmiFormatException] instead of returning garbage.
 */
class QmiValue(bytes: ByteArray) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    /** Bytes not read yet. */
    val left: Int get() = data.remaining()

    private inline fun <T> take(read: ByteBuffer.() -> T): T = try {
        data.read()
    } catch (_: BufferUnderflowException) {
        throw QmiFormatException("the value ends at ${data.limit()}, a field at ${data.position()} needs more")
    }

    fun u8(): Int = take { get().toInt() and 0xFF }
    fun i8(): Int = take { get().toInt() }
    fun u16(): Int = take { short.toInt() and 0xFFFF }
    fun i16(): Int = take { short.toInt() }
    fun u32(): Long = take { int.toLong() and 0xFFFF_FFFFL }
    fun i32(): Int = take { int }
    fun u64(): Long = take { long }

    /** A one-byte boolean. */
    fun flag(): Boolean = u8() != 0

    /** A big-endian number of [count] bytes, as NR tracking area codes are stored. */
    fun bigEndian(count: Int): Int = bytes(count).fold(0) { number, byte -> (number shl 8) or (byte.toInt() and 0xFF) }

    fun bytes(count: Int): ByteArray {
        if (count < 0 || count > left) throw QmiFormatException("$count bytes asked for, $left left")
        return ByteArray(count).also { data.get(it) }
    }

    fun skip(count: Int) {
        if (count < 0 || count > left) throw QmiFormatException("$count bytes to pass, $left left")
        data.position(data.position() + count)
    }

    inline fun <T> list(count: Int, item: QmiValue.() -> T): List<T> = List(count) { item() }

    /** Asserts the value ends here; leftover bytes mean the layout differs from what was read. */
    fun end() {
        if (left != 0) throw QmiFormatException("$left bytes left unread")
    }
}

/** Parses hex text as the helpers send it (two digits per byte, no spaces). */
fun hexToBytes(hex: String): ByteArray {
    if (hex.length % 2 != 0) throw QmiFormatException("hex of ${hex.length} digits")
    return ByteArray(hex.length / 2) { index ->
        val high = Character.digit(hex[index * 2], 16)
        val low = Character.digit(hex[index * 2 + 1], 16)
        if (high < 0 || low < 0) throw QmiFormatException("not hex at ${index * 2}")
        (high * 16 + low).toByte()
    }
}

/** An outgoing QMI request: message ID and TLVs, built with [qmiRequest]. The helper gets it as [wire]. */
class QmiRequest(val message: Int, val values: ByteArray = ByteArray(0)) {
    /** Four hex digits of the message ID, then, if there are values, a colon and the values in hex. */
    val wire: String get() = "%04x".format(message) + if (values.isEmpty()) "" else ":" + values.toHex()

    override fun equals(other: Any?): Boolean = other is QmiRequest && other.message == message && other.values.contentEquals(values)
    override fun hashCode(): Int = message * 31 + values.contentHashCode()
    override fun toString(): String = wire
}

inline fun qmiRequest(message: Int, write: QmiValues.() -> Unit = {}): QmiRequest = QmiRequest(message, QmiValues().apply(write).bytes())

/** The values of a request being built. */
class QmiValues {
    private val out = java.io.ByteArrayOutputStream()

    fun value(type: Int, write: QmiFields.() -> Unit) = raw(type, QmiFields().apply(write).bytes())

    fun raw(type: Int, bytes: ByteArray) {
        require(type in 0..0xFF && bytes.size <= 0xFFFF) { "a value of type $type and ${bytes.size} bytes" }
        out.write(type)
        out.write(bytes.size and 0xFF)
        out.write(bytes.size shr 8)
        out.write(bytes)
    }

    fun bytes(): ByteArray = out.toByteArray()
}

/** A value's fields, written in order as little-endian numbers. */
class QmiFields {
    private val out = java.io.ByteArrayOutputStream()

    fun u8(number: Int) = out.write(number and 0xFF)
    fun flag(set: Boolean) = u8(if (set) 1 else 0)
    fun u16(number: Int) = le(number.toLong(), 2)
    fun u32(number: Long) = le(number, 4)
    fun u64(number: Long) = le(number, 8)
    fun bytes(bytes: ByteArray) = out.write(bytes)

    private fun le(number: Long, count: Int) {
        for (index in 0 until count) out.write((number ushr (8 * index)).toInt() and 0xFF)
    }

    fun bytes(): ByteArray = out.toByteArray()
}

/** Lower-case hex, two digits per byte, as the helpers take and send it. */
fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val text = CharArray(size * 2)
    for (index in indices) {
        val byte = this[index].toInt() and 0xFF
        text[index * 2] = digits[byte shr 4]
        text[index * 2 + 1] = digits[byte and 15]
    }
    return String(text)
}
