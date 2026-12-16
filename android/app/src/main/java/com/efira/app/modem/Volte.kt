package com.efira.app.modem

import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message

/**
 * One direction of a call's RTP over about a second, summed by the Shannon helper from the modem's packet items
 * (efira-sdmd, group 0x83: 3 received, 4 sent) and by the Qualcomm helper from 0x1568 logs (efira-diagd,
 * modemd/diag_ims.h). [jitterMs] is RFC 3550 interarrival jitter over the whole stream; [total] and [totalLost] count
 * since the stream (SSRC) began. MediaTek counts the stream itself ([com.efira.app.modem.mtk.MtkCall]); its bytes are
 * known only for the whole call, once it is over.
 */
data class RtpStream(
    val spanMs: Int,
    val packets: Int,
    /** Null if the modem doesn't report it. */
    val bytes: Int?,
    val lost: Int,
    val ssrc: Long,
    /** Last packet's payload size in bytes (MediaTek: call average) and RTP payload type; negative if unknown. */
    val payloadBytes: Int,
    val payloadType: Int,
    val jitterMs: Double,
    val clockHz: Int,
    /** Null if the modem doesn't count them. */
    val total: Long?,
    val totalLost: Long,
    /**
     * The modem's own counts of received packets dropped and arriving too late (Shannon LTE 0x75); null without them
     * (helper before v24, Qualcomm).
     */
    val modemDropped: Long? = null,
    val modemLate: Long? = null,
) {
    /** Payload bit rate over the window, kbit/s (speech only, without headers). */
    val kbps: Double? get() = bytes?.let { if (spanMs > 0) it * 8.0 / spanMs else 0.0 }

    /** Lost packets as a share of expected ones since the stream began, %. */
    val lossPercent: Double? get() = total?.let { it + totalLost }?.takeIf { it > 0 }?.let { 100.0 * totalLost / it }

    /** SSRC as eight hex digits; null if unknown. */
    val ssrcText: String? get() = if (ssrc == 0L) null else "%08x".format(ssrc)
}

/**
 * The call's speech codecs as the modem names them: with rate ("EVS-SWB 13.2", "EVS IO 23.85": MediaTek, Qualcomm
 * 0x1568 from helper efira-55) or without ("AMR-WB": older helpers, or before the first speech frame).
 */
data class SpeechCodecs(val down: String?, val up: String?)

/**
 * RTCP and header compression stats beside RTP (Qualcomm, helper efira-71+: 0x156A, 0x1361, 0x1362). [roundTripMs] is
 * the last round trip the modem computed from an RTCP report block during the call. [rohcDown] and [rohcUp] are
 * compressed header bytes as a share of the original over the last second, % (smaller means better compression).
 * [access] is what the modem tagged the last speech packet with (0x1568 RAT, helper efira-81+): LTE, WLAN or NR5G.
 * Null where the modem reported none.
 */
data class CallLink(val roundTripMs: Int?, val rohcDown: Double?, val rohcUp: Double?, val access: ImsVoice? = null) {
    /** Half the round trip, whole ms. */
    val latencyMs: Int? get() = roundTripMs?.let { it / 2 }

    companion object {
        /** The RAT number of 0x1568 (1 LTE, 2 WLAN, 3 NR5G) as an access, and back. */
        fun accessOf(rat: Int?): ImsVoice? = when (rat) {
            1 -> ImsVoice.LTE
            2 -> ImsVoice.WIFI
            3 -> ImsVoice.NR
            else -> null
        }

        fun ratOf(access: ImsVoice?): Int? = when (access) {
            ImsVoice.LTE -> 1
            ImsVoice.WIFI -> 2
            ImsVoice.NR -> 3
            else -> null
        }
    }
}

enum class CallState(val label: String) { CALLING("Calling"), RINGING("Ringing"), CONNECTED("Connected"), ENDED("Ended"), FAILED("Failed") }

