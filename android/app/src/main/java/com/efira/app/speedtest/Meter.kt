package com.efira.app.speedtest

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import java.io.IOException
import java.net.DatagramSocket
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.random.Random

/** A test's ping: interquartile mean (robust to a stray slow or lucky reply), jitter, best and worst. */
class PingResult(val ms: Double, val jitterMs: Double, val minMs: Double, val maxMs: Double)

/**
 * One direction of a test: speed without the warm-up, the result's curve (Mbit/s, every [Meter.STEP_MS]), bytes,
 * duration, loaded latency (null if no ping answered) and the peak connection count.
 */
class TransferResult(
    val bitsPerSecond: Double,
    val curve: List<Float>,
    val bytes: Long,
    val durationMs: Long,
    val latency: PingResult?,
    val streams: Int,
    /** The highest live figure, or the result if higher (null if there was none). */
    val peakBps: Double?,
    /** Total bytes over the whole time, warm-up included (as a file download would see it). */
    val averageBps: Double,
)

/**
 * Runs a speed test over an HTTP client bound to the tested network: a ping on a kept-open connection, then downloads
 * and uploads on parallel HTTP/1.1 connections, counting bytes as they arrive or leave. Each direction runs between its
 * minimum and maximum time and ends early once the result has held steady for [STEADY_MS].
 *
 * Provider servers ([SpeedProvider]) use their own [Protocol] for ping, connections, upload count, figure and stop rule
 * ([Figure]), auto counts and packet loss ([startPacketLoss]).
 *
 * [streams]: connection count, or [SpeedOptions.AUTO_STREAMS] for a multi-connection mode that starts at 18
 * connections and grows to 21–26 within a few seconds; a provider may allow fewer ([SpeedProvider.mostStreams]).
 */
