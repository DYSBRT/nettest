package com.efira.app.speedtest

import android.content.Context
import androidx.annotation.FontRes
import androidx.annotation.StringRes
import com.efira.app.R
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.IOException
import java.net.DatagramSocket
import java.util.concurrent.atomic.AtomicLong

/**
 * A source of servers beyond the built-in kinds: its own [kind], a server list, and its own measurement ([protocol])
 * instead of plain HTTP. [SpeedProviders.all] lists the registered providers.
 */
internal interface SpeedProvider {
    /** Its servers' kind (its [ServerKind.provider] is this). */
    val kind: ServerKind

    /** Display name. */
    @get:StringRes
    val label: Int

    /** Message for a server list that failed to load. */
    @get:StringRes
    val listError: Int

    /** Preference key for the server picked from its list. */
    val savedKey: String

    /** True if its servers can measure packet loss. */
    val countsLoss: Boolean

    /** Its servers matching [search] (nearby ones when empty); throws [IOException] if the list fails to load. */
    suspend fun servers(context: Context, search: String): List<SpeedServer>

    /** Measures [server] over [client] (bound to the tested network) for one test; [Protocol.close] at the end. */
    fun protocol(client: OkHttpClient, server: SpeedServer): Protocol

    /** Typeface for the dial's figure on the whole page (not only its servers); null: [DialFigures.OPEN]. */
    val dialFigures: DialFigures? get() = null

    /** A note under its list's search field; null: none. */
    @get:StringRes
    val note: Int? get() = null

    /** Terms to agree to before its servers are picked (and tested); null: none. */
    @get:StringRes
    val consent: Int? get() = null

    /** The page with the full terms behind [consent]. */
    val consentLink: String? get() = null

    /** The most tests its servers take from one person in 24 hours, counted on the phone; null: no limit. */
    val testsPerDay: Int? get() = null

    /**
     * Its list shows each server's ping, taken in its own protocol ([Protocol.ping]), and puts the nearest first once
     * all have answered.
     */
    val pingsList: Boolean get() = false

    /** Listed after LibreSpeed in the server sheet; other providers come first. */
    val afterLibreSpeed: Boolean get() = false

    /** Its servers may run in scripts (unattended and repeated). */
    val inScripts: Boolean get() = true

    /** The most connections a direction may use; null: any. */
    val mostStreams: Int? get() = null

    /** The longest a direction may run, seconds; null: as set. */
    val longestSeconds: Int? get() = null
}

/** Typeface of the dial's figure: font, size and letter spacing. */
internal class DialFigures(@FontRes val font: Int, val sizeSp: Float, val trackingEm: Float) {
    companion object {
        /**
         * A static Roboto Flex cut (wght 270, wdth 70, opsz 144; digits and a few marks), sized and
         * spaced to match the digits on common speed test dials.
         */
        val OPEN = DialFigures(R.font.roboto_flex_dial, sizeSp = 46.0f, trackingEm = 0.069f)

        /** The dial typeface: a provider's own, else [OPEN]. */
        val shown: DialFigures get() = SpeedProviders.all.firstNotNullOfOrNull { it.dialFigures } ?: OPEN
    }
}

/** The registered providers. */
internal object SpeedProviders {
    val all: List<SpeedProvider> get() = speedProviders
}

/** Tests a day ([SpeedProvider.testsPerDay]), over the last 24 hours rather than the calendar day. */
internal object DailyTests {
    const val DAY_MS = 24 * 60 * 60_000L

    /** Start times of the last 24 hours, oldest first; ones after [now] by more than a minute (the clock went back) are dropped. */
    fun recent(times: List<Long>, now: Long): List<Long> = times.filter { it > now - DAY_MS && it <= now + 60_000L }.sorted()

    /** Tests left of [limit] now. */
    fun left(times: List<Long>, limit: Int, now: Long): Int = (limit - recent(times, now).size).coerceAtLeast(0)