/** A call's SIP dialog state by Call-ID: last request and response, and what its SDP offered. */
data class VolteCall(
    val callId: String,
    /** The last request of the dialog, as SIP names it ("INVITE", "BYE"), and the last response ("200 OK"). */
    val request: String?,
    val response: String?,
    val state: CallState,
    /** The SDP offered video as well as voice. */
    val video: Boolean,
    /** The payload types the SDP named, with their encodings ("AMR-WB/16000"). */
    val codecs: Map<Int, String>,
    val startedAt: Long,
    val updatedAt: Long,
    /** The access the phone last named in the dialog (P-Access-Network-Info); null before it did. */
    val access: ImsVoice? = null,
) {
    /** True while the call is up or just ended, so its RTP belongs to this SIM. */
    fun live(now: Long): Boolean = state == CallState.CALLING || state == CallState.RINGING || state == CallState.CONNECTED || now - updatedAt < LINGER_MS

    companion object {
        const val LINGER_MS = 15_000L
    }
}

/**
 * What a call runs over, from the best source there is: the modem's tag on its RTP ([rtp]: Qualcomm), the access its
 * SIP last named ([sip]), Android's IMS registration where that is over Wi-Fi or the other SIM ([registered]); else the
 * serving cell, an NR one (SA) for VoNR. LTE / NR from Android itself is not used ([ImsVoice.labelOn]).
 */
fun callTechnology(rtp: ImsVoice?, sip: ImsVoice?, registered: ImsVoice?, nr: Boolean): ImsVoice =
    rtp ?: sip ?: registered?.takeIf { it == ImsVoice.WIFI || it == ImsVoice.CROSS_SIM } ?: if (nr) ImsVoice.NR else ImsVoice.LTE

/** Minimal SIP text parsing for call tracking. */
class SipText(text: String) {
    private val lines = text.split("\r\n", "\n")
    val firstLine: String = lines.firstOrNull().orEmpty().trim()

    /** Request method ("INVITE"); null for a response. */
    val method: String? = firstLine.takeIf { !it.startsWith("SIP/") }?.substringBefore(' ')?.ifEmpty { null }

    /** Status code (200 for "SIP/2.0 200 OK"); null for a request. */
    val status: Int? = firstLine.takeIf { it.startsWith("SIP/") }?.split(' ')?.getOrNull(1)?.toIntOrNull()

    /** Status text ("200 OK"). */
    val statusText: String? = firstLine.takeIf { it.startsWith("SIP/") }?.substringAfter(' ')?.trim()

    /** First value of a header by full or compact name ("i" for Call-ID). */
    fun header(name: String, short: String? = null): String? = lines.firstOrNull { line ->
        val key = line.substringBefore(':').trim()
        key.equals(name, ignoreCase = true) || (short != null && key.equals(short, ignoreCase = true))
    }?.substringAfter(':')?.trim()

    val callId: String? = header("Call-ID", "i")

    /** The CSeq method, i.e. what a response answers. */
    val cseqMethod: String? = header("CSeq")?.split(' ')?.getOrNull(1)

    /**
     * The access network named first in P-Access-Network-Info (TS 24.229 7.2A.4): 3GPP-NR as NR, 3GPP-E-UTRAN as LTE,
     * IEEE-802.11 (any variant) as Wi-Fi; null without the header or for other accesses.
     */
    val access: ImsVoice? = header("P-Access-Network-Info")?.uppercase()?.let { info ->
        when {
            info.startsWith("3GPP-NR") -> ImsVoice.NR
            info.startsWith("3GPP-E-UTRAN") -> ImsVoice.LTE
            info.startsWith("IEEE-802.11") -> ImsVoice.WIFI
            else -> null
        }
    }

    /** SDP media and payload types, if the message carries an SDP. */
    val video: Boolean = lines.any { it.startsWith("m=video") }
    val codecs: Map<Int, String> = lines.filter { it.startsWith("a=rtpmap:") }.mapNotNull { line ->
        val rest = line.removePrefix("a=rtpmap:")
        val type = rest.substringBefore(' ').toIntOrNull() ?: return@mapNotNull null
        type to rest.substringAfter(' ').trim()
    }.toMap()

    /** Display name: the method, or the status code and text. */
    val name: String get() = method ?: statusText ?: "SIP"

