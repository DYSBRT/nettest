package com.efira.app.speedtest

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import kotlin.concurrent.thread

class ScriptsTest {
    private val file = SpeedServer("s1", "pass", ServerKind.FILE, "https://pass.telekom.de/fonts/x.woff".toHttpUrl())

    private val script = Script(
        id = "x1",
        name = "DL + ping",
        steps = listOf(
            ScriptStep(StepKind.DOWNLOAD, server = file, seconds = 30, streams = 8, repeat = 3),
            ScriptStep(StepKind.PING, host = "8.8.8.8", count = 20, intervalMs = 500, together = true),
            ScriptStep(StepKind.WAIT, seconds = 5),
            ScriptStep(StepKind.IPERF, host = "iperf.example.com", port = 5202, seconds = 10, streams = 4, reverse = false, size = 1400),
            ScriptStep(StepKind.AIRPLANE, seconds = 3),
        ),
        repeat = 0,
        cellularOnly = false,
        limitMb = 500,
    )

    private val resolve = { host: String -> InetAddress.getAllByName(host).toList() }

    private val TelecomDayEnd = VoiceCalls.TelecomRecord.DAY - 1

    private fun parse(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun scriptsComeBackFromTheirText() {
        val back = Script.fromJson(parse(script.toJson().toString()))!!
        assertEquals(script.copy(steps = script.steps.map { it.copy(server = null) }), back.copy(steps = back.steps.map { it.copy(server = null) }))
        assertEquals(file.base, back.steps[0].server!!.base)
        assertEquals(ServerKind.FILE, back.steps[0].server!!.kind)
    }

    @Test
    fun groupsAndNewKindsComeBackFromTheirText() {
        val full = Script(
            "g1", "all",
            listOf(
                ScriptStep(StepKind.HTTP_GET, urls = listOf("https://a.example/1.bin", "https://b.example/1.bin"), seconds = 0, streams = 4, stall = 20, pause = 5),
                ScriptStep(
                    StepKind.GROUP, name = "voice + data", parallel = true, repeat = 3, pause = 10,
                    steps = listOf(
                        ScriptStep(StepKind.CALL, number = "+380441234567", setup = 25, seconds = 30, slot = 1),
                        ScriptStep(StepKind.FTP_UPLOAD, urls = listOf("ftp://u:p@h.example/up/f.bin"), seconds = 20, streams = 2),
                        ScriptStep(StepKind.GROUP, steps = listOf(ScriptStep(StepKind.ECHO, host = "echo.example", port = 7, udp = true, kbps = 500, seconds = 15, size = 1000))),
                    ),
                ),
                ScriptStep(StepKind.IPERF, host = "h", port = 5001, version = 2, udp = true, kbps = 25_000, size = 1200, seconds = 5, streams = 2, reverse = false),
                ScriptStep(StepKind.ANSWER, setup = 60, seconds = 0, together = true),
                ScriptStep(StepKind.DATA, on = true),
            ),
        )
        val back = Script.fromJson(parse(full.toJson().toString()))!!
        assertEquals(full, back)
        assertEquals(7, back.leafCount)
    }

    @Test
    fun aStepTogetherJoinsTheOneBefore() {
        val blocks = script.steps.blocks().map { block -> block.map { it.index } }
        assertEquals(listOf(listOf(0, 1), listOf(2), listOf(3), listOf(4)), blocks)
    }

    @Test
    fun pickedStepsBecomeAGroupAndComeApartAgain() {
        val steps = script.steps
        val merged = steps.grouped(setOf(1, 2), parallel = true)
        assertEquals(4, merged.size)
        assertEquals(StepKind.GROUP, merged[1].kind)
        assertTrue(merged[1].parallel)
        // The group runs as its first step did (beside the download); nothing inside is "together".
        assertTrue(merged[1].together)
        assertEquals(listOf(StepKind.PING, StepKind.WAIT), merged[1].steps.map { it.kind })
        assertFalse(merged[1].steps.any { it.together })
        assertEquals(steps, merged.ungrouped(1))
        // A list's first step never runs "together".
        assertFalse(steps.grouped(setOf(0, 1), parallel = false)[0].together)
    }

    @Test
    fun pathsReachIntoGroups() {
        val nested = script.copy(steps = script.steps.grouped(setOf(2, 3), parallel = false))
        assertEquals(StepKind.IPERF, nested.stepAt(listOf(2, 1))!!.kind)
        val changed = nested.withStep(listOf(2, 1), nested.stepAt(listOf(2, 1))!!.copy(seconds = 99))
        assertEquals(99, changed.stepAt(listOf(2, 1))!!.seconds)
        val removed = nested.withStep(listOf(2, 0), null)
        assertEquals(1, removed.level(listOf(2))!!.size)
        val added = nested.withLevel(listOf(2), nested.level(listOf(2))!! + ScriptStep.new(StepKind.PING, null))
        assertEquals(3, added.level(listOf(2))!!.size)
        assertEquals(6, added.leafCount)
        assertNull(nested.level(listOf(0)))
        assertEquals("3.2", pathLabel(listOf(2, 1)))
        assertTrue(Scripts.comparePaths(listOf(2), listOf(2, 0)) < 0)
        assertTrue(Scripts.comparePaths(listOf(2, 1), listOf(3)) < 0)
    }

    @Test
    fun pastedValuesAreKeptInRange() {
        val text = """{"name":"x","steps":[{"kind":"download","seconds":999999,"streams":500,"repeat":0},{"kind":"ping","host":"a","count":0,"intervalMs":1},{"kind":"nope"},
            {"kind":"http-get","urls":["a","b","c","d","e"],"streams":99,"stall":-4},{"kind":"call","number":"+38 (044) 123-45*#x"}]}"""
        val pasted = Script.fromJson(parse(text), id = "y")!!
        assertEquals(4, pasted.steps.size)
        assertEquals(ScriptStep.MAX_SECONDS, pasted.steps[0].seconds)
        assertEquals(SpeedOptions.AUTO_STREAMS, pasted.steps[0].streams)
        assertEquals(1, pasted.steps[0].repeat)
        assertEquals(1, pasted.steps[1].count)
        assertEquals(200, pasted.steps[1].intervalMs)
        assertEquals(ScriptStep.MAX_URLS, pasted.steps[2].urls.size)
        assertEquals(ScriptStep.MAX_SESSIONS, pasted.steps[2].streams)
        assertEquals(0, pasted.steps[2].stall)
        assertEquals("+3804412345*#", pasted.steps[3].number)
        assertEquals(1, pasted.repeat)
        assertTrue(pasted.cellularOnly)
    }

    @Test
    fun groupsTooDeepAreDropped() {
        var step = ScriptStep(StepKind.PING, host = "x")
        repeat(8) { step = ScriptStep(StepKind.GROUP, steps = listOf(step)) }
        val back = Script.fromJson(parse(Script("d", "deep", listOf(step)).toJson().toString()))!!
        var depth = 0
        var level = back.steps
        while (level.firstOrNull()?.kind == StepKind.GROUP) {
            depth++
            level = level.first().steps
        }
        assertTrue(depth <= ScriptStep.MAX_DEPTH + 1)
    }

    @Test
    fun scriptsSavedBeforeKeepTheirIperf3() {
        val old = """{"name":"o","steps":[{"kind":"iperf","host":"h","port":5201,"seconds":10,"streams":2,"reverse":true}]}"""
        val step = Script.fromJson(parse(old))!!.steps.single()
        assertEquals(3, step.version)
        assertFalse(step.udp)
        assertEquals(0, step.kbps)
        assertEquals(0, step.pause)
    }

    @Test
    fun notAScriptIsNull() {
        assertNull(Script.fromJson(parse("""{"name":"x"}""")))
    }

    @Test
    fun runsComeBackFromTheirText() {
        val run = ScriptRun(
            "DL", 1_000, 61_000, RunEnd.LIMIT, 123_456_789, 4,
            listOf(
                StepResult(listOf(0), 1, 2, StepKind.DOWNLOAD, "pass", 2_000, 30_000, bps = 2.5e8, bytes = 900_000_000),
                StepResult(listOf(1), 1, 1, StepKind.PING, "8.8.8.8", 2_000, 10_000, pingMs = 21.5, sent = 20, received = 19),
                StepResult(listOf(4), 1, 1, StepKind.AIRPLANE, null, 40_000, 9_000, backMs = 4_200, error = null),
                StepResult(listOf(2, 0), 2, 3, StepKind.CALL, "+380", 50_000, 40_000, setupMs = 3_210, alertMs = 1_500, talkMs = 30_000),
                StepResult(listOf(2, 1, 0), 2, 1, StepKind.IPERF, "h", 60_000, 5_000, bps = 1e6, jitterMs = 2.5, sent = 1000, received = 990, outOfOrder = 3),
            ),
        )
        val back = ScriptRun.fromJson(parse(run.toJson().toString()))!!
        assertEquals(run, back)
        assertEquals(5.0, back.results[1].lossPercent!!, 1e-9)
        assertEquals(1.0, back.results[4].lossPercent!!, 1e-9)
        // A run stored before groups existed: only "step".
        val old = StepResult.fromJson(parse("""{"step":3,"round":1,"repeat":1,"kind":"ping","at":1,"ms":2}"""))!!
        assertEquals(listOf(3), old.path)
    }

    @Test
    fun echoRequestsAndRepliesAreReadBack() {
        val request = IcmpPing.echo(v6 = false, seq = 300, size = 56)
        assertEquals(64, request.size)
        assertEquals(8, request[0].toInt())
        // The reply as the kernel delivers it: type 0, same sequence number.
        val reply = request.copyOf().also { it[0] = 0 }
        assertEquals(300, IcmpPing.replySeq(reply, reply.size, v6 = false))
        assertNull(IcmpPing.replySeq(request, request.size, v6 = false))
        val v6 = IcmpPing.echo(v6 = true, seq = 7, size = 0).also { it[0] = 129.toByte() }
        assertEquals(7, IcmpPing.replySeq(v6, v6.size, v6 = true))
    }

    @Test
    fun pingFiguresAreTheAnswersOnly() {
        val stats = PingStats.of("1.1.1.1", 4, listOf(10.0, 14.0, 12.0))
        assertEquals(25.0, stats.lossPercent, 1e-9)
        assertEquals(10.0, stats.minMs!!, 1e-9)
        assertEquals(12.0, stats.avgMs!!, 1e-9)
        assertEquals(3.0, stats.jitterMs!!, 1e-9)
    }

    @Test
    fun pingTrafficCountsTowardsTheDataLimit() {
        // On the wire: IP header (IPv4 20, IPv6 40) + ICMP header 8 + payload; the reply as much again.
        assertEquals(84L, IcmpPing.wireBytes(v6 = false, icmp = IcmpPing.echo(v6 = false, seq = 1, size = 56).size))
        assertEquals(104L, IcmpPing.wireBytes(v6 = true, icmp = IcmpPing.echo(v6 = true, seq = 1, size = 56).size))
        assertEquals(28L, IcmpPing.wireBytes(v6 = false, icmp = IcmpPing.echo(v6 = false, seq = 1, size = 0).size))
        // The default step (10 echoes of 56 bytes) moves 1,680 bytes: not written out as 0.0 MB.
        val small = ScriptStep.new(StepKind.PING, null)
        assertTrue(small.count * 2 * IcmpPing.wireBytes(v6 = false, icmp = 8 + small.size) < StepResult.SHOWN_BYTES)
        // The editor's largest step: 10,000 echoes of 65,000 bytes, about 1.3 GB both ways per repetition.
        val step = ScriptStep(StepKind.PING, host = "8.8.8.8", count = 1_000_000, size = 1_000_000).sane()
        assertEquals(ScriptStep.MAX_PINGS, step.count)
        assertEquals(65_000, step.size)
        val roundTrip = 2 * IcmpPing.wireBytes(v6 = false, icmp = IcmpPing.echo(v6 = false, seq = 1, size = step.size).size)
        assertEquals(1_300_560_000L, step.count * roundTrip)
        // A 5 MB limit ends the run at the 39th round trip (5,072,184 bytes); with no limit nothing does.
        val limited = Script("p1", "Ping", listOf(step), limitMb = 5)
        assertEquals(5_000_000L, limited.limitBytes)
        assertEquals(39, (1..step.count).first { limited.overLimit(it * roundTrip) })
        assertFalse(limited.overLimit(38 * roundTrip))
        assertFalse(limited.copy(limitMb = 0).overLimit(step.count * roundTrip))
    }

    @Test
    fun iperfNumbersItsStreamsAsIperf3Does() {
        assertEquals(listOf(1, 3, 4, 5), (0 until 4).map(Iperf3::streamId))
        val cookie = Iperf3.cookie()
        assertEquals(37, cookie.size)
        assertEquals(0, cookie[36].toInt())
        val server = parse("""{"streams":[{"id":1,"bytes":1000,"jitter":0.002,"errors":3,"packets":100},{"id":3,"bytes":500,"jitter":0.004,"errors":1,"packets":50}]}""")
        assertEquals(1500L, Iperf3.receivedBytes(server))
        val udp = Iperf3.udpStats(server)!!
        assertEquals(3.0, udp.jitterMs!!, 1e-9)
        assertEquals(4L, udp.lost)
        assertEquals(150L, udp.packets)
    }

    @Test
    fun iperf3UdpHelloAndCountsAreIperf3s() {
        // The server's reply as a little-endian host int: "6789"; old servers send 987654321.
        assertTrue(Iperf3.isConnectReply(byteArrayOf(0x36, 0x37, 0x38, 0x39)))
        assertTrue(Iperf3.isConnectReply(ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(987654321).array()))
        assertFalse(Iperf3.isConnectReply(byteArrayOf(1, 2, 3, 4)))
        val count = Iperf3.UdpCount()
        fun datagram(number: Int, sentMs: Long) = ByteBuffer.allocate(12).putInt((sentMs / 1000).toInt()).putInt(((sentMs % 1000) * 1000).toInt()).putInt(number).also { it.flip() }
        // 1, 2, 4, 3 (late: out of order, not lost), 5; sent 10 ms apart, each delayed 1 ms more than the previous.
        val order = listOf(1, 2, 4, 3, 5)
        for ((i, n) in order.withIndex()) count.add(datagram(n, 1_000_000L + n * 10L), (1_000_000L + n * 10L + i) * 1_000_000L)
        assertEquals(5L, count.packets)
        assertEquals(0L, count.lost)
        assertEquals(1L, count.outOfOrder)
        assertTrue(count.jitter > 0)
    }

    @Test
    fun iperf2ReportIsReadAfterTheDatagramsHead() {
        val data = ByteBuffer.allocate(16 + 40 + 20)
        data.position(16)
        data.putInt(0x80000000.toInt()).putInt(0).putInt(1_000_000).putInt(3).putInt(500_000).putInt(2).putInt(1).putInt(900).putInt(0).putInt(1_234)
        val report = Iperf2.report(data.array(), data.capacity())!!
        assertEquals(1_000_000L, report.bytes)
        assertEquals(3.5, report.seconds, 1e-9)
        assertEquals(2L, report.lost)
        assertEquals(1L, report.outOfOrder)
        assertEquals(900L, report.datagrams)
        assertEquals(1.234, report.jitterMs, 1e-9)
        assertNull(Iperf2.report(ByteArray(80), 80))
    }

    @Test
    fun preciseCallStatesAreReadFromTheRegistry() {
        val line = "    mPreciseCallState=Ringing call state: 0, Foreground call state: 4, Background call state: 0, Disconnect cause: -1, Precise disconnect cause: -1"
        val call = VoiceCalls.PreciseWatch.parse(line)!!
        assertEquals(4, call.foreground)
        assertEquals(0, call.ringing)
        assertEquals(-1, call.cause)
        assertNull(VoiceCalls.PreciseWatch.parse("    mCallState=0"))
        // Why a Telekom eSIM VoLTE call was refused (Pixel), and no reason after a clean call.
        assertEquals(
            "IMS 332 SIP_FORBIDDEN: CC_ORIG_IMSI_NOT_FOUND",
            VoiceCalls.PreciseWatch.imsReason("    mImsCallDisconnectCause=ImsReasonInfo :: {332 : CODE_SIP_FORBIDDEN, 79, CC_ORIG_IMSI_NOT_FOUND}"),
        )
        assertNull(VoiceCalls.PreciseWatch.imsReason("    mImsCallDisconnectCause=ImsReasonInfo :: {0 : CODE_UNSPECIFIED, 0, null}"))
        assertEquals("IMS 510 USER_TERMINATED", VoiceCalls.PreciseWatch.imsReason("ImsReasonInfo :: {510 : CODE_USER_TERMINATED, 0, null}"))
        assertEquals("server error", VoiceCalls.PreciseWatch.causeName(12))
        assertEquals("busy", VoiceCalls.PreciseWatch.causeName(4))
    }

    /** Telecom's record of two calls on a Pixel (numbers masked): one refused by the network, one hung up locally. */
    private val telecomDump = """
  CallTC@4/290 [17 Nov 2026 06:49:36](MO - outgoing)(User=UserHandle{0})
  	>>>Target PhoneAccount: ComponentInfo{com.android.phone/com.android.services.telephony.TelephonyConnectionService}, 24, UserHandle{0} (Telekom.de 4)
  	To address: tel:**** Presentation: Allowed
    06:49:36.152 - CREATED (com.efira.app.debug;requestedAcct:ComponentInfo{com.android.phone/com.android.services.telephony.TelephonyConnectionService}, 24, UserHandle{0}, selfMgd:false):TSI.pC(cuad)@DTc
    06:49:36.379 - SET_DIALING (dialing set explicitly):(...->CS.crCo)->CSW.hCCC(cap/cast)@E-E-DTo
    06:49:37.204 - SET_DISCONNECTED_ORIG (DisconnectCause [ Code: (ERROR) Label: (Server error. Try again later.) Description: () Reason: (SERVER_ERROR) Tone: (27)  TelephonyCause: 12/-1 ImsReasonInfo: ImsReasonInfo :: {332 : CODE_SIP_FORBIDDEN, 79, CC_ORIG_IMSI_NOT_FOUND} ]):CSW.sDc(cap)@Dcc
    06:49:37.209 - SET_DISCONNECTED (disconnected set explicitly> DisconnectCause [ Code: (ERROR) Label: (Server error. Try again later.) Description: () Reason: (SERVER_ERROR) Tone: (27)  TelephonyCause: 12/-1 ImsReasonInfo: ImsReasonInfo :: {332 : CODE_SIP_FORBIDDEN, 79, CC_ORIG_IMSI_NOT_FOUND} ]):CSW.sDc(cap)@Dcg
    06:49:37.251 - DESTROYED:CDSA.oDM->CM.mCAD->CM.cRF-N->CM.pR(cgaas)@DcY
    Timings (average for this call, milliseconds):
      outgoing_time_to_dialing: 101,00
  CallTC@5/1372 [17 Nov 2026 06:49:38](MO - outgoing)(User=UserHandle{0})
  	>>>Target PhoneAccount: ComponentInfo{com.android.phone/com.android.services.telephony.TelephonyConnectionService}, 3, UserHandle{0} (vodafone.de)
    06:49:38.627 - CREATED (com.efira.app.debug;requestedAcct:ComponentInfo{com.android.phone/com.android.services.telephony.TelephonyConnectionService}, 3, UserHandle{0}, selfMgd:false):TSI.pC(cuad)@Dhc
    06:49:38.742 - SET_DIALING (dialing set explicitly):(...->CS.crCo)->CSW.hCCC(cap/cast)@E-E-Dh4
    06:49:40.896 - SET_ACTIVE (active set explicitly):CSW.sA(cap)@Ds4
    06:49:41.160 - REQUEST_DISCONNECT (internal):ICA.dC(cgad)@Dv0
    06:49:41.671 - SET_DISCONNECTED (disconnected set explicitly> DisconnectCause [ Code: (LOCAL) Label: () Description: () Reason: (LOCAL) Tone: (27)  TelephonyCause: 3/-1 ImsReasonInfo: ImsReasonInfo :: {501 : CODE_USER_TERMINATED, 16, TERMINATED_NORMAL_CALL_CLEARING} ]):CSW.sDc(cap)@DxI
    06:49:41.728 - DESTROYED:CDSA.oDM->CM.mCAD->CM.cRF-N->CM.pR(cgaas)@DxE
    Timings (average for this call, milliseconds):
      disconnect: 511,00
  Something else
    06:50:00.000 - SET_ACTIVE (not a call's)
"""

    @Test
    fun telecomRecordsGiveTheCallsTimesAndCauses() {
        val format = java.text.SimpleDateFormat("dd MMM yyyy HH:mm:ss", java.util.Locale.US)
        fun at(text: String) = format.parse(text)!!.time
        val pkg = "com.efira.app.debug"
        val held = VoiceCalls.TelecomLog.parse(telecomDump, pkg, incoming = false, notBefore = at("17 Nov 2026 06:49:38"))!!
        assertEquals(2269L, held.ms(held.createdAt, held.activeAt!!))
        assertEquals(775L, held.ms(held.activeAt!!, held.disconnectedAt!!))
        assertEquals(VoiceCalls.HangUp.SCREEN, held.hungUpBy)
        assertEquals("LOCAL, IMS 501 USER_TERMINATED: TERMINATED_NORMAL_CALL_CLEARING", held.causeText)
        val refused = VoiceCalls.TelecomLog.parse(telecomDump.substringBefore("  CallTC@5"), pkg, incoming = false, notBefore = at("17 Nov 2026 06:49:36"))!!
        assertNull(refused.activeAt)
        assertEquals("SERVER_ERROR, IMS 332 SIP_FORBIDDEN: CC_ORIG_IMSI_NOT_FOUND", refused.causeText)
        // Before the dial, another app's, or incoming: none match.
        assertNull(VoiceCalls.TelecomLog.parse(telecomDump, pkg, incoming = false, notBefore = at("17 Nov 2026 06:50:00")))
        assertNull(VoiceCalls.TelecomLog.parse(telecomDump, "other.app", incoming = false, notBefore = 0))
        assertNull(VoiceCalls.TelecomLog.parse(telecomDump, pkg, incoming = true, notBefore = 0))
        assertEquals(1000L, held.ms(TelecomDayEnd, 999L))
    }

    @Test
    fun ftpAddressesAndUploadNames() {
        val target = FtpTarget.parse("ftp://user:p%40ss@ftp.example.com:2121/dir/f.bin")
        assertEquals("user", target.user)
        assertEquals("p@ss", target.password)
        assertEquals(2121, target.port)
        assertEquals("dir/f.bin", target.path)
        val anonymous = FtpTarget.parse("ftp://ftp.example.com/x.zip")
        assertEquals("anonymous", anonymous.user)
        assertEquals(21, anonymous.port)
        assertEquals("up/file_2.bin", UrlTransfer.numbered("up/file.bin", 2))
        assertEquals("up/file_3", UrlTransfer.numbered("up/file", 3))
        assertEquals("a.b/c_2", UrlTransfer.numbered("a.b/c", 2))
        assertEquals("a.example +1", Scripts.urlTarget(listOf("https://a.example/x", " ", "ftp://b/y")))
    }

    @Test
    fun ftpDownloadsWholeFilesAndUploadsForATime() {
        val content = ByteArray(300_000) { (it % 251).toByte() }
        FakeFtp(content).use { server ->
            val url = "ftp://tester:secret@127.0.0.1:${server.port}/files/data.bin"
            val whole = runBlocking { UrlTransfer(OkHttpClient(), SocketFactory.getDefault(), resolve, listOf(url), upload = false, seconds = 0, sessions = 2, stallSeconds = 5).run { _, _, _ -> } }
            assertEquals(2L * content.size, whole.bytes)
            assertEquals(2, whole.sessions)
            assertTrue(server.logins.get() >= 2)
            val timed = runBlocking { UrlTransfer(OkHttpClient(), SocketFactory.getDefault(), resolve, listOf(url), upload = false, seconds = 1, sessions = 1, stallSeconds = 5).run { _, _, _ -> } }
            assertTrue(timed.bytes > content.size)
            val up = runBlocking { UrlTransfer(OkHttpClient(), SocketFactory.getDefault(), resolve, listOf("ftp://127.0.0.1:${server.port}/up/u.bin"), upload = true, seconds = 1, sessions = 2, stallSeconds = 5).run { _, _, _ -> } }
            assertTrue(up.bytes > 0)
            Thread.sleep(300)
            assertTrue(server.stored.get() > 0)
            assertTrue(server.paths.contains("up/u.bin") && server.paths.contains("up/u_2.bin"))
        }
    }

    @Test
    fun httpTransfersSpreadOverTheirAddresses() {
        val content = ByteArray(200_000) { it.toByte() }
        FakeHttp(content).use { a ->
            FakeHttp(content).use { b ->
                val urls = listOf("http://127.0.0.1:${a.port}/f", "http://127.0.0.1:${b.port}/f")
                val whole = runBlocking { UrlTransfer(OkHttpClient(), SocketFactory.getDefault(), resolve, urls.take(1), upload = false, seconds = 0, sessions = 1, stallSeconds = 5).run { _, _, _ -> } }
                assertEquals(content.size.toLong(), whole.bytes)
                assertNotNull(whole.firstByteMs)
                val timed = runBlocking { UrlTransfer(OkHttpClient(), SocketFactory.getDefault(), resolve, urls, upload = false, seconds = 1, sessions = 2, stallSeconds = 5).run { _, _, _ -> } }
                assertTrue(timed.bytes > content.size)
                assertTrue(a.requests.get() > 1 && b.requests.get() > 0)
                val posted = runBlocking { UrlTransfer(OkHttpClient(), SocketFactory.getDefault(), resolve, urls.take(1), upload = true, seconds = 1, sessions = 1, stallSeconds = 5).run { _, _, _ -> } }
                assertTrue(posted.bytes > 0)
            }
        }
    }

    @Test
    fun echoComesBackOverUdpAndTcp() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { udp ->
            thread(isDaemon = true) {
                val packet = DatagramPacket(ByteArray(2048), 2048)
                runCatching { while (true) { udp.receive(packet); udp.send(DatagramPacket(packet.data, packet.length, packet.socketAddress)) } }
            }
            val result = runBlocking { EchoTest(SocketFactory.getDefault(), resolve, "127.0.0.1", udp.localPort, udp = true, bitrate = 400_000, seconds = 1, size = 500).run { _, _, _ -> } }
            assertTrue(result.sent!! > 50)
            assertEquals(result.sent, result.received)
            assertNotNull(result.rttMs)
            assertTrue(result.sentBps in 300_000.0..500_000.0)
        }
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { tcp ->
            thread(isDaemon = true) {
                runCatching {
                    tcp.accept().use { s ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val n = s.getInputStream().read(buffer)
                            if (n < 0) break
                            s.getOutputStream().write(buffer, 0, n)
                        }
                    }
                }
            }
            val result = runBlocking { EchoTest(SocketFactory.getDefault(), resolve, "127.0.0.1", tcp.localPort, udp = false, bitrate = 800_000, seconds = 1, size = 500).run { _, _, _ -> } }
            assertTrue(result.sentBytes > 50_000)
            assertEquals(result.sentBytes, result.echoBytes)
        }
    }

    /**
     * Runs against real servers when set: IPERF3_SERVER=host:port (TCP and UDP, both ways), IPERF2_SERVER=host:port
     * (TCP and UDP up), ECHO_SERVER=host:port (UDP). Short and slow (UDP at 1 Mbit/s).
     */
    @Test
    fun againstRealServers() {
        val iperf3 = System.getenv("IPERF3_SERVER")
        val iperf2 = System.getenv("IPERF2_SERVER")
        val echo = System.getenv("ECHO_SERVER")
        assumeTrue(!iperf3.isNullOrBlank() || !iperf2.isNullOrBlank() || !echo.isNullOrBlank())
        if (!iperf3.isNullOrBlank()) {
            val host = iperf3.substringBeforeLast(':')
            val port = iperf3.substringAfterLast(':', "5201").toInt()
            for (udp in listOf(false, true)) for (reverse in listOf(true, false)) {
                val result = runBlocking {
                    Iperf3(SocketFactory.getDefault(), resolve, host, port, 3, if (udp) 1 else 2, reverse, udp = udp, bitrate = if (udp) 1_000_000 else 0).run { _, _ -> }
                }
                println("iperf3 ${if (udp) "UDP" else "TCP"} ${if (reverse) "down" else "up"}: ${"%.2f".format(result.bitsPerSecond / 1e6)} Mbit/s, ${result.bytes} B, ${result.durationMs} ms, jitter ${result.jitterMs}, lost ${result.lost}/${result.packets}, ooo ${result.outOfOrder}")
                assertTrue(result.bytes > 0)
                assertTrue(result.durationMs in 2_500..4_500)
                if (udp) assertNotNull(result.packets)
            }
        }
        if (!iperf2.isNullOrBlank()) {
            val host = iperf2.substringBeforeLast(':')
            val port = iperf2.substringAfterLast(':', "5001").toInt()
            for (udp in listOf(false, true)) {
                val result = runBlocking { Iperf2(SocketFactory.getDefault(), resolve, host, port, 3, 1, udp, if (udp) 1_000_000 else 0).run { _, _ -> } }
                println("iperf2 ${if (udp) "UDP" else "TCP"} up: ${"%.2f".format(result.bitsPerSecond / 1e6)} Mbit/s, ${result.bytes} B, jitter ${result.jitterMs}, lost ${result.lost}/${result.packets}")
                assertTrue(result.bytes > 0)
            }
        }
        if (!echo.isNullOrBlank()) {
            val result = runBlocking {
                EchoTest(SocketFactory.getDefault(), resolve, echo.substringBeforeLast(':'), echo.substringAfterLast(':', "7").toInt(), udp = true, bitrate = 100_000, seconds = 3, size = 200).run { _, _, _ -> }
            }
            println("echo: sent ${result.sent}, back ${result.received}, rtt ${result.rttMs} ms, jitter ${result.jitterMs}")
            assertTrue(result.sent!! > 0)
        }
    }

    /** Minimal loopback FTP server: login, passive mode (EPSV), SIZE, RETR of one file, counted STOR. */
    private class FakeFtp(private val content: ByteArray) : Closeable {
        private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port: Int get() = server.localPort
        val logins = AtomicInteger()
        val stored = AtomicLong()
        val paths: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

        init {
            thread(isDaemon = true) {
                runCatching { while (true) { val socket = server.accept(); thread(isDaemon = true) { session(socket) } } }
            }
        }

        private fun session(socket: Socket) = runCatching {
            socket.use {
                val input = socket.getInputStream().bufferedReader()
                val output = socket.getOutputStream()
                fun say(line: String) = output.write("$line\r\n".toByteArray()).also { output.flush() }
                var data: ServerSocket? = null
                say("220-Fake FTP")
                say("220 ready")
                while (true) {
                    val line = input.readLine() ?: break
                    val verb = line.substringBefore(' ').uppercase()
                    val argument = line.substringAfter(' ', "")
                    when (verb) {
                        "USER" -> say("331 password")
                        "PASS" -> { logins.incrementAndGet(); say("230 in") }
                        "TYPE" -> say("200 binary")
                        "SIZE" -> say("213 ${content.size}")
                        "EPSV" -> {
                            data = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
                            say("229 Entering Extended Passive Mode (|||${data!!.localPort}|)")
                        }
                        "RETR" -> {
                            say("150 sending")
                            runCatching { data!!.accept().use { it.getOutputStream().write(content) } }
                            data?.close()
                            say("226 done")
                        }
                        "STOR" -> {
                            paths += argument
                            say("150 receiving")
                            runCatching {
                                data!!.accept().use { s ->
                                    val buffer = ByteArray(65536)
                                    while (true) {
                                        val n = s.getInputStream().read(buffer)
                                        if (n < 0) break
                                        stored.addAndGet(n.toLong())
                                    }
                                }
                            }
                            data?.close()
                            runCatching { say("226 stored") }
                        }
                        "QUIT" -> { say("221 bye"); break }
                        else -> say("502 no")
                    }
                }
            }
        }

        override fun close() = server.close()
    }

    /** Minimal loopback HTTP/1.1 server: GET returns the file, POST is read and answered empty. */
    private class FakeHttp(private val content: ByteArray) : Closeable {
        private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port: Int get() = server.localPort
        val requests = AtomicInteger()

        init {
            thread(isDaemon = true) {
                runCatching { while (true) { val socket = server.accept(); thread(isDaemon = true) { serve(socket) } } }
            }
        }

        private fun serve(socket: Socket) = runCatching {
            socket.use {
                val input = java.io.DataInputStream(socket.getInputStream().buffered())
                val output = socket.getOutputStream()
                while (true) {
                    val request = readLine(input) ?: break
                    requests.incrementAndGet()
                    var length = 0L
                    while (true) {
                        val header = readLine(input) ?: return@use
                        if (header.isEmpty()) break
                        if (header.lowercase().startsWith("content-length:")) length = header.substringAfter(':').trim().toLong()
                    }
                    if (request.startsWith("POST")) {
                        val buffer = ByteArray(65536)
                        var left = length
                        while (left > 0) {
                            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                            if (n < 0) return@use
                            left -= n
                        }
                        output.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    } else {
                        output.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${content.size}\r\n\r\n".toByteArray())
                        output.write(content)
                    }
                    output.flush()
                }
            }
        }

        private fun readLine(input: java.io.DataInputStream): String? {
            val line = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) return if (line.isEmpty()) null else line.toString()
                if (c == '\n'.code) return line.toString().trimEnd('\r')
                line.append(c.toChar())
            }
        }

        override fun close() = server.close()
    }
}
