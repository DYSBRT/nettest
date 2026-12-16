package com.efira.app.speedtest

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** M-Lab's lists, the daily count, and [Meter] over the MSAK protocol against a small server on loopback. */
class MsakProtocolTest {
    private lateinit var server: FakeMsakServer

    @Before
    fun start() {
        server = FakeMsakServer()
    }

    @After
    fun stop() {
        server.close()
    }

    private fun meter(streams: Int = SpeedOptions.AUTO_STREAMS) = Meter(
        OkHttpClient(),
        SpeedServer(MlabDirectory.NEAREST_ID, "Nearest", MlabProvider.kind, "http://127.0.0.1:${server.port}/v2/nearest/msak/throughput1".toHttpUrl()),
        streams,
    )

    @Test
    fun locateThenFourStreamsEachWayWithTheServersUploadCount() = runBlocking {
        val meter = meter()
        try {
            val ping = meter.ping(count = 3)
            assertTrue(ping.ms >= 0)
            // Locate once, then the machine's root: the first request opens the connection.
            assertEquals(1, server.locates.get())
            assertEquals(4, server.roots.get())
            assertEquals("Testville · tst01", meter.place)
            val locate = server.queries.first { it.first == "/v2/nearest/msak/throughput1" }.second
            assertEquals("efira-msak", locate["client_library_name"])
            assertEquals("android", locate["client_os"])

            var most = 0
            val down = meter.download(1_000, 1_500, {}, { most = maxOf(most, it) }) { _, _, _, _ -> }
            assertEquals(4, most)
            assertEquals(4, down.streams)
            assertTrue(down.bytes > 0)
            val downloads = server.queries.filter { it.first == MsakProtocol.DOWNLOAD_PATH }.map { it.second }
            assertEquals(4, downloads.size)
            for (query in downloads) {
                assertEquals("T0K3N", query["access_token"])
                assertEquals("4", query["streams"])
                assertEquals("bbr", query["cc"])
                // The time left plus a second.
                assertTrue(query["duration"]!!.toLong() in 2_000L..2_600L)
            }
            assertTrue(server.pongs.get() >= 4)

            val up = meter.upload(1_000, 1_500, {}, {}) { _, _, _, _ -> }
            assertEquals(4, up.streams)
            assertTrue(up.bytes > 0)
            // The server's count, not what went into the sockets.
            assertTrue("${up.bytes} vs ${server.uploaded.get()}", up.bytes <= server.uploaded.get())
            assertEquals(4, server.queries.count { it.first == MsakProtocol.UPLOAD_PATH })
        } finally {
            meter.close()
        }
    }

    @Test
    fun aTypedCountAboveTheProtocolsMostIsCut() = runBlocking {
        val meter = meter(streams = 16)
        try {
            meter.ping(count = 1)
            val down = meter.download(500, 500, {}, {}) { _, _, _, _ -> }
            assertEquals(4, down.streams)
        } finally {
            meter.close()
        }
    }

    @Test
    fun aDirectionStaysWithinTheServersTime() = runBlocking {
        val meter = meter(streams = 1)
        try {
            meter.ping(count = 1)
            // Ended early by hand: only what was asked matters here.
            val stopper = launch {
                delay(1_000)
                meter.finish()
            }
            meter.download(500, 600_000, {}, {}) { _, _, _, _ -> }
            stopper.cancel()
            val asked = server.queries.first { it.first == MsakProtocol.DOWNLOAD_PATH }.second["duration"]!!.toLong()
            assertTrue(asked <= 25_000)
        } finally {
            meter.close()
        }
    }

    @Test
    fun locatesRateLimitIsAnHttpStatus() = runBlocking {
        server.locateStatus = 429
        val meter = meter()
        try {
            val failure = runCatching { meter.ping(count = 1) }.exceptionOrNull()
            assertTrue(failure is HttpStatus && failure.rateLimited)
        } finally {
            meter.close()
        }
    }

