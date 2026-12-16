package com.efira.app.speedtest

import android.content.Context
import android.net.Network
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileDescriptor
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** Ping results: sent and received counts, round trips (ms), jitter, and bytes on the wire. */
class PingStats(
    val address: String,
    val sent: Int,
    val received: Int,
    val minMs: Double?,
    val avgMs: Double?,
    val maxMs: Double?,
    /** Mean difference between consecutive round trips. */
    val jitterMs: Double?,
    /** Requests sent and replies read, each with its IP and ICMP headers ([IcmpPing.wireBytes]). */
    val bytes: Long = 0,
) {
    val lossPercent: Double get() = if (sent == 0) 0.0 else (sent - received) * 100.0 / sent

    companion object {
        fun of(address: String, sent: Int, rtts: List<Double>, bytes: Long = 0): PingStats = PingStats(
            address, sent, rtts.size,
            rtts.minOrNull(), rtts.takeIf { it.isNotEmpty() }?.average(), rtts.maxOrNull(),
            rtts.zipWithNext { a, b -> abs(b - a) }.takeIf { it.isNotEmpty() }?.average(),
            bytes,
        )
    }
}

/**
 * ICMP echo over Linux ping sockets (SOCK_DGRAM, open to every app without root) on the tested network. One request at
 * a time, each [Request.intervalMs] after the previous one was sent (at once if that one took longer). The kernel fills
 * in identifier and checksum and delivers only this socket's replies.
 */
object IcmpPing {
    class Request(val host: String, val count: Int, val intervalMs: Long, val size: Int, val timeoutMs: Int)

