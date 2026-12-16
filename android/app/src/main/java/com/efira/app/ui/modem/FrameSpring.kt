package com.efira.app.ui.modem

import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A spring integrated per frame: the target may change every frame, and motion continues from the current position
 * and velocity. Compose animations restart on each new target and stand still for their first frame, so one chasing a
 * moving target never starts. [damping] 1 doesn't overshoot; less does.
 */
internal class FrameSpring(stiffness: Float, damping: Float) {
    private val w = sqrt(stiffness)
    private val s = damping * w
    private val d = w * sqrt(max(0f, 1f - damping * damping))

    var value = 0f
    var speed = 0f

    /** Advances [dt] seconds towards [to] (exact for any frame length). */
    fun step(to: Float, dt: Float) {
        val x = value - to
        val e = exp(-s * dt)
        if (d == 0f) {
            val b = speed + w * x
            value = to + (x + b * dt) * e
            speed = (speed - w * b * dt) * e
        } else {
            val c = cos(d * dt)
            val q = sin(d * dt)
            value = to + e * (x * c + (speed + s * x) / d * q)
            speed = e * (speed * c - (s * speed + w * w * x) / d * q)
        }
    }

    /** True when within [by] of [to] and slower than [slow]. */
    fun there(to: Float, by: Float, slow: Float): Boolean = abs(value - to) < by && abs(speed) < slow

    companion object {
        /** Longest frame caught up in one step, s. */
        const val LONGEST_S = 0.064f

        /** Seconds from [last] to [now] (nanoseconds), clamped to 0..[LONGEST_S]. */
        fun seconds(last: Long, now: Long): Float = ((now - last).coerceAtLeast(0L) / 1e9f).coerceAtMost(LONGEST_S)
    }
}

/** Drives [spring] towards [target] (state) frame by frame while they differ, passing each value to [set]. */
internal suspend fun follow(spring: FrameSpring, target: () -> Float, set: (Float) -> Unit) {
    while (true) {
        snapshotFlow(target).first { abs(it - spring.value) > 0.02f }
        var last = System.nanoTime()
        while (!spring.there(target(), 0.05f, 1f)) withFrameNanos { now ->
            spring.step(target(), FrameSpring.seconds(last, now))
            last = max(last, now)
            set(spring.value)
        }
        spring.value = target()
        spring.speed = 0f
        set(spring.value)
    }
}
