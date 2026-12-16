package com.efira.app.ui.shot

import org.junit.Assert.assertEquals
import org.junit.Test

class BlankFootTest {
    private val bg = 0xFF101418.toInt()
    private val card = 0xFF1C2228.toInt()
    private val border = 0xFF2A323A.toInt()

    /** A picture of [rows], each a row's pixels. */
    private fun foot(rows: List<IntArray>) = blankFoot(rows[0].size, rows.size) { y, out -> rows[y].copyInto(out) }

    private fun plain(color: Int, width: Int = 8) = IntArray(width) { color }

    /** A card row: background at the sides, card inside, border at its edges. */
    private fun cardRow(width: Int = 8) = IntArray(width) { x ->
        when (x) {
            0, width - 1 -> bg
            1, width - 2 -> border
            else -> card
        }
    }

    @Test
    fun paddingUnderLastCard() {
        val rows = List(5) { cardRow() } + listOf(plain(border)) + List(40) { plain(bg) }
        assertEquals(40, foot(rows))
    }

    @Test
    fun pageEndingOnContent() {
        val rows = List(5) { plain(bg) } + List(3) { cardRow() }
        assertEquals(0, foot(rows))
    }

    @Test
    fun verticalGradientIsBackground() {
        val shades = List(30) { i -> plain(0xFF000000.toInt() or ((0x10 + i / 3) * 0x010101)) }
        val rows = List(4) { cardRow() } + shades
        assertEquals(30, foot(rows))
    }

    @Test
    fun fullWidthBandStopsTheFoot() {
        val rows = List(4) { cardRow() } + List(6) { plain(card) } + List(10) { plain(bg) }
        assertEquals(10, foot(rows))
    }

    @Test
    fun ditheringWithinTolerance() {
        val rows = List(4) { cardRow() } + List(20) { y -> IntArray(8) { x -> bg + ((x + y) % 3) * 0x010101 } }
        assertEquals(20, foot(rows))
    }

    @Test
    fun blurredGlassIsBackground() {
        // Colour drifting smoothly across and down, as under a blur.
        val blur = List(25) { y -> IntArray(40) { x -> 0xFF000000.toInt() or ((0x20 + x / 2 + y / 3) * 0x010101) } }
        val text = IntArray(40) { x -> if (x in 10..14) 0xFFE0E0E0.toInt() else blur[0][x] }
        assertEquals(25, foot(List(3) { text } + blur))
    }

    @Test
    fun faintEdgeInBlurStops() {
        val blur = List(10) { y -> IntArray(40) { x -> 0xFF000000.toInt() or ((0x20 + x / 2) * 0x010101) } }
        val border = IntArray(40) { x -> blur[0][x] + 0x0B0B0B }
        assertEquals(10, foot(listOf(border) + blur))
    }

    @Test
    fun blankPictureKeptWhole() {
        assertEquals(0, foot(List(12) { plain(bg) }))
    }
}