    companion object {
        private val CONTENT_LENGTH = Regex("(?im)^(?:content-length|l)\\s*:\\s*(\\d+)")
        private val SMS_BODY = Regex("(?im)^(?:content-type|c)\\s*:\\s*application/vnd\\.3gpp\\.sms")

        /** Whether the headers announce an SMS body (TS 24.341 §7.3.1: an RP message, binary). */
        fun carriesSms(head: String): Boolean = SMS_BODY.containsMatchIn(head)

        /**
         * A logged SIP message as bytes, its trailing NUL padding cut. An SMS body keeps every octet of its
         * Content-Length, zeros included; its octets above 0x7F do not survive a trip through a String. A text body
         * loses trailing NULs even inside its Content-Length (some phones count the string's end in it).
         */
        fun exact(bytes: ByteArray): ByteArray {
            val blank = bodyAt(bytes)
            val head = if (blank >= 0) String(bytes, 0, blank, Charsets.ISO_8859_1) else ""
            val declared = if (carriesSms(head)) CONTENT_LENGTH.find(head)?.groupValues?.get(1)?.toIntOrNull() else null
            val kept = if (declared != null) minOf(bytes.size, blank + declared) else 0
            var end = bytes.size
            while (end > kept && bytes[end - 1].toInt() == 0) end--
            return if (end == bytes.size) bytes else bytes.copyOf(end)
        }

        /** Where the body starts (after the blank line); −1 without one. */
        fun bodyAt(bytes: ByteArray): Int {
            for (index in 0..bytes.size - 2) {
                if (bytes[index] == '\n'.code.toByte() && bytes[index + 1] == '\n'.code.toByte()) return index + 2
                if (index + 3 < bytes.size && bytes[index] == '\r'.code.toByte() && bytes[index + 1] == '\n'.code.toByte() &&
                    bytes[index + 2] == '\r'.code.toByte() && bytes[index + 3] == '\n'.code.toByte()) return index + 4
            }
            return -1
        }
    }
}

/**
 * Tracks each SIM's calls from SIP (Shannon: IMS messages, common 0x03; Qualcomm: 0x156E). Only call dialogs are
 * followed (CSeq of INVITE and what follows it); registration and subscriptions are ignored.
 */
class VolteTracker {
    private val calls = HashMap<Int, VolteCall>()

    @Synchronized
    fun of(slot: Int): VolteCall? = calls[slot]

    /** Whether the message changed a call. */
    @Synchronized
    fun on(message: L3Message): Boolean {
        if (message.layer != L3Layer.SIP) return false
        val sip = SipText(String(message.pdu, Charsets.UTF_8))
        val callId = sip.callId ?: return false
        val method = sip.method ?: sip.cseqMethod ?: return false
        if (method !in CALL_METHODS) return false
        val slot = message.sim - 1
        val before = calls[slot]?.takeIf { it.callId == callId }
        val start = before ?: VolteCall(callId, null, null, CallState.CALLING, false, emptyMap(), message.at, message.at)
        var state = start.state
        val status = sip.status
        when {
            sip.method == "BYE" || sip.method == "CANCEL" -> state = CallState.ENDED
            status != null && sip.cseqMethod == "INVITE" && state != CallState.ENDED -> when {
                status == 180 -> state = CallState.RINGING
                status in 200..299 -> state = CallState.CONNECTED
                status >= 300 && status != 401 && status != 407 && start.state != CallState.CONNECTED -> state = CallState.FAILED
            }
            sip.method == "INVITE" && before == null -> state = CallState.CALLING
        }
        calls[slot] = start.copy(
            request = sip.method ?: start.request,
            response = sip.statusText ?: start.response,
            state = state,
            video = start.video || sip.video,
            codecs = if (sip.codecs.isNotEmpty()) sip.codecs else start.codecs,
            updatedAt = message.at,
            // The phone's own messages only: a value in a message to it need not be its own access.
            access = sip.access?.takeIf { message.uplink != false } ?: start.access,
        )
        return true
    }

    private companion object {
        val CALL_METHODS = setOf("INVITE", "PRACK", "UPDATE", "ACK", "BYE", "CANCEL", "INFO")
    }
}