    /** When the next test may start (epoch ms), or null if now: 24 hours after the start that used up the limit. */
    fun nextAt(times: List<Long>, limit: Int, now: Long): Long? {
        val recent = recent(times, now)
        if (recent.size < limit) return null
        return recent[recent.size - limit] + DAY_MS
    }
}

/**
 * How one test measures a provider's server instead of [Meter]'s HTTP requests: ping, connections, loaded ping, its own
 * figure and stop rule ([Figure]), auto connection counts, packet loss. A direction's connections close together
 * ([shut]), so whatever waits on one ends at once.
 */
internal interface Protocol : Closeable {
    /** Idle ping before the transfers: [count] replies, each passed to [onSample], ms. */
    suspend fun ping(count: Int, onSample: (Double) -> Unit): PingResult

    /** A direction of at most [maxMs] with [streams] connections starts: allows its connections. */
    fun open(upload: Boolean, maxMs: Long, streams: Int)

    /** The direction ended or was stopped: closes all its connections, and any opened before the next [open]. */
    fun shut()

    /** The server's own upload count for a direction of at most [maxMs]; null if it keeps none. */
    suspend fun uploadCount(maxMs: Long): ServerCount?

    /**
     * One connection moving data in [chunk]s while [active], reporting each piece to [count]. Returns when done or when
     * [active] turns false; throws [IOException] if it breaks (the stream then opens another).
     */
    suspend fun carry(upload: Boolean, chunk: Long, active: () -> Boolean, count: (Long) -> Unit)

    /** Loaded ping until [deadline] (ns): every reply into [latencies], some passed to [onLatency]. */
    suspend fun loadedPing(deadline: AtomicLong, latencies: MutableList<Double>, onLatency: (Double) -> Unit)

    /** Result of the loaded ping [samples]; null without any. */
    fun pingResult(samples: List<Double>): PingResult?

    /** Its figure and stop rule for one direction of at most [maxMs]; null: as for HTTP servers. */
    fun figure(maxMs: Long, upload: Boolean): Figure?

    /** Auto: initial connections of a direction; null: as for HTTP servers. */
    fun autoFirst(upload: Boolean): Int?

    /** Auto: maximum connections of a direction; null: as for HTTP servers. */
    fun autoMost(upload: Boolean): Int?

    /** Auto download: connections needed for [bitsPerSecond] at idle ping [pingMs], at most [most]. */
    fun autoStreams(bitsPerSecond: Double, pingMs: Double, most: Int): Int

    /** Auto download: how often the count is revised in the first half of the time, ms. */
    val autoStepMs: Long

    /** Starts packet-loss pings beside the transfers over a socket from [udp]; null where unsupported. */
    suspend fun startLoss(udp: () -> DatagramSocket): LossCount?

    /** Where the measuring server is, once known (after [ping]); null: the picked server's location. */
    val place: String? get() = null
}

/** Upload bytes received, as reported by the server. */
internal fun interface ServerCount {
    /** Reads the server's counts as they come (ms from its first byte, bytes) until the connection ends. */
    fun read(onCount: (atMs: Long, bytes: Long) -> Unit)
}

/** A provider's own running figure for a direction, and when the direction may end. */
internal interface Figure {
    /** Reading interval, ms: [Meter.STEP_MS] or an integer fraction of it. */
    val stepMs: Long

    /** Records the bytes moved by [atMs], at every reading. */
    fun record(atMs: Long, bytes: Long)

    /** The figure at [atMs] with [bytes] moved and [progress] of the maximum time elapsed, bit/s. */
    fun figure(atMs: Long, bytes: Long, progress: Double): Double

    /** Checked at every reading with the current figure: true once the direction may end (after its minimum time). */
    fun stop(bitsPerSecond: Double, atMs: Long, bytes: Long): Boolean
}

/** A packet-loss measurement in progress. */
internal interface LossCount {
    /**
     * Ends it and asks the server for the loss, percent; null if it counted none or didn't say. [quick]: the test was
     * stopped manually, so the reply gets little time.
     */
    suspend fun finish(quick: Boolean = false): Double?

    /** Abandons it without a result. */
    fun close()
}