    @Test
    fun locateAnswer() {
        val targets = MlabLocate.parse(
            """{"results":[{"machine":"mlab1-prg05.mlab-oti.measurement-lab.org","hostname":"msak-mlab1-prg05.mlab-oti.measurement-lab.org",
            "location":{"city":"Prague","country":"CZ"},"urls":{
            "wss:///throughput/v1/download":"wss://msak-mlab1-prg05.mlab-oti.measurement-lab.org/throughput/v1/download?access_token=a&index=0",
            "wss:///throughput/v1/upload":"wss://msak-mlab1-prg05.mlab-oti.measurement-lab.org/throughput/v1/upload?access_token=a&index=0",
            "ws:///throughput/v1/download":"ws://msak-mlab1-prg05.mlab-oti.measurement-lab.org/throughput/v1/download?access_token=a"}},
            {"machine":"mlab2-ham02.mlab-oti.measurement-lab.org","hostname":"x","urls":{}}]}""",
        )
        // The second has no throughput URLs.
        assertEquals(1, targets.size)
        val target = targets.single()
        assertEquals("prg05", target.site)
        assertEquals("Prague", target.city)
        val download = target.url(upload = false)!!
        assertEquals("https", download.scheme)
        assertEquals("/throughput/v1/download", download.encodedPath)
        assertEquals("a", download.queryParameter("access_token"))
        assertEquals("https://msak-mlab1-prg05.mlab-oti.measurement-lab.org/", target.root.toString())
        assertTrue(MlabLocate.parse("").isEmpty())
    }

    @Test
    fun sitesByCityHealthyAndWithTheTest() {
        val metros = MlabDirectory.parseSites(
            """{
            "msak-mlab1-prg04.x":{"Health":{"Score":1},"Registration":{"City":"Prague","CountryCode":"CZ","Metro":"prg","Site":"prg04","Services":{"msak/throughput1":[]}}},
            "msak-mlab2-prg05.x":{"Health":{"Score":1},"Registration":{"City":"Prague","CountryCode":"CZ","Metro":"prg","Site":"prg05","Services":{"msak/throughput1":[]}}},
            "msak-mlab1-prg03.x":{"Health":{"Score":0},"Registration":{"City":"Prague","CountryCode":"CZ","Metro":"prg","Site":"prg03","Services":{"msak/throughput1":[]}}},
            "msak-mlab1-ams05.x":{"Health":{"Score":1},"Registration":{"City":"Amsterdam","CountryCode":"NL","Metro":"ams","Site":"ams05","Services":{"msak/latency1":[]}}},
            "msak-mlab1-fra03.x":{"Health":{"Score":1},"Registration":{"City":"Frankfurt","CountryCode":"DE","Metro":"fra","Site":"fra03","Services":{"msak/throughput1":[]}}},
            "msak-mlab1-iad05.x":{"Health":{"Score":1},"Registration":null}
            }""",
        )
        assertEquals(listOf("Frankfurt", "Prague"), metros.map { it.city })
        val prague = metros.last()
        assertEquals(listOf("prg04", "prg05"), prague.sites)
        val server = prague.server(java.util.Locale.ENGLISH)
        assertEquals("mlab:prg", server.id)
        assertEquals(listOf("prg04", "prg05"), server.base.queryParameterValues("site"))
        assertEquals("Czechia", server.location)
        assertTrue(prague.matches("czech", java.util.Locale.ENGLISH))
        assertTrue(prague.matches("prg05", java.util.Locale.ENGLISH))
        assertEquals("prg", MlabDirectory.metroOf("prg05"))
    }

    @Test
    fun theServersCountOnAConnection() {
        assertEquals(123_456L, MsakProtocol.receivedBytes("""{"Application":{"BytesSent":10,"BytesReceived":123456},"ElapsedTime":250000,"TCPInfo":{"MinRTT":9000}}"""))
        assertNull(MsakProtocol.receivedBytes("""{"Network":{"BytesReceived":5}}"""))
        assertNull(MsakProtocol.receivedBytes("not json"))
    }

