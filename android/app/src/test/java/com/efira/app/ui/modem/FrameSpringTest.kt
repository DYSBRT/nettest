package com.efira.app.ui.modem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSpringTest {
    private fun run(spring: FrameSpring, to: Float, seconds: Float, fps: Int): List<Float> =
        List((seconds * fps).toInt()) { spring.step(to, 1f / fps); spring.value }

    @Test
    fun itIsTheSameAtAnyFrameRate() {
        val at = listOf(30, 60, 120).map { fps ->
            val spring = FrameSpring(171f, 0.82f)
            spring.value = 400f
            spring.speed = -1500f
            run(spring, 0f, 0.5f, fps).last()
        }
        assertEquals(at[0], at[1], 0.01f)
        assertEquals(at[1], at[2], 0.01f)
    }

    @Test
    fun itRunsALittlePastTheEndAndComesBackSlowly() {
        val spring = FrameSpring(171f, 0.82f)
        spring.value = 191f
        spring.speed = -1620f
        val way = run(spring, 0f, 1.5f, 120)
        val past = way.min()
        // Some 4 points past the edge.
        assertTrue("$past", past in -7f..-2f)
        assertTrue(way.drop(way.indexOf(past)).zipWithNext().all { (a, b) -> b > a - 0.01f || kotlin.math.abs(b) < 0.5f })
        assertEquals(0f, way.last(), 0.05f)
    }

    @Test
    fun dampedInFullItNeverRunsPast() {
        val spring = FrameSpring(439f, 1f)
        val way = run(spring, 1f, 1f, 120)
        assertTrue(way.all { it <= 1f })
        assertTrue(way.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(1f, way.last(), 0.001f)
    }

    @Test
    fun itFollowsWhatMoves() {
        val spring = FrameSpring(1200f, 1f)
        var target = 0f
        repeat(60) {
            target += 2f
            spring.step(target, 1f / 120)
        }
        // Not left standing as the target moves on: some 0.06 s behind it.
        assertTrue("${target - spring.value}", target - spring.value in 5f..20f)
    }
}
