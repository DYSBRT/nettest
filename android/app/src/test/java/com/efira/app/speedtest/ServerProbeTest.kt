package com.efira.app.speedtest

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * Probes a server like pass.telekom.de: a small SVG at its address, every other path redirected to an HTML start page.
 */
class ServerProbeTest {
    private lateinit var server: HttpServer
    private val client = OkHttpClient()
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { exchange ->
            val (type, body) = when (exchange.requestURI.path) {
                "/img/logo.svg" -> "image/svg+xml" to ByteArray(756) { 'a'.code.toByte() }
                else -> "text/html;charset=UTF-8" to "<html><body>Pass</body></html>".toByteArray()
            }
            exchange.responseHeaders.add("Content-Type", type)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @After
    fun stop() {
        server.stop(0)
    }

    @Test
    fun aSmallFileIsTakenAsAFile() = runBlocking {
        val found = ServerProbe.probe("$base/img/logo.svg", "", client) { true }
        assertEquals(ServerKind.FILE, found.kind)
        assertEquals("$base/img/logo.svg", found.base.toString())
    }

    @Test
    fun aWebPageIsNot() {
        val failure = assertThrows(ProbeFailure::class.java) { runBlocking { ServerProbe.probe("$base/index", "", client) { true } } }
        assertEquals(ProbeFailure.Reason.UNKNOWN, failure.reason)
    }
}
