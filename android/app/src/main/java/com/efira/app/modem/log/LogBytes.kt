package com.efira.app.modem.log

import java.io.EOFException

/**
 * A growing byte buffer with the modem log encodings: unsigned and zigzag varints (small values and small deltas take
 * one byte), fixed little-endian words for headers, and strings as length plus UTF-8.
 */
internal class ByteSink(initial: Int = 4096) {
    var bytes = ByteArray(initial)
        private set
    var size = 0
        private set

    private fun room(more: Int) {
        if (size + more <= bytes.size) return
        var grown = bytes.size * 2
        while (grown < size + more) grown *= 2
        bytes = bytes.copyOf(grown)
    }

    fun byte(value: Int) {
        room(1)
        bytes[size++] = value.toByte()
    }

    fun bytes(from: ByteArray, offset: Int = 0, length: Int = from.size - offset) {
        room(length)
        System.arraycopy(from, offset, bytes, size, length)
        size += length
    }

    fun varint(value: Long) {
        var rest = value
        room(10)
        while (rest and 0x7FL.inv() != 0L) {
            bytes[size++] = ((rest and 0x7F) or 0x80).toByte()
            rest = rest ushr 7
        }
        bytes[size++] = rest.toByte()
    }

    fun varint(value: Int) = varint(value.toLong() and 0xFFFFFFFFL)

    /** Zigzag encoding: −1 → 1, 1 → 2, so small changes either way stay short. */
    fun zigzag(value: Long) = varint((value shl 1) xor (value shr 63))

    fun zigzag(value: Int) = zigzag(value.toLong())

    fun string(value: String) {
        val utf8 = value.toByteArray(Charsets.UTF_8)
        varint(utf8.size)
        bytes(utf8)
    }

    fun u16(value: Int) {
        byte(value)
        byte(value ushr 8)
    }

    fun u32(value: Int) {
        room(4)
        for (shift in 0 until 32 step 8) bytes[size++] = (value ushr shift).toByte()
    }

    fun i64(value: Long) {
        room(8)
        for (shift in 0 until 64 step 8) bytes[size++] = (value ushr shift).toByte()
    }

    /** The bytes written since [from] (a record's body, measured once written). */
    fun copyFrom(from: Int): ByteArray = bytes.copyOfRange(from, size)

    /** Drops everything after [to] (to rewrite a record with its length first). */
    fun truncate(to: Int) {
        size = to
    }

    fun reset() {
        size = 0
    }

    fun toByteArray(): ByteArray = bytes.copyOf(size)
}

/** Reads what [ByteSink] wrote; reading past the end throws [EOFException] (a log cut short when the app died). */
internal class ByteSource(private val bytes: ByteArray, var at: Int = 0, private val end: Int = bytes.size) {
    val remaining: Int get() = end - at

    fun byte(): Int {
        if (at >= end) throw EOFException()
        return bytes[at++].toInt() and 0xFF
    }

    fun bytes(length: Int): ByteArray {
        if (length < 0 || length > remaining) throw EOFException()
        val out = bytes.copyOfRange(at, at + length)
        at += length
        return out
    }

    fun skip(length: Int) {
        if (length < 0 || length > remaining) throw EOFException()
        at += length
    }

    fun varint(): Long {
        var value = 0L
        var shift = 0
        while (true) {
            val next = byte()
            value = value or ((next and 0x7F).toLong() shl shift)
            if (next and 0x80 == 0) return value
            shift += 7
            if (shift > 63) throw EOFException("varint too long")
        }
    }

    fun varintInt(): Int = varint().toInt()

    fun zigzag(): Long {
        val raw = varint()
        return (raw ushr 1) xor -(raw and 1)
    }

    fun zigzagInt(): Int = zigzag().toInt()

    fun string(): String {
        val length = varintInt()
        if (length < 0 || length > remaining) throw EOFException()
        val text = String(bytes, at, length, Charsets.UTF_8)
        at += length
        return text
    }

    fun u16(): Int = byte() or (byte() shl 8)

    fun u32(): Int {
        var value = 0
        for (shift in 0 until 32 step 8) value = value or (byte() shl shift)
        return value
    }

    fun i64(): Long {
        var value = 0L
        for (shift in 0 until 64 step 8) value = value or (byte().toLong() shl shift)
        return value
    }
}
