package com.efira.app.modem.qc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** QMI replies as bytes: what counts as a reply, and how values are read. */
class QmiMessageTest {
    /** A reply to message 0x004F: the result, then [values] as is. */
    private fun answer(vararg values: Int, result: Int = 0, error: Int = 0): ByteArray {
        val body = intArrayOf(0x02, 4, 0, result, 0, error, 0, *values)
        return (intArrayOf(2, 7, 0, 0x4F, 0, body.size, 0) + body).map { it.toByte() }.toByteArray()
    }

    @Test
    fun anAnswerWithItsOutcomeAndValues() {
        val reply = QmiReply.parse(answer(0x10, 2, 0, 0xAA, 0xBB, 0x11, 0, 0))
        assertEquals(0x4F, reply.message)
        assertTrue(reply.ok)
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 0xBB.toByte()), reply.value(0x10))
        assertEquals(0, reply.value(0x11)!!.size)
        assertNull(reply.value(0x12))
        assertEquals(listOf(0x02, 0x10, 0x11), reply.values.keys.toList())
    }

    @Test
    fun aRefusalKeepsTheModemsCodes() {
        val reply = QmiReply.parse(answer(result = 1, error = 0x4A))
        assertFalse(reply.ok)
        assertEquals(1, reply.result)
        assertEquals(0x4A, reply.error)
    }

    @Test
    fun theLastOfTwoValuesOfOneType() {
        assertArrayEquals(byteArrayOf(9), QmiReply.parse(answer(0x10, 1, 0, 5, 0x10, 1, 0, 9)).value(0x10))
    }

    @Test
    fun whatIsNotAnAnswer() {
        val good = answer(0x10, 1, 0, 5)
        fun refused(bytes: ByteArray) = assertThrows(QmiFormatException::class.java) { QmiReply.parse(bytes) }
        refused(ByteArray(0))
        refused(good.copyOf(6))
        // An indication (4) or a request (0) instead of a response.
        refused(good.clone().also { it[0] = 4 })
        refused(good.clone().also { it[0] = 0 })
        // The header promises more than came, and less.
        refused(good.copyOf(good.size - 1))
        refused(good + 0)
        // A value claiming more than what's left, and one truncated inside its length.
        refused(answer(0x10, 9, 0, 5))
        refused(answer(0x10, 1))
        // No result TLV, and one of the wrong size.
        refused(byteArrayOf(2, 7, 0, 0x4F, 0, 4, 0, 0x10, 1, 0, 5))
        refused(byteArrayOf(2, 7, 0, 0x4F, 0, 5, 0, 0x02, 2, 0, 0, 0))
    }

    @Test
    fun aValueReadFrontToBack() {
        val value = QmiValue(byteArrayOf(0xFE.toByte(), 0xFE.toByte(), 0x34, 0x12, 0x00, 0x80.toByte(), 0x78, 0x56, 0x34, 0xF2.toByte(), 1, 2, 3, 0, 7))
        assertEquals(254, value.u8())
        assertEquals(-2, value.i8())
        assertEquals(0x1234, value.u16())
        assertEquals(-32768, value.i16())
        assertEquals(0xF2345678L, value.u32())
        assertEquals(0x010203, value.bigEndian(3))
        assertFalse(value.flag())
        assertEquals(1, value.left)
        assertThrows(QmiFormatException::class.java) { value.end() }
        assertArrayEquals(byteArrayOf(7), value.bytes(1))
        value.end()
    }

    @Test
    fun signedAndLongNumbers() {
        val value = QmiValue(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 1, 0, 0, 0, 0, 0, 0, 0x80.toByte()))
        assertEquals(-1, value.i32())
        assertEquals(Long.MIN_VALUE + 1, value.u64())
    }

    @Test
    fun readingPastTheEndIsNeverANumber() {
        fun past(read: QmiValue.() -> Unit) = assertThrows(QmiFormatException::class.java) { QmiValue(byteArrayOf(1, 2, 3)).read() }
        past { u32() }
        past { skip(2); u16() }
        past { bytes(4) }
        past { skip(4) }
        past { bytes(-1) }
        past { list(4) { u8() } }
    }

    @Test
    fun aValueTheModemCutShortIsOneThingNotKnown() {
        val reply = QmiReply.parse(answer(0x10, 1, 0, 5, 0x11, 2, 0, 0x34, 0x12))
        assertNull(reply.read(0x10) { u16() })
        assertEquals(0x1234, reply.read(0x11) { u16() })
        assertNull(reply.read(0x12) { u8() })
    }

    @Test
    fun hexAsTheHelpersSendIt() {
        assertArrayEquals(byteArrayOf(0, 0x7F, 0xAB.toByte(), 0xFF.toByte()), hexToBytes("007fABff"))
        assertEquals(0, hexToBytes("").size)
        assertThrows(QmiFormatException::class.java) { hexToBytes("abc") }
        assertThrows(QmiFormatException::class.java) { hexToBytes("0g") }
    }
}