    @Test
    fun testsADayOverTheLast24Hours() {
        val day = DailyTests.DAY_MS
        val now = 10 * day
        val times = listOf(now - day - 1, now - day + 1_000, now - 5_000, now + 10 * 60_000L)
        // Older than a day and ahead of the clock by more than a minute are dropped.
        assertEquals(listOf(now - day + 1_000, now - 5_000), DailyTests.recent(times, now))
        assertEquals(38, DailyTests.left(times, 40, now))
        assertNull(DailyTests.nextAt(times, 40, now))
        // At the limit: 24 hours after the oldest that counts.
        assertEquals(now - day + 1_000 + day, DailyTests.nextAt(times, 2, now))
        val full = List(40) { now - it * 60_000L }
        assertEquals(0, DailyTests.left(full, 40, now))
        assertNotNull(DailyTests.nextAt(full, 40, now))
    }
}

/**
 * A small M-Lab machine and Locate on loopback: Locate's answer points at itself (`ws://`), the root answers 404,
 * and the throughput paths speak throughput1 over WebSocket: the download sends binary messages (with a ping first and
 * a count every 100 ms), the upload counts what arrives and sends `Application.BytesReceived` every 100 ms; both close
 * after the asked duration.
 */
private class FakeMsakServer {
    private val socket = ServerSocket(0)
    val port: Int get() = socket.localPort
    private val running = AtomicBoolean(true)
    private val open = Collections.synchronizedSet(HashSet<Socket>())

    val locates = AtomicLong()
    val roots = AtomicLong()
    val pongs = AtomicLong()
    val uploaded = AtomicLong()
    val queries: MutableList<Pair<String, Map<String, String>>> = Collections.synchronizedList(ArrayList())

    @Volatile
    var locateStatus = 200

