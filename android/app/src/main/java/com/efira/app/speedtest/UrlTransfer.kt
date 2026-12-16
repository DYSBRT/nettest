package com.efira.app.speedtest

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlin.random.Random

/** URL transfer result: speed while data flowed, bytes, duration, time to first byte, sessions. */
class UrlTransferResult(val bitsPerSecond: Double, val bytes: Long, val durationMs: Long, val firstByteMs: Long?, val sessions: Int)

/**
 * Downloads or uploads to URLs like a drive test (HTTP Get / Post, FTP Download / Upload): [sessions] parallel
 * connections (0: as many as pay off, 2 to 16), each to the next of [urls] in turn, for [seconds] (a session refetches
 * whenever a file ends) or, with 0 seconds (downloads only), each session fetching the whole file once. A transfer with
 * no data for [stallSeconds] fails (0: never).
 *
 * The result is bytes over the time from the first byte to the end (connecting is [UrlTransferResult.firstByteMs]).
 */
class UrlTransfer(
    private val client: OkHttpClient,
    /** FTP: sockets on the tested network. */
    private val sockets: SocketFactory,
    private val resolve: (String) -> List<InetAddress>,
    private val urls: List<String>,
    private val upload: Boolean,
    private val seconds: Int,
    private val sessions: Int,
    private val stallSeconds: Int,
    /** Also counts every byte moved (a script's data limit). */
    private val moved: AtomicLong? = null,
    /** First connection up (HTTP: connection acquired for a request; FTP: logged in), and first data moved. */
    private val onConnect: () -> Unit = {},
    private val onFirstData: () -> Unit = {},
) {
    private val ftp = urls.firstOrNull()?.startsWith("ftp://", ignoreCase = true) == true
    private val once = seconds <= 0 && !upload
    private val connected = AtomicBoolean()

    private fun connectedNow() {
        if (connected.compareAndSet(false, true)) onConnect()
    }

    /** The client with a connection listener (same pool and dispatcher). */
    private val http: OkHttpClient = client.newBuilder().eventListener(object : EventListener() {
        override fun connectionAcquired(call: Call, connection: Connection) = connectedNow()
    }).build()

    /** [onTick]: speed over the last second (negative before the first byte), progress (null: unknown), sessions. */
    suspend fun run(onTick: (Double, Float?, Int) -> Unit): UrlTransferResult = coroutineScope {
        if (urls.isEmpty()) throw IOException("no address")
        urls.forEach(::check)
        val auto = sessions <= 0
        val most = if (once) maxOf(1, sessions) else if (auto) AUTO_MOST else sessions
        val io = Dispatchers.IO.limitedParallelism(most + 1)
        val counter = AtomicLong()
        // Whole-file downloads: total bytes expected, for progress, as far as the servers report.
        val expected = AtomicLong()
        val failure = AtomicReference<IOException?>(null)
        val open = ConcurrentHashMap.newKeySet<Closeable>()
        val calls = ConcurrentHashMap.newKeySet<Call>()
        val started = System.nanoTime()
        val deadline = AtomicLong(if (once) Long.MAX_VALUE else started + seconds * 1_000_000_000L)
        val firstByte = AtomicLong(0)
        val lastByte = AtomicLong(started)
        val workers = ArrayList<Job>()
        var count = 0
        fun addSessions(more: Int) {
            repeat(more) {
                val index = count++
                workers += launch(io) {
                    val url = urls[index % urls.size]
                    val session = Session(index, url, counter, expected, firstByte, lastByte, failure, open, calls, deadline)
                    session.run()
                }
            }
        }
        addSessions(if (once) most else if (auto) AUTO_FIRST else sessions)

        val points = ArrayList<Pair<Long, Long>>()
        var addedAt = 0L
        var before = 0.0
        try {
            while (System.nanoTime() < deadline.get() && workers.any { it.isActive }) {
                delay(TICK_MS)
                val nanos = System.nanoTime()
                val now = (nanos - started) / 1_000_000
                val bytes = counter.get()
                points += now to bytes
                while (points.size > 1 && now - points.first().first > WINDOW_MS) points.removeAt(0)
                val first = points.first()
                val live = if (firstByte.get() == 0L) -1.0 else if (now > first.first) (bytes - first.second) * 8_000.0 / (now - first.first) else 0.0
                val progress = if (once) expected.get().takeIf { it > 0 }?.let { (bytes.toFloat() / it).coerceIn(0f, 1f) } else (now / 1000f / seconds).coerceIn(0f, 1f)
                onTick(live, progress, count)
                if (stallSeconds > 0 && nanos - lastByte.get() > stallSeconds * 1_000_000_000L) throw IOException("no data for $stallSeconds s")
                // Auto: add two more while the last two paid off ([AUTO_GAIN]), in the first third of the time.
                if (auto && !once && count < most && firstByte.get() != 0L && now - addedAt >= AUTO_STEP_MS && now < seconds * 1000L / 3) {
                    if (addedAt == 0L || live >= before * (1 + AUTO_GAIN)) {
                        addSessions(minOf(AUTO_ADD, most - count))
                        before = live
                        addedAt = now
                    }
                }
            }
        } finally {
            deadline.set(minOf(deadline.get(), System.nanoTime()))
            calls.forEach { it.cancel() }
            open.forEach { runCatching { it.close() } }
        }
        workers.joinAll()
        val ended = System.nanoTime()
        val total = counter.get()
        failure.get()?.let { if (total == 0L || once) throw it }
        if (total == 0L) throw IOException("no data")
        val from = firstByte.get().takeIf { it > 0 } ?: started
        val ms = ((ended - from) / 1_000_000).coerceAtLeast(1)
        UrlTransferResult(total * 8_000.0 / ms, total, (ended - started) / 1_000_000, (from - started) / 1_000_000, count)
    }

    private fun check(url: String) {
        val scheme = url.substringBefore("://", "").lowercase()
        val fits = if (ftp) scheme == "ftp" else scheme == "http" || scheme == "https"
        if (!fits) throw IOException("not an ${if (ftp) "FTP" else "HTTP"} address: $url")
    }

    private inner class Session(
        val index: Int,
        val url: String,
        val counter: AtomicLong,
        val expected: AtomicLong,
        val firstByte: AtomicLong,
        val lastByte: AtomicLong,
        val failure: AtomicReference<IOException?>,
        val open: MutableSet<Closeable>,
        val calls: MutableSet<Call>,
        val deadline: AtomicLong,
    ) {
        private var counted = false

        /** Data moved since the last failure, so the next one counts as the first in a row ([MAX_FAILURES]). */
        @Volatile
        private var carried = false

        fun count(bytes: Long) {
            if (bytes <= 0) return
            carried = true
            val now = System.nanoTime()
            if (firstByte.compareAndSet(0, now)) onFirstData()
            lastByte.set(now)
            counter.addAndGet(bytes)
            moved?.addAndGet(bytes)
        }

        fun expect(length: Long) {
            if (once && !counted && length > 0) {
                counted = true
                expected.addAndGet(length)
            }
        }

        suspend fun run() {
            val context = currentCoroutineContext()
            var failures = 0
            while (context.isActive && System.nanoTime() < deadline.get()) {
                try {
                    if (ftp) ftpOnce() else httpOnce()
                    if (once) return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    if (System.nanoTime() >= deadline.get() || !context.isActive) return
                    failure.compareAndSet(null, e)
                    if ((e as? HttpStatus)?.rateLimited == true) return
                    if (carried) failures = 0
                    carried = false
                    if (once || ++failures >= MAX_FAILURES) return
                    delay(RETRY_MS)
                }
            }
        }

        private fun httpOnce() {
            val request = if (upload) Request.Builder().url(url).post(NoiseBody(UPLOAD_PIECE, this, deadline)).build() else Request.Builder().url(url).build()
            val call = http.newCall(request)
            calls += call
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw HttpStatus(response.code)
                    if (upload) {
                        response.body.bytes()
                        return
                    }
                    expect(response.body.contentLength())
                    val source = response.body.source()
                    val sink = Buffer()
                    while (System.nanoTime() < deadline.get()) {
                        val read = source.read(sink, READ_BYTES)
                        if (read < 0) break
                        sink.clear()
                        count(read)
                    }
                }
            } finally {
                calls -= call
            }
        }

        private fun ftpOnce() {
            val target = FtpTarget.parse(url)
            val ftp = FtpClient(sockets, resolve, target, if (stallSeconds > 0) stallSeconds * 1000 else FTP_TIMEOUT_MS)
            open += ftp
            try {
                ftp.login()
                connectedNow()
                // Keep fetching (or sending) files over the one login until the time is up.
                while (System.nanoTime() < deadline.get()) {
                    if (upload) {
                        // Sessions other than the first write their own files.
                        val path = if (index == 0) target.path else numbered(target.path, index + 1)
                        ftp.store(path, deadline) { count(it.toLong()) }
                    } else {
                        if (once) ftp.size(target.path)?.let(::expect)
                        ftp.retrieve(target.path, deadline) { count(it.toLong()) }
                        if (once) return
                    }
                }
            } finally {
                open -= ftp
                ftp.close()
            }
        }
    }

    /** Random data posted in [size]-byte pieces, each counted as sent; stops once the time is up (the call ends). */
    private class NoiseBody(private val size: Long, private val session: UrlTransfer.Session, private val deadline: AtomicLong) : RequestBody() {
        override fun contentType() = OCTET
        override fun contentLength() = size

        override fun writeTo(sink: BufferedSink) {
            val block = NOISE
            var left = size
            while (left > 0) {
                if (System.nanoTime() >= deadline.get()) throw IOException("time is up")
                val piece = minOf(left, block.size.toLong()).toInt()
                sink.write(block, 0, piece)
                sink.flush()
                session.count(piece.toLong())
                left -= piece
            }
        }
    }

    companion object {
        private const val TICK_MS = 200L
        private const val WINDOW_MS = 1000L
        private const val AUTO_FIRST = 2
        private const val AUTO_ADD = 2
        private const val AUTO_MOST = 16
        private const val AUTO_STEP_MS = 2000L
        private const val AUTO_GAIN = 0.1
        private const val MAX_FAILURES = 5
        private const val RETRY_MS = 500L
        private const val READ_BYTES = 64L * 1024
        /** Same as the speed test's pieces: Cloudflare's `__up` accepts this size. */
        private const val UPLOAD_PIECE = 8_000_000L
        private const val FTP_TIMEOUT_MS = 15_000
        private val OCTET = "application/octet-stream".toMediaType()
        private val NOISE = Random.nextBytes(64 * 1024)

        /** "dir/file.bin" → "dir/file_2.bin". */
        internal fun numbered(path: String, number: Int): String {
            val slash = path.lastIndexOf('/')
            val dot = path.lastIndexOf('.').takeIf { it > slash + 1 } ?: return "${path}_$number"
            return path.substring(0, dot) + "_$number" + path.substring(dot)
        }
    }
}

