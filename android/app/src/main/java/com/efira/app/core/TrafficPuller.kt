package com.efira.app.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight multi-threaded HTTP streaming traffic generator (Download & Upload)
 * for triggering CA / SCell activation and checking peak throughput directly from the test screen.
 */
object TrafficPuller {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _downRunning = MutableStateFlow(false)
    val downRunning: StateFlow<Boolean> = _downRunning

    private val _upRunning = MutableStateFlow(false)
    val upRunning: StateFlow<Boolean> = _upRunning

    private val _downMbps = MutableStateFlow(0.0)
    val downMbps: StateFlow<Double> = _downMbps

    private val _upMbps = MutableStateFlow(0.0)
    val upMbps: StateFlow<Double> = _upMbps

    private var downJob: Job? = null
    private var upJob: Job? = null

    fun toggleDownload(urlProvider: () -> String) {
        if (_downRunning.value) stopDownload() else startDownload(urlProvider)
    }

    fun toggleUpload(urlProvider: () -> String) {
        if (_upRunning.value) stopUpload() else startUpload(urlProvider)
    }

    fun startDownload(urlProvider: () -> String) {
        stopDownload()
        val targetUrl = urlProvider().trim().ifEmpty { "https://speed.cloudflare.com/__down?bytes=200000000" }
        _downRunning.value = true
        _downMbps.value = 0.0
        val bytes = AtomicLong(0L)
        downJob = scope.launch {
            val workers = List(4) {
                launch {
                    val buf = ByteArray(64 * 1024)
                    while (isActive) {
                        var conn: HttpURLConnection? = null
                        try {
                            conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                                requestMethod = "GET"
                                connectTimeout = 6000
                                readTimeout = 8000
                                setRequestProperty("Cache-Control", "no-cache")
                                setRequestProperty("User-Agent", "NetTest/1.0")
                            }
                            conn.inputStream.use { inp ->
                                while (isActive) {
                                    val n = inp.read(buf)
                                    if (n <= 0) break
                                    bytes.addAndGet(n.toLong())
                                }
                            }
                        } catch (_: Throwable) {
                            if (isActive) delay(600)
                        } finally {
                            runCatching { conn?.disconnect() }
                        }
                    }
                }
            }
            var prev = 0L
            var prevTs = System.currentTimeMillis()
            while (isActive) {
                delay(500)
                val now = System.currentTimeMillis()
                val cur = bytes.get()
                val dt = (now - prevTs).coerceAtLeast(1L)
                _downMbps.value = ((cur - prev) * 8.0) / (dt * 1000.0)
                prev = cur
                prevTs = now
            }
            workers.forEach { it.cancel() }
        }
    }

    fun stopDownload() {
        downJob?.cancel()
        downJob = null
        _downRunning.value = false
        _downMbps.value = 0.0
    }

    fun startUpload(urlProvider: () -> String) {
        stopUpload()
        val targetUrl = urlProvider().trim().ifEmpty { "https://speed.cloudflare.com/__up" }
        _upRunning.value = true
        _upMbps.value = 0.0
        val bytes = AtomicLong(0L)
        upJob = scope.launch {
            val chunk = ByteArray(64 * 1024) { 0x5A }
            val workers = List(3) {
                launch {
                    while (isActive) {
                        var conn: HttpURLConnection? = null
                        try {
                            val chunkBytes = 16 * 1024 * 1024 // 16 MB per POST loop
                            conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                                requestMethod = "POST"
                                doOutput = true
                                connectTimeout = 6000
                                readTimeout = 8000
                                setFixedLengthStreamingMode(chunkBytes)
                                setRequestProperty("Content-Type", "application/octet-stream")
                                setRequestProperty("User-Agent", "NetTest/1.0")
                            }
                            val os: OutputStream = conn.outputStream
                            var sent = 0
                            while (isActive && sent < chunkBytes) {
                                val toWrite = minOf(chunk.size, chunkBytes - sent)
                                os.write(chunk, 0, toWrite)
                                sent += toWrite
                                bytes.addAndGet(toWrite.toLong())
                            }
                            os.flush()
                            runCatching { conn.responseCode }
                        } catch (_: Throwable) {
                            if (isActive) delay(600)
                        } finally {
                            runCatching { conn?.disconnect() }
                        }
                    }
                }
            }
            var prev = 0L
            var prevTs = System.currentTimeMillis()
            while (isActive) {
                delay(500)
                val now = System.currentTimeMillis()
                val cur = bytes.get()
                val dt = (now - prevTs).coerceAtLeast(1L)
                _upMbps.value = ((cur - prev) * 8.0) / (dt * 1000.0)
                prev = cur
                prevTs = now
            }
            workers.forEach { it.cancel() }
        }
    }

    fun stopUpload() {
        upJob?.cancel()
        upJob = null
        _upRunning.value = false
        _upMbps.value = 0.0
    }

    fun stopAll() {
        stopDownload()
        stopUpload()
    }
}