    /**
     * [onReply]: sequence number and round trip in ms (null: no reply in time). [moved] also counts every request sent and
     * reply read ([wireBytes]; a script's data limit). An address Android closes to the app fails at once
     * ([LocalNetwork]), as does a request Android refuses (EPERM): neither is loss.
     */
    suspend fun run(context: Context, network: Network?, request: Request, moved: AtomicLong? = null, onReply: (seq: Int, ms: Double?) -> Unit): PingStats = withContext(Dispatchers.IO) {
        val address = resolve(context, network, request.host)
        val v6 = address is Inet6Address
        val fd = try {
            Os.socket(if (v6) OsConstants.AF_INET6 else OsConstants.AF_INET, OsConstants.SOCK_DGRAM, if (v6) OsConstants.IPPROTO_ICMPV6 else OsConstants.IPPROTO_ICMP)
        } catch (e: ErrnoException) {
            throw IOException("ping socket: ${e.message}")
        }
        val rtts = ArrayList<Double>()
        var sent = 0
        var bytes = 0L
        val tally: (Int) -> Unit = { icmp ->
            val wire = wireBytes(v6, icmp)
            bytes += wire
            moved?.addAndGet(wire)
        }
        try {
            network?.bindSocket(fd)
            val buffer = ByteArray(request.size + 64)
            for (seq in 1..request.count) {
                ensureActive()
                val packet = echo(v6, seq, request.size)
                val started = System.nanoTime()
                try {
                    tally(Os.sendto(fd, packet, 0, packet.size, 0, address, 0))
                    sent++
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EPERM) throw IOException(if (LocalNetwork.allowed(context)) "Android does not let the app send (EPERM)" else LocalNetwork.BLOCKED)
                    // No route at the moment (the network dropped briefly): counted as lost.
                    sent++
                    onReply(seq, null)
                    pause(request.intervalMs, started)
                    continue
                }
                val ms = answer(fd, buffer, v6, seq, started, request.timeoutMs, tally)
                if (ms != null) rtts += ms
                onReply(seq, ms)
                if (seq < request.count) pause(request.intervalMs, started)
            }
        } finally {
            runCatching { Os.close(fd) }
        }
        PingStats.of(address.hostAddress ?: request.host, sent, rtts, bytes)
    }

    private suspend fun pause(intervalMs: Long, started: Long) {
        val left = intervalMs - (System.nanoTime() - started) / 1_000_000
        if (left > 0) delay(left)
    }

    /** The host's address on the tested network open to the app: IPv4 if it has one (as ping does), else IPv6. */
    private fun resolve(context: Context, network: Network?, host: String): InetAddress {
        val all = try {
            network?.getAllByName(host)?.toList() ?: InetAddress.getAllByName(host).toList()
        } catch (e: Exception) {
            throw IOException("cannot resolve $host")
        }
        if (all.isEmpty()) throw IOException("cannot resolve $host")
        val open = LocalNetwork.open(context, network, all)
        return open.firstOrNull { it is Inet4Address } ?: open.first()
    }

    /** An echo request: type, code 0, checksum and identifier left 0 for the kernel, sequence number, [size] bytes. */
    internal fun echo(v6: Boolean, seq: Int, size: Int): ByteArray {
        val packet = ByteArray(8 + size)
        packet[0] = (if (v6) ECHO_REQUEST_V6 else ECHO_REQUEST_V4).toByte()
        packet[6] = (seq shr 8).toByte()
        packet[7] = seq.toByte()
        for (i in 8 until packet.size) packet[i] = (i and 0xFF).toByte()
        return packet
    }

    /**
     * Bytes an ICMP message of [icmp] bytes (header and payload) takes on the wire: plus the IPv4 header (20 bytes, no
     * options) or the IPv6 header (40). Headers of the IP fragments of a message over the MTU are left out: under 4 % at
     * the largest payload.
     */
    internal fun wireBytes(v6: Boolean, icmp: Int): Long = (if (v6) IPV6_HEADER else IPV4_HEADER) + icmp.toLong()

    /** The reply's sequence number, or null if [packet] is not an echo reply. */
    internal fun replySeq(packet: ByteArray, length: Int, v6: Boolean): Int? {
        if (length < 8) return null
        val type = packet[0].toInt() and 0xFF
        if (type != (if (v6) ECHO_REPLY_V6 else ECHO_REPLY_V4)) return null
        return ((packet[6].toInt() and 0xFF) shl 8) or (packet[7].toInt() and 0xFF)
    }

    /**
     * Waits for the reply to [seq], skipping late replies to older ones: the round trip, or null after [timeoutMs]. Every
     * datagram read goes to [read] (its length). Polls at most [POLL_SLICE_MS] at a time: cancelling (a stop, a script's
     * data limit) ends the wait within that, not at the timeout.
     */
    private suspend fun answer(fd: FileDescriptor, buffer: ByteArray, v6: Boolean, seq: Int, started: Long, timeoutMs: Int, read: (Int) -> Unit): Double? {
        val context = currentCoroutineContext()
        val until = started + timeoutMs * 1_000_000L
        while (true) {
            context.ensureActive()
            val left = ((until - System.nanoTime()) / 1_000_000).toInt()
            if (left <= 0) return null
            val poll = StructPollfd().apply {
                this.fd = fd
                events = OsConstants.POLLIN.toShort()
            }
            val ready = try {
                Os.poll(arrayOf(poll), minOf(left, POLL_SLICE_MS))
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EINTR) continue
                throw IOException("poll: ${e.message}")
            }
            if (ready <= 0) continue
            val length = try {
                Os.recvfrom(fd, buffer, 0, buffer.size, 0, null)
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) continue
                throw IOException("recv: ${e.message}")
            }
            read(length)
            if (replySeq(buffer, length, v6) == (seq and 0xFFFF)) return (System.nanoTime() - started) / 1e6
        }
    }

    private const val IPV4_HEADER = 20
    private const val IPV6_HEADER = 40
    private const val POLL_SLICE_MS = 100
    private const val ECHO_REQUEST_V4 = 8
    private const val ECHO_REPLY_V4 = 0
    private const val ECHO_REQUEST_V6 = 128
    private const val ECHO_REPLY_V6 = 129
}