/** A parsed FTP address: `ftp://user:password@host:port/path` (anonymous without a user). */
class FtpTarget(val host: String, val port: Int, val user: String, val password: String, val path: String) {
    companion object {
        fun parse(url: String): FtpTarget {
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: throw IOException("bad address: $url")
            if (!uri.scheme.equals("ftp", ignoreCase = true) || uri.host.isNullOrEmpty()) throw IOException("bad address: $url")
            val info = uri.rawUserInfo
            val user = info?.substringBefore(':')?.let(::decode)?.ifEmpty { null } ?: "anonymous"
            val password = info?.takeIf { ':' in it }?.substringAfter(':')?.let(::decode) ?: "anonymous@"
            // Path relative to the login directory (leading slash dropped, as browsers and curl do); a leading "%2F"
            // keeps it absolute.
            val path = decode(uri.rawPath.orEmpty().removePrefix("/"))
            if (path.isEmpty()) throw IOException("no file in $url")
            return FtpTarget(uri.host, if (uri.port > 0) uri.port else 21, user, password, path)
        }

        private fun decode(text: String) = java.net.URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
    }
}

/**
 * A minimal FTP client for speed tests: login, binary mode, passive data connections (EPSV, else PASV to the control
 * connection's address, as curl does, since a server behind NAT reports its internal one), RETR, STOR, SIZE.
 */