    init {
        thread(isDaemon = true) {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    break
                }
                open += client
                thread(isDaemon = true) {
                    try {
                        serve(client)
                    } catch (_: IOException) {
                    } finally {
                        open -= client
                        runCatching { client.close() }
                    }
                }
            }
        }
    }

    fun close() {
        running.set(false)
        runCatching { socket.close() }
        open.toList().forEach { runCatching { it.close() } }
    }

    private fun serve(client: Socket) {
        val input = BufferedInputStream(client.getInputStream())
        val output = client.getOutputStream()
        while (true) {
            val line = line(input) ?: return
            val target = line.split(' ').getOrNull(1) ?: return
            val headers = HashMap<String, String>()
            while (true) {
                val header = line(input) ?: return
                if (header.isEmpty()) break
                headers[header.substringBefore(':').trim().lowercase()] = header.substringAfter(':').trim()
            }
            val path = target.substringBefore('?')
            val query = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
            }
            queries += path to query
            when (path) {
                "/v2/nearest/msak/throughput1" -> {
                    locates.incrementAndGet()
                    if (locateStatus != 200) {
                        reply(output, locateStatus, """{"error":{"type":"client","title":"Too many requests","status":$locateStatus}}""")
                        continue
                    }
                    val base = "ws://127.0.0.1:$port"
                    reply(
                        output, 200,
                        """{"results":[{"machine":"mlab1-tst01.example.org","hostname":"127.0.0.1","location":{"city":"Testville","country":"ZZ"},
                        "urls":{"wss:///throughput/v1/download":"$base/throughput/v1/download?access_token=T0K3N",
                        "wss:///throughput/v1/upload":"$base/throughput/v1/upload?access_token=T0K3N"}}]}""",
                    )
                }
                MsakProtocol.DOWNLOAD_PATH, MsakProtocol.UPLOAD_PATH -> {
                    upgrade(output, headers["sec-websocket-key"]!!)
                    val duration = query["duration"]?.toLongOrNull() ?: 5_000
                    if (path == MsakProtocol.DOWNLOAD_PATH) download(input, output, duration) else upload(input, output, duration)
                    return
                }
                else -> {
                    if (path == "/") roots.incrementAndGet()
                    reply(output, 404, "404 page not found")
                }
            }
        }
    }

    private fun reply(output: OutputStream, status: Int, body: String) {
        val bytes = body.toByteArray()
        output.write("HTTP/1.1 $status X\r\nContent-Type: text/plain\r\nContent-Length: ${bytes.size}\r\n\r\n".toByteArray())
        output.write(bytes)
        output.flush()
    }

    private fun upgrade(output: OutputStream, key: String) {
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        output.write(
            ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n" +
                "Sec-WebSocket-Protocol: ${MsakProtocol.SUBPROTOCOL}\r\n\r\n").toByteArray(),
        )
        output.flush()
    }

    private fun download(input: InputStream, output: OutputStream, duration: Long) {
        val end = System.nanoTime() + duration * 1_000_000
        // The client answers a ping; read its frames apart.
        thread(isDaemon = true) {
            try {
                while (true) {
                    val (opcode, _) = frame(input) { }
                    if (opcode == 0xA) pongs.incrementAndGet()
                    if (opcode == 0x8) break
                }
            } catch (_: IOException) {
            }
        }
        val lock = Any()
        synchronized(lock) { writeFrame(output, 0x9, "hi".toByteArray()) }
        val data = ByteArray(64 * 1024)
        var sent = 0L
        var counted = System.nanoTime()
        while (System.nanoTime() < end) {
            writeFrame(output, 0x2, data)
            sent += data.size
            if (System.nanoTime() - counted > 100_000_000) {
                counted = System.nanoTime()
                writeFrame(output, 0x1, """{"Application":{"BytesSent":$sent},"TCPInfo":{"MinRTT":1000,"RTT":2000}}""".toByteArray())
            }
        }
        writeFrame(output, 0x8, byteArrayOf(0x03, 0xE8.toByte()))
    }

    private fun upload(input: InputStream, output: OutputStream, duration: Long) {
        val end = System.nanoTime() + duration * 1_000_000
        val received = AtomicLong()
        val done = AtomicBoolean(false)
        thread(isDaemon = true) {
            try {
                while (!done.get()) {
                    val (opcode, _) = frame(input) { bytes ->
                        received.addAndGet(bytes)
                        uploaded.addAndGet(bytes)
                    }
                    if (opcode == 0x8) break
                }
            } catch (_: IOException) {
            } finally {
                done.set(true)
            }
        }
        try {
            while (System.nanoTime() < end && !done.get()) {
                Thread.sleep(100)
                writeFrame(output, 0x1, """{"Application":{"BytesReceived":${received.get()}},"ElapsedTime":1}""".toByteArray())
            }
            writeFrame(output, 0x8, byteArrayOf(0x03, 0xE8.toByte()))
        } finally {
            done.set(true)
        }
    }

    /** Reads one client frame (masked), passing binary payload sizes to [onData]; returns its opcode and length. */
    private fun frame(input: InputStream, onData: (Long) -> Unit): Pair<Int, Long> {
        val first = read(input)
        val second = read(input)
        if (second and 0x80 == 0) throw IOException("an unmasked client frame")
        var length = (second and 0x7F).toLong()
        if (length == 126L) length = ((read(input) shl 8) or read(input)).toLong()
        else if (length == 127L) {
            length = 0
            repeat(8) { length = (length shl 8) or read(input).toLong() }
        }
        repeat(4) { read(input) }
        val buffer = ByteArray(64 * 1024)
        var left = length
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) throw EOFException()
            left -= n
        }
        val opcode = first and 0x0F
        if (opcode == 0x2 || opcode == 0x0) onData(length)
        return opcode to length
    }

    private fun writeFrame(output: OutputStream, opcode: Int, payload: ByteArray) = synchronized(output) {
        val head = java.io.ByteArrayOutputStream()
        head.write(0x80 or opcode)
        when {
            payload.size < 126 -> head.write(payload.size)
            payload.size < 65_536 -> {
                head.write(126)
                head.write(payload.size shr 8)
                head.write(payload.size and 0xFF)
            }
            else -> {
                head.write(127)
                for (shift in 56 downTo 0 step 8) head.write(((payload.size.toLong() shr shift) and 0xFF).toInt())
            }
        }
        output.write(head.toByteArray())
        output.write(payload)
        output.flush()
    }

    private fun read(input: InputStream): Int {
        val value = input.read()
        if (value < 0) throw EOFException()
        return value
    }

    private fun line(input: InputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0) return if (bytes.size() == 0) null else bytes.toString()
            if (value == '\n'.code) break
            if (value != '\r'.code) bytes.write(value)
        }
        return bytes.toString()
    }
}
