package com.efira.app.modem.sec

import java.io.ByteArrayOutputStream

/**
 * Byte-level protobuf access for a Shannon modem's combination files ([UeCapEdit], [UeCapBuild]): field positions, and
 * fields written the way the files have them. Nothing is decoded into a schema, so untouched bytes stay as they are.
 */
internal object UeCapWire {
    /** A field: its byte range (key included), its value if a varint, and a nested one's payload range. */
    class Field(val field: Int, val wire: Int, val start: Int, val end: Int, val from: Int, val to: Int, val value: Long) {
        fun copy(file: ByteArray, out: ByteArrayOutputStream) = out.write(file, start, end - start)
        fun payload(file: ByteArray): ByteArray = file.copyOfRange(from, to)
    }

    /** The fields of the message in [from] until [to], in order; throws if the bytes aren't one. */
    fun fields(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): List<Field> {
        val out = ArrayList<Field>()
        var at = from
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(at < to && shift < 64)
                val b = bytes[at++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b < 0x80) return result
                shift += 7
            }
        }
        while (at < to) {
            val start = at
            val key = varint()
            val wire = (key and 7).toInt()
            var payloadFrom = at
            var value = 0L
            when (wire) {
                0 -> value = varint()
                1 -> at += 8
                2 -> {
                    val length = varint()
                    require(length in 0..(to - at).toLong())
                    payloadFrom = at
                    at += length.toInt()
                }
                5 -> at += 4
                else -> throw IllegalArgumentException("wire type $wire")
            }
            require(at <= to)
            out += Field((key ushr 3).toInt(), wire, start, at, payloadFrom, at, value)
        }
        return out
    }

    /** A repeated number field's values: packed (one length-delimited run) or one value. */
    fun numbers(bytes: ByteArray, field: Field): List<Long> {
        if (field.wire == 0) return listOf(field.value)
        if (field.wire != 2) return emptyList()
        val out = ArrayList<Long>()
        var at = field.from
        while (at < field.to) {
            var result = 0L
            var shift = 0
            while (true) {
                require(at < field.to && shift < 64)
                val b = bytes[at++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b < 0x80) break
                shift += 7
            }
            out += result
        }
        return out
    }

    fun message(build: ByteArrayOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().apply(build).toByteArray()

    /** A length-delimited field around [payload]. */
    fun wrap(field: Int, payload: ByteArray): ByteArray = message { bytes(field, payload) }

    fun ByteArrayOutputStream.bytes(field: Int, payload: ByteArray) {
        varint((field.toLong() shl 3) or 2)
        varint(payload.size.toLong())
        write(payload)
    }

    /** A number field, the value's 64 bits as is (a mask with the top bit set takes ten bytes). */
    fun ByteArrayOutputStream.number(field: Int, value: Long) {
        varint(field.toLong() shl 3)
        varint(value)
    }

    /** A repeated number field written packed, as the files have it. */
    fun ByteArrayOutputStream.packed(field: Int, values: List<Int>) = bytes(field, message { values.forEach { varint(it.toLong()) } })

    fun ByteArrayOutputStream.varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        write(v.toInt())
    }
}

/** Bytes compared by content: identifies a combination by what the file holds for it. */
class UeCapKey(val bytes: ByteArray) {
    private val hash = bytes.contentHashCode()
    override fun equals(other: Any?): Boolean = other is UeCapKey && other.hash == hash && other.bytes.contentEquals(bytes)
    override fun hashCode(): Int = hash
}