class FtpClient(
    private val sockets: SocketFactory,
    private val resolve: (String) -> List<InetAddress>,
    private val target: FtpTarget,
    private val timeoutMs: Int,
) : Closeable {
    private var control: java.net.Socket? = null
    private var reader: java.io.BufferedReader? = null
    private var writer: java.io.OutputStream? = null

    @Volatile
    private var data: java.net.Socket? = null

    fun login() {
        val addresses = resolve(target.host).ifEmpty { throw IOException("cannot resolve ${target.host}") }
        val socket = connectFirst(sockets, addresses, target.port, CONNECT_TIMEOUT_MS) { it.soTimeout = timeoutMs; it.tcpNoDelay = true }
        control = socket
        reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        writer = socket.getOutputStream()
        expect(reply(), 2)
        var answer = command("USER ${target.user}")
        if (answer.code == 331 || answer.code == 332) answer = command("PASS ${target.password}")
        expect(answer, 2)
        expect(command("TYPE I"), 2)
    }

    /** The file size, if the server reports it. */
    fun size(path: String): Long? = command("SIZE $path").takeIf { it.code == 213 }?.text?.trim()?.toLongOrNull()

    /** Fetches [path] until it ends or the time is up; [onBytes] on every read. */
    fun retrieve(path: String, deadline: AtomicLong, onBytes: (Int) -> Unit) {
        val socket = passive()
        try {
            expectStart(command("RETR $path"))
            val input = socket.getInputStream()
            val buffer = ByteArray(64 * 1024)
            while (System.nanoTime() < deadline.get()) {
                val read = input.read(buffer)
                if (read < 0) break
                onBytes(read)
            }
            if (System.nanoTime() >= deadline.get()) return
        } finally {
            closeData()
        }
        expect(reply(), 2)
    }

    /** Writes random data to [path] until the time is up. */
    fun store(path: String, deadline: AtomicLong, onBytes: (Int) -> Unit) {
        val socket = passive()
        try {
            expectStart(command("STOR $path"))
            val output = socket.getOutputStream()
            val block = Random.nextBytes(64 * 1024)
            while (System.nanoTime() < deadline.get()) {
                output.write(block)
                onBytes(block.size)
            }
        } finally {
            closeData()
        }
    }

    override fun close() {
        closeData()
        runCatching { control?.close() }
    }

    private fun closeData() {
        runCatching { data?.close() }
        data = null
    }

    private fun passive(): java.net.Socket {
        val host = control!!.inetAddress
        val epsv = command("EPSV")
        val port = if (epsv.code == 229) {
            Regex("""\(\|\|\|(\d+)\|\)""").find(epsv.text)?.groupValues?.get(1)?.toIntOrNull()
        } else {
            val pasv = command("PASV")
            expect(pasv, 2)
            Regex("""(\d+),(\d+),(\d+),(\d+),(\d+),(\d+)""").find(pasv.text)?.groupValues?.let { it[5].toInt() * 256 + it[6].toInt() }
        } ?: throw IOException("FTP: no passive port")
        val socket = sockets.createSocket()
        data = socket
        socket.soTimeout = timeoutMs
        socket.connect(java.net.InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        return socket
    }

    private class Reply(val code: Int, val text: String)

    private fun command(line: String): Reply {
        val out = writer ?: throw IOException("FTP: not connected")
        out.write("$line\r\n".toByteArray(Charsets.ISO_8859_1))
        out.flush()
        return reply()
    }

    /** Reads one reply, a multi-line one ("123-…" to "123 …") in full. */
    private fun reply(): Reply {
        val input = reader ?: throw IOException("FTP: not connected")
        val first = input.readLine() ?: throw IOException("FTP: the server closed the connection")
        val code = first.take(3).toIntOrNull() ?: throw IOException("FTP: $first")
        val text = StringBuilder(first.drop(4))
        if (first.getOrNull(3) == '-') {
            while (true) {
                val line = input.readLine() ?: throw IOException("FTP: the server closed the connection")
                if (line.startsWith("$code ")) {
                    text.append('\n').append(line.drop(4))
                    break
                }
                text.append('\n').append(line)
            }
        }
        return Reply(code, text.toString())
    }

    private fun expect(reply: Reply, kind: Int) {
        if (reply.code / 100 != kind) throw IOException("FTP ${reply.code} ${reply.text.lineSequence().first().trim()}")
    }

    private fun expectStart(reply: Reply) {
        if (reply.code != 125 && reply.code != 150) throw IOException("FTP ${reply.code} ${reply.text.lineSequence().first().trim()}")
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
    }
}