class Meter(
    private val client: OkHttpClient,
    private val server: SpeedServer,
    streams: Int,
    /** Also counts every byte moved (a script's data limit); null for a plain test. */
    private val moved: AtomicLong? = null,
    /** UDP socket on the tested network for packet loss ([startPacketLoss]); null for script steps. */
    private val datagrams: (() -> DatagramSocket)? = null,
) {
    /** A provider server's own protocol for the whole test; null for HTTP servers. */
    private val protocol: Protocol? = server.kind.provider?.protocol(client, server)

    /** Connections asked for, within the provider's most ([SpeedProvider.mostStreams]). */
    private val streams: Int = server.kind.provider?.mostStreams?.takeIf { streams != SpeedOptions.AUTO_STREAMS }?.let { minOf(streams, it) } ?: streams

    /** Where the measuring server is, once the ping has found it ([Protocol.place]); null: the picked server's location. */
    val place: String? get() = protocol?.place

    /** Loaded pings use their own connection (a pool of one). */
    private val pingerLazy = lazy { client.newBuilder().connectionPool(ConnectionPool(1, 1, TimeUnit.MINUTES)).build() }
    private val pinger: OkHttpClient by pingerLazy

    /** Set by [finish]: every direction from now on ends at once. */
    @Volatile
    private var finishing = false

    /** End time of the running direction, ns ([transfer]'s deadline); null between directions. */
    @Volatile
    private var deadline: AtomicLong? = null

    /**
     * Ends the running direction now as if its time ran out, keeping what was measured (cancelling discards it). Later
     * directions end at once.
     */
    fun finish() {
        finishing = true
        deadline?.set(System.nanoTime())
    }

    /** Releases the ping connection and whatever the protocol still holds (sockets, a pending lookup). */
    fun close() {
        if (pingerLazy.isInitialized()) pinger.connectionPool.evictAll()
        protocol?.close()
    }

    /** Idle ping, ms; a provider's auto mode sizes the download by it. */
    @Volatile
    private var idlePingMs: Double? = null

    suspend fun ping(count: Int = 10, onSample: (Double) -> Unit = {}): PingResult = withContext(Dispatchers.IO) {
        protocol?.let { own -> return@withContext own.ping(count, onSample).also { idlePingMs = it.ms } }
        val samples = ArrayList<Double>()
        // The first opens the connection (TCP and TLS): not counted.
        repeat(count + 1) { index ->
            ensureActive()
            val started = System.nanoTime()
            client.newCall(server.ping()).await().use { response ->
                val took = (System.nanoTime() - started) / 1e6
                response.body.bytes()
                if (index > 0) {
                    samples += took
                    onSample(took)
                }
            }
        }
        pingSummary(samples)!!
    }

    /**
     * [onTick]: result so far (last [SHOWN_MS] in a long test; negative while nothing to show), peak, overall average
     * (0 if none) and progress. [onLatency]: each loaded ping, ms; [onStreams]: current connection count.
     */
    suspend fun download(minMs: Long, maxMs: Long, onLatency: (Double) -> Unit, onStreams: (Int) -> Unit, onTick: (bitsPerSecond: Double, peak: Double, average: Double, progress: Float) -> Unit): TransferResult =
        transfer(upload = false, minMs, maxMs, onLatency, onStreams, onTick)

    suspend fun upload(minMs: Long, maxMs: Long, onLatency: (Double) -> Unit, onStreams: (Int) -> Unit, onTick: (bitsPerSecond: Double, peak: Double, average: Double, progress: Float) -> Unit): TransferResult =
        transfer(upload = true, minMs, maxMs, onLatency, onStreams, onTick)

    private suspend fun transfer(
        upload: Boolean,
        minAsked: Long,
        maxAsked: Long,
        onLatency: (Double) -> Unit,
        onStreams: (Int) -> Unit,
        onTick: (Double, Double, Double, Float) -> Unit,
    ): TransferResult = coroutineScope {
        // A provider's servers may end a direction sooner ([SpeedProvider.longestSeconds]).
        val maxMs = server.kind.provider?.longestSeconds?.let { minOf(maxAsked, it * 1000L) } ?: maxAsked
        val minMs = minOf(minAsked, maxMs)
        val auto = streams == SpeedOptions.AUTO_STREAMS
        // Providers may set their own auto counts ([Protocol.autoFirst], [Protocol.autoMost], [Protocol.autoStreams]).
        val most = when {
            !auto -> streams
            else -> minOf(protocol?.autoMost(upload) ?: if (upload) AUTO_MOST_UP else AUTO_MOST, server.kind.provider?.mostStreams ?: Int.MAX_VALUE)
        }
        var count = when {
            !auto -> streams
            else -> minOf(most, protocol?.autoFirst(upload) ?: if (upload) AUTO_FIRST_UP else AUTO_FIRST_DOWN)
        }
        // Own threads: each stream blocks one, and a typed-in count may exceed the IO pool's 64.
        val io = Dispatchers.IO.limitedParallelism(most + 1)
        val counter = AtomicLong()
        val calls = ConcurrentHashMap.newKeySet<Call>()
        // Closing a provider's connections at the end unblocks their pending I/O.
        protocol?.open(upload, maxMs, count)
        val failure = AtomicReference<IOException?>(null)
        val stats = if (protocol != null && upload) protocol.uploadCount(maxMs) else null
        val started = System.nanoTime()
        // Moved to now once the speed holds steady, or by [finish] (to the start if it came earlier).
        val deadline = AtomicLong(started + maxMs * 1_000_000)
        this@Meter.deadline = deadline
        if (finishing) deadline.set(started)
        // The server's count: (ms since start, bytes).
        val serverCount = AtomicReference<Pair<Long, Long>?>(null)
        var serverCounted = stats != null
        stats?.let { count ->
            launch(Dispatchers.IO) {
                var origin: Long? = null
                try {
                    count.read { at, bytes ->
                        // Server times start at its first byte; aligned by the first count's arrival.
                        val zero = origin ?: ((System.nanoTime() - started) / 1_000_000 - at).also { origin = it }
                        serverCount.set(zero + at to bytes)
                    }
                } catch (e: IOException) {
                    // Closed at the end, or lost (the streams' own count takes over).
                }
            }
        }
        val workers = ArrayList<Job>()
        fun addStreams(count: Int) {
            repeat(count) {
                workers += launch(io) {
                    if (protocol != null) ownStream(protocol, upload, counter, failure, deadline) else stream(upload, counter, calls, failure, deadline)
                }
            }
        }

        addStreams(count)
        onStreams(count)

        // Loaded ping: the idle ping's request every [LATENCY_STEP_MS] on its own connection (providers:
        // [Protocol.loadedPing]), queued behind the streams' data.
        val latencies = Collections.synchronizedList(ArrayList<Double>())
        val pinging = launch(Dispatchers.IO) {
            if (protocol != null) {
                protocol.loadedPing(deadline, latencies, onLatency)
                return@launch
            }
            var opened = false
            while (isActive && System.nanoTime() < deadline.get()) {
                val sent = System.nanoTime()
                try {
                    pinger.newCall(server.ping()).await().use { response -> response.body.bytes() }
                    val took = (System.nanoTime() - sent) / 1e6
                    // The first opens the connection (TCP and TLS): not counted.
                    if (opened && System.nanoTime() < deadline.get()) {
                        latencies += took
                        onLatency(took)
                    }
                    opened = true
                } catch (e: IOException) {
                    // Lost under load; the next one still goes on time.
                }
                val wait = LATENCY_STEP_MS - (System.nanoTime() - sent) / 1_000_000
                if (wait > 0) delay(wait)
            }
        }

        val points = ArrayList<Pair<Long, Long>>()
        points += 0L to 0L
        val curve = ArrayList<Float>()
        // A client-counted upload first fills socket buffers faster than the network drains them: hide its first
        // second (the result excludes it anyway).
        val settle = if (upload && !serverCounted) UPLOAD_SETTLE_MS else 0L
        // A provider's own figure at its own interval, and its stop rule instead of [steady].
        val figure = protocol?.figure(maxMs, upload)
        val tick = figure?.stepMs ?: STEP_MS
        var ticks = 0L
        // Auto: once up to speed, add an eighth more streams (at least one) while that raises the speed by
        // [AUTO_GAIN]; stop at the first step that doesn't, at the maximum, or after a third of the time.
        var scaling = auto && protocol == null && count < most
        // Provider auto download: every [Protocol.autoStepMs] in the first half, the count from
        // [Protocol.autoStreams], never fewer. Needs the idle ping (script steps may skip it).
        val idle = idlePingMs ?: 0.0
        var ownScaling = protocol != null && auto && !upload && idle > 0
        var scaleSteps = 0L
        var addedAt = 0L
        var before = 0.0
        val scaleUntil = minOf(maxMs / 3, AUTO_SCALE_UNTIL_MS)
        // Per-step results, for [steady].
        val estimates = ArrayList<Pair<Long, Double>>()
        // Peak = highest live figure, not the best second: buffered data released at once makes a second faster than
        // the link.
        var peak = 0.0
        try {
            while (System.nanoTime() < deadline.get() && workers.any { it.isActive }) {
                delay(tick)
                val now = (System.nanoTime() - started) / 1_000_000
                // The server offered a count but sent none: use the streams' own.
                if (serverCounted && serverCount.get() == null && now >= STATS_WAIT_MS) serverCounted = false
                val (at, bytes) = if (serverCounted) serverCount.get() ?: (now to 0L) else now to counter.get()
                if (at > points.last().first) points += at to bytes
                // A provider's stop rule ends the direction, but never before the minimum time.
                if (figure != null) {
                    figure.record(at, bytes)
                    val stop = figure.stop(figure.figure(at, bytes, (now.toDouble() / maxMs).coerceIn(0.0, 1.0)), at, bytes)
                    if (stop && now >= minMs) deadline.set(System.nanoTime())
                }
                if (ownScaling && protocol != null && now >= (scaleSteps + 1) * protocol.autoStepMs) {
                    scaleSteps = now / protocol.autoStepMs
                    val done = now.toDouble() / maxMs
                    if (done > 0.5 || figure == null) {
                        ownScaling = false
                    } else {
                        val needed = protocol.autoStreams(figure.figure(at, bytes, done), idle, most)
                        if (needed > count) {
                            addStreams(needed - count)
                            count = needed
                            onStreams(count)
                            addedAt = now
                        }
                    }
                }
                if (++ticks % (STEP_MS / tick) != 0L) continue
                val progress = (now.toFloat() / maxMs).coerceIn(0f, 1f)
                if (settle > 0 && now < settle + STEP_MS) {
                    curve += UNKNOWN
                    onTick(-1.0, peak, 0.0, progress)
                    continue
                }
                // Last-second speed: decides whether more streams pay off.
                val back = points.lastOrNull { it.first <= at - WINDOW_MS && it.first >= settle } ?: points.first { it.first >= settle }
                val live = if (at > back.first) (bytes - back.second) * 8_000.0 / (at - back.first) else 0.0

                if (scaling && now >= addedAt + scaleWait(upload, first = addedAt == 0L)) {
                    // First check: per-stream speed; later: gain of the last step.
                    val pays = if (addedAt == 0L) live / count >= AUTO_PER_STREAM_BPS else live >= before * (1 + AUTO_GAIN)
                    if (pays && now < scaleUntil) {
                        val more = minOf(most, count + maxOf(1, count / AUTO_STEP_SHARE)) - count
                        addStreams(more)
                        count += more
                        onStreams(count)
                        before = live
                        addedAt = now
                        scaling = count < most
                    } else {
                        scaling = false
                    }
                }

                val from = warmUntil(now, settle, addedAt)
                val estimate = figure?.figure(at, bytes, progress.toDouble()) ?: result(points, from, settle)
                estimates += now to estimate
                // The live figure is the result so far, which converges on the final one, rather than per-second radio
                // noise; a shorter window after adding streams and in long tests ([shownFrom]).
                val shown = shownFrom(now, from, settle, ownFigure = figure != null)?.let { result(points, it, settle) } ?: estimate
                curve += (shown / 1e6).toFloat()
                peak = maxOf(peak, shown)
                val start = points.lastOrNull { it.first <= settle } ?: points.first()
                val average = if (at > start.first) (bytes - start.second) * 8_000.0 / (at - start.first) else 0.0
                onTick(shown, peak, average, progress)
                if (figure == null && !scaling && now >= minMs && now - from >= STEADY_MS && steady(estimates, now)) deadline.set(System.nanoTime())
            }
        } finally {
            // Anything still opening a connection sees the time is up.
            deadline.set(minOf(deadline.get(), System.nanoTime()))
            this@Meter.deadline = null
            calls.forEach { it.cancel() }
            protocol?.shut()
            pinging.cancel()
        }
        workers.joinAll()
        // The server's count if it gave one (what crossed the network), else the streams'.
        val total = if (serverCounted) points.last().second else counter.get()
        if (total == 0L) throw failure.get() ?: IOException("no data")
        val end = points.last().first
        val start = points.lastOrNull { it.first <= settle } ?: points.first()
        val bitsPerSecond = figure?.figure(end, points.last().second, 1.0) ?: result(points, warmUntil(end, settle, addedAt), settle)
        val loaded = synchronized(latencies) { latencies.toList() }
        TransferResult(
            bitsPerSecond, curve, total, end, if (protocol != null) protocol.pingResult(loaded) else pingSummary(loaded), count,
            peakBps = maxOf(peak, bitsPerSecond).takeIf { it > 0 },
            averageBps = if (end > start.first) (points.last().second - start.second) * 8_000.0 / (end - start.first) else 0.0,
        )
    }

    /** One connection: back-to-back requests until the deadline, counting bytes as they move. */
    private suspend fun stream(upload: Boolean, counter: AtomicLong, calls: MutableSet<Call>, failure: AtomicReference<IOException?>, deadline: AtomicLong) {
        val context = currentCoroutineContext()
        // Consecutive failures ([MAX_FAILURES]); a request that moved data resets the count.
        var failures = 0
        var carried = false
        // Reads go into a buffer whose segments are released at once: nothing is copied out.
        val sink = Buffer()
        while (context.isActive && System.nanoTime() < deadline.get()) {
            val request = if (upload) {
                Request.Builder().url(server.upload()!!).post(RandomBody(UPLOAD_CHUNK, counter, moved)).build()
            } else {
                Request.Builder().url(server.download(DOWNLOAD_CHUNK)).build()
            }
            val call = client.newCall(request)
            calls += call
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw HttpStatus(response.code)
                    if (!upload) {
                        val source = response.body.source()
                        while (System.nanoTime() < deadline.get()) {
                            val read = source.read(sink, READ_BYTES)
                            if (read < 0) break
                            sink.clear()
                            counter.addAndGet(read)
                            moved?.addAndGet(read)
                            carried = true
                        }
                    } else {
                        response.body.bytes()
                        carried = true
                    }
                }
            } catch (e: IOException) {
                // Cut at the deadline, or this connection failed; the others continue.
                if (System.nanoTime() >= deadline.get() || !context.isActive) break
                failure.compareAndSet(null, e)
                if ((e as? HttpStatus)?.rateLimited == true) break
                if (carried) failures = 0
                carried = false
                if (++failures >= MAX_FAILURES) break
                delay(200)
            } finally {
                calls -= call
            }
        }
    }

    /** One stream to a provider's server: a connection (reopened if it breaks) moving data until the time is up. */
    private suspend fun ownStream(protocol: Protocol, upload: Boolean, counter: AtomicLong, failure: AtomicReference<IOException?>, deadline: AtomicLong) {
        val context = currentCoroutineContext()
        val active = { context.isActive && System.nanoTime() < deadline.get() }
        // Consecutive failures ([MAX_FAILURES]); moving data resets the count. Counted over the whole test, ordinary
        // closes would end a long test early.
        var failures = 0
        var carried = false
        val count = { bytes: Long ->
            counter.addAndGet(bytes)
            moved?.addAndGet(bytes)
            carried = true
        }
        while (active()) {
            try {
                protocol.carry(upload, if (upload) UPLOAD_CHUNK else DOWNLOAD_CHUNK, active, count)
            } catch (e: IOException) {
                // Cut at the deadline, or this connection failed; the others continue.
                if (!active()) break
                failure.compareAndSet(null, e)
                if (carried) failures = 0
                carried = false
                if (++failures >= MAX_FAILURES) break
                delay(200)
            }
        }
    }

    /** Starts a provider's packet-loss pings over [datagrams] ([Protocol.startLoss]); null if unsupported. */
    internal suspend fun startPacketLoss(): LossCount? {
        val make = datagrams ?: return null
        val own = protocol ?: return null
        return own.startLoss(make)
    }

    /** Time streams get to reach speed before the count is judged (upload buffers fill first), ms. */
    private fun scaleWait(upload: Boolean, first: Boolean): Long = when {
        first -> if (upload) UPLOAD_SETTLE_MS + WINDOW_MS else AUTO_FIRST_WAIT_MS
        else -> if (upload) WINDOW_MS + UPLOAD_SETTLE_MS / 2 else WINDOW_MS
    }

    /**
     * Start of the result window, ms: skips slow start and setup (a quarter of the time, at most [WARM_UP_MOST_MS]), an
     * upload's first second, and the second after streams were added.
     */
    private fun warmUntil(now: Long, settle: Long, addedAt: Long): Long =
        maxOf(minOf((now * WARM_UP_SHARE).toLong(), WARM_UP_MOST_MS), settle, if (addedAt > 0) addedAt + WINDOW_MS else 0L)

    /** True if the result varied less than [STEADY_SPREAD] over the last [STEADY_MS]. */
    private fun steady(estimates: List<Pair<Long, Double>>, now: Long): Boolean {
        if (estimates.isEmpty() || estimates.first().first > now - STEADY_MS) return false
        var low = Double.MAX_VALUE
        var high = 0.0
        for (index in estimates.indices.reversed()) {
            val (at, value) = estimates[index]
            if (at < now - STEADY_MS) break
            low = minOf(low, value)
            high = maxOf(high, value)
        }
        return low > 0 && (high - low) / high <= STEADY_SPREAD
    }

    /** [size] random (incompressible) bytes, counted as handed to the connection. */
    private class RandomBody(private val size: Long, private val counter: AtomicLong, private val moved: AtomicLong?) : RequestBody() {
        override fun contentType() = OCTET
        override fun contentLength() = size

        override fun writeTo(sink: BufferedSink) {
            var left = size
            var offset = Random.nextInt(NOISE.size / PIECE) * PIECE
            while (left > 0) {
                val piece = minOf(left, PIECE.toLong()).toInt()
                sink.write(NOISE, offset, piece)
                sink.flush()
                counter.addAndGet(piece.toLong())
                moved?.addAndGet(piece.toLong())
                left -= piece
                offset = (offset + PIECE) % NOISE.size
            }
        }
    }

    companion object {
        /** How often the speed is read, ms. */
        const val STEP_MS = 200L

        /** The live speed is measured over this last stretch, ms. */
        private const val WINDOW_MS = 1000L

        /** Longest window of the displayed value, ms: a typical test's length. */
        internal const val SHOWN_MS = 15_000L

        /** Initial part of an upload left out of the figure, ms. */
        const val UPLOAD_SETTLE_MS = 1000L

        /** A curve point with no speed to show (the upload's first second). */
        const val UNKNOWN = -1f

        /** Share of the elapsed time excluded from the result at the start… */
        private const val WARM_UP_SHARE = 0.25

        /** …up to this long, ms, so a test of minutes keeps all but its start. */
        private const val WARM_UP_MOST_MS = 5_000L

        /** Loaded ping interval, ms (non-provider servers). */
        private const val LATENCY_STEP_MS = 250L

        /** How long the result must hold steady to end a direction early, ms (non-provider servers). */
        private const val STEADY_MS = 2000L

        /** Allowed variation meanwhile, as a share of the result. */
        private const val STEADY_SPREAD = 0.03

        /** A stream gives up after this many consecutive failures with no data moved. */
        private const val MAX_FAILURES = 5

        /** Auto: initial and maximum connections per direction (as in common apps). */
        private const val AUTO_FIRST_DOWN = 16
        private const val AUTO_FIRST_UP = 6
        private const val AUTO_MOST = 32
        private const val AUTO_MOST_UP = 16

        /** Auto: each step adds 1/this of the open connections (16 → 18 → 20 → 22…). */
        private const val AUTO_STEP_SHARE = 8

        /** Auto: first check of a download's speed, ms (connections are past slow start by then). */
        private const val AUTO_FIRST_WAIT_MS = 1_500L

        /** Auto: at first, add more only if each connection carries at least this much, bit/s… */
        private const val AUTO_PER_STREAM_BPS = 2e6

        /** …and later only while the last step raised the speed by this share. */
        private const val AUTO_GAIN = 0.04

        /** Auto: no connections are added after this, ms (nor after a third of the maximum time). */
        private const val AUTO_SCALE_UNTIL_MS = 8_000L

        /** Fall back to the streams' count if a promised server upload count hasn't arrived by then, ms. */
        private const val STATS_WAIT_MS = 2_000L

        private const val READ_BYTES = 256L * 1024
        private const val DOWNLOAD_CHUNK = 25_000_000L
        private const val UPLOAD_CHUNK = 8_000_000L
        private const val PIECE = 64 * 1024
        /** 1 MiB of random data, sent repeatedly. */
        private val NOISE = Random.nextBytes(16 * PIECE)
        private val OCTET = "application/octet-stream".toMediaType()

        /** True when the error is the test being stopped, not a failure. */
        fun stopped(e: Throwable) = e is CancellationException

        /**
         * Speed from [from] to the last of [points] (ms since start, bytes by then). If the direction ended before
         * [from] (cut short by failures), the speed over everything measured after [settle].
         */
        internal fun result(points: List<Pair<Long, Long>>, from: Long, settle: Long): Double {
            val end = points.last()
            val warm = points.lastOrNull { it.first <= from }?.takeIf { end.first - it.first >= STEP_MS }
                ?: points.lastOrNull { it.first <= settle }
                ?: points.first()
            return if (end.first > warm.first) (end.second - warm.second) * 8_000.0 / (end.first - warm.first) else 0.0
        }

        /**
         * Start of the live figure's window at [now], ms, or null for the result window ([from]). Just after streams
         * were added: the last second (not with [ownFigure]). Past [SHOWN_MS]: the last [SHOWN_MS], since a long
         * cumulative result barely moves when the speed changes (a carrier added). The final figure is still the full
         * result.
         */
        internal fun shownFrom(now: Long, from: Long, settle: Long, ownFigure: Boolean): Long? = when {
            !ownFigure && from > now - WINDOW_MS -> maxOf(now - WINDOW_MS, settle)
            now - SHOWN_MS > from -> now - SHOWN_MS
            else -> null
        }

        /** Interquartile mean, jitter, best and worst ping; null without samples. */
        internal fun pingSummary(samples: List<Double>): PingResult? {
            if (samples.isEmpty()) return null
            val sorted = samples.sorted()
            val jitter = samples.zipWithNext { a, b -> abs(b - a) }.average().takeIf { !it.isNaN() } ?: 0.0
            return PingResult(interquartileMean(sorted), jitter, sorted.first(), sorted.last())
        }

        /** Mean of the middle half of [sorted] (all of it under four values). */
        internal fun interquartileMean(sorted: List<Double>): Double {
            val cut = sorted.size / 4
            return sorted.subList(cut, sorted.size - cut).average()
        }
    }
}
