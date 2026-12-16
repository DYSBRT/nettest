package com.efira.app.modem.log

/**
 * Rebuilds an IMS SIP message from the parts that say nothing of who and where: the method or status, its place in the
 * dialog, phone and network capabilities, a call's media. Headers not named here stay out. Users, hosts, addresses and
 * numbers become "anonymous"; a dialog's Call-ID becomes a per-log number.
 */
internal object SipMask {
    private const val NOBODY = "<sip:anonymous@anonymous.invalid>"

    fun masked(text: String, mask: IdMask): String? {
        val message = text.replace("\r\n", "\n")
        val head = message.substringBefore("\n\n").split("\n")
        val body = message.substringAfter("\n\n", "")
        val first = first(head.firstOrNull()?.trim() ?: return null) ?: return null
        val lines = arrayListOf(first)
        var type: String? = null
        for (line in unfolded(head.drop(1))) {
            val name = line.substringBefore(':').trim()
            val value = line.substringAfter(':', "").trim()
            if (name.equals("Content-Type", true) || name.equals("c", true)) type = value.substringBefore(';').trim().lowercase()
            header(name.lowercase(), value, mask)?.let { lines += it }
        }
        val content = type?.let { body(it, body) }
        if (content != null) lines += "Content-Type: $type"
        lines += "Content-Length: ${content?.length ?: 0}"
        return lines.joinToString("\r\n") + "\r\n\r\n" + content.orEmpty()
    }

    /** The header lines, with folded continuation lines joined. */
    private fun unfolded(lines: List<String>): List<String> {
        val out = ArrayList<String>()
        for (line in lines) if (line.isNotEmpty() && line[0].isWhitespace() && out.isNotEmpty()) out[out.lastIndex] += " " + line.trim() else out += line
        return out
    }

    private val REQUEST = Regex("([A-Z]{3,12}) (\\S+) SIP/2\\.0")
    private val RESPONSE = Regex("SIP/2\\.0 (\\d{3}).*")

    private fun first(line: String): String? {
        REQUEST.matchEntire(line)?.let { match ->
            val uri = match.groupValues[2].lowercase()
            val target = when {
                uri.startsWith("urn:service:sos") -> "urn:service:sos"
                "conf" in uri && "factory" in uri -> "sip:conf-factory@anonymous.invalid"
                else -> "sip:anonymous@anonymous.invalid"
            }
            return "${match.groupValues[1]} $target SIP/2.0"
        }
        val status = RESPONSE.matchEntire(line)?.groupValues?.get(1)?.toInt() ?: return null
        // The standard reason phrase: networks may put more into theirs.
        return "SIP/2.0 $status ${REASONS[status] ?: "Status"}"
    }

    private fun header(name: String, value: String, mask: IdMask): String? = when (name) {
        "call-id", "i" -> "Call-ID: call${mask.dialog(value)}@anonymous.invalid"
        "cseq" -> Regex("(\\d{1,9})\\s+([A-Z]{3,12})").matchEntire(value)?.let { "CSeq: ${mask.sequence(it.groupValues[1])} ${it.groupValues[2]}" }
        // A tag in To marks an established dialog.
        "from", "f" -> "From: $NOBODY" + if (";tag=" in value) ";tag=a" else ""
        "to", "t" -> "To: $NOBODY" + if (";tag=" in value) ";tag=b" else ""
        "p-asserted-identity" -> "P-Asserted-Identity: $NOBODY"
        "history-info" -> "History-Info: $NOBODY"
        "diversion" -> "Diversion: $NOBODY"
        "contact", "m" -> "Contact: $NOBODY" + (Regex("(?i);\\s*expires=(\\d{1,6})").find(value)?.let { ";expires=${it.groupValues[1]}" } ?: "")
        "expires" -> value.toIntOrNull()?.let { "Expires: $it" }
        "max-forwards" -> value.toIntOrNull()?.takeIf { it in 0..255 }?.let { "Max-Forwards: $it" }
        "p-access-network-info" -> ACCESS.find(value)?.let { "P-Access-Network-Info: ${it.value}" }
        "event", "o" -> word(value)?.let { "Event: $it" }
        "subscription-state" -> word(value)?.let { "Subscription-State: $it" }
        "allow" -> words(value, METHOD)?.let { "Allow: $it" }
        "supported", "k" -> words(value, OPTION)?.let { "Supported: $it" }
        "require" -> words(value, OPTION)?.let { "Require: $it" }
        "proxy-require" -> words(value, OPTION)?.let { "Proxy-Require: $it" }
        "accept" -> words(value, MEDIA)?.let { "Accept: $it" }
        "privacy" -> words(value, OPTION)?.let { "Privacy: $it" }
        "security-client" -> "Security-Client: ${security(value)}"
        "security-server" -> "Security-Server: ${security(value)}"
        "security-verify" -> "Security-Verify: ${security(value)}"
        "reason" -> reason(value)?.let { "Reason: $it" }
        "session-expires", "x" -> value.substringBefore(';').trim().toIntOrNull()?.let { "Session-Expires: $it" }
        "min-se" -> value.substringBefore(';').trim().toIntOrNull()?.let { "Min-SE: $it" }
        "rseq" -> value.toIntOrNull()?.let { "RSeq: ${mask.sequence(it.toString())}" }
        else -> null
    }

    /** The access technology only; not the cell identity that follows it. */
    private val ACCESS = Regex("(?i)^(3GPP-(?:NR|E-UTRAN|UTRAN|GERAN)[A-Z-]{0,8}|IEEE-802\\.11[a-z]{0,2})(?![A-Za-z0-9])")
    private val METHOD = Regex("[A-Z]{3,12}")
    private val OPTION = Regex("[a-z0-9][a-z0-9-]{1,20}")
    private val MEDIA = Regex("[a-z]{3,12}/[a-z0-9.+-]{2,40}")

    private fun word(value: String): String? = value.substringBefore(';').trim().takeIf { Regex("[a-z-]{2,30}").matches(it.lowercase()) }

    private fun words(value: String, allowed: Regex): String? =
        value.split(',').map { it.trim() }.filter { allowed.matches(it) && !DIGITS.containsMatchIn(it) }.joinToString(", ").ifEmpty { null }

    /** Security mechanisms with their algorithms; not SPIs or ports. */
    private fun security(value: String): String = value.split(',').joinToString(", ") { mechanism ->
        val parts = mechanism.split(';').map { it.trim() }
        val kept = parts.drop(1).filter { Regex("(?i)(q=[01](\\.\\d{1,3})?|(alg|ealg|prot|mod)=[a-z0-9-]{2,24})").matches(it) }
        (listOf(parts.first().takeIf { Regex("(?i)ipsec-3gpp|tls|digest|ipsec-ike").matches(it) } ?: "other") + kept).joinToString(";")
    }

    /** Why a call ended: the cause, and its text if it holds no digits or host names. */
    private fun reason(value: String): String? {
        val protocol = Regex("(?i)^(Q\\.850|SIP|RELEASE_CAUSE|preemption|emergency|user|Q850)").find(value)?.value ?: return null
        val cause = Regex("(?i);\\s*cause=(\\d{1,3})").find(value)?.groupValues?.get(1)
        val text = Regex("(?i);\\s*text=\"([^\"]*)\"").find(value)?.groupValues?.get(1)?.takeIf { Regex("[A-Za-z ,'/-]{1,60}").matches(it) }
        return protocol + (cause?.let { ";cause=$it" } ?: "") + (text?.let { ";text=\"$it\"" } ?: "")
    }

    // ── Bodies ────────────────────────────────────────────────────────────

    private fun body(type: String, body: String): String? = when {
        body.isBlank() -> null
        type == "application/sdp" -> sdp(body)
        // SMS: direction and message type only, none of its content.
        type == "application/vnd.3gpp.sms" -> relay(body)
        // Registration state as reported by the network.
        type == "application/reginfo+xml" -> "<reginfo>" + Regex("<registration[^>]*\\bstate=\"(init|active|terminated)\"").findAll(body).joinToString("") { "<registration state=\"${it.groupValues[1]}\"/>" } + "</reginfo>"
        type == "application/simple-message-summary" -> Regex("(?im)^Messages-Waiting:\\s*(yes|no)").find(body)?.let { "Messages-Waiting: ${it.groupValues[1].lowercase()}\r\n" }
        "ussd" in type -> if ("<ussd-string>" in body) "<ussd-data><ussd-string>removed</ussd-string></ussd-data>" else null
        else -> null
    }

    private val SDP_ATTRIBUTES = Regex(
        "a=(sendrecv|sendonly|recvonly|inactive|rtcp-mux|rtpmap:\\d{1,3} [A-Za-z0-9-]{1,20}/\\d{4,6}(/\\d)?|fmtp:\\d{1,3} [A-Za-z0-9=;:, .-]{1,160}|ptime:\\d{1,3}|maxptime:\\d{1,3}|" +
            "(curr|des|conf):qos [a-z0-9 ]{1,40}|framerate:\\d{1,3}|tcap:\\d RTP/AVPF?|pcfg:\\d t=\\d|acfg:\\d t=\\d)",
    )
    private val SDP_MEDIA = Regex("m=(audio|video|text|message) (\\d{1,5})(?:/\\d{1,2})? ([A-Z/]{3,12})((?: \\d{1,3})*)")

    private fun sdp(body: String): String {
        val lines = arrayListOf("v=0", "o=- 0 0 IN IP4 0.0.0.0", "s=-", "c=IN IP4 0.0.0.0", "t=0 0")
        for (line in body.split("\n")) {
            val text = line.trim()
            val media = SDP_MEDIA.matchEntire(text)
            when {
                media != null -> lines += "m=${media.groupValues[1]} ${if (media.groupValues[2] == "0") 0 else 9} ${media.groupValues[3]}${media.groupValues[4]}"
                Regex("b=(AS|RS|RR|TIAS):\\d{1,7}").matches(text) -> lines += text
                SDP_ATTRIBUTES.matches(text) -> lines += text
            }
        }
        return lines.joinToString("\r\n", postfix = "\r\n")
    }

    private fun relay(body: String): String {
        val type = body[0].code and 0x07
        if (type > 1) return type.toChar() + "\u0000"
        // RP-DATA: no addresses; of the TPDU only its type (the first two bits).
        val unit = body.drop(2).let { rest ->
            val first = rest.getOrNull(0)?.code ?: return@let null
            val second = rest.getOrNull(1 + first)?.code ?: return@let null
            rest.getOrNull(3 + first + second)?.code
        } ?: 0
        return "" + type.toChar() + "\u0000\u0000\u0000\u0001" + (unit and 0x03).toChar()
    }

    // ── The check ─────────────────────────────────────────────────────────

    /**
     * Adds the numbers a message names to [known], to be searched for in the rest of the copy: the phone's own (IMSI in
     * a registration, its number, IMEI) and the other party's in a call or SMS.
     */
    fun learn(text: String, known: KnownIds) {
        for (match in NUMBERS.findAll(text)) known.identity(match.groupValues[1].ifEmpty { match.groupValues[2] })
    }

    private val NUMBERS = Regex("(?i)(?:sips?:|tel:|username=\")\\+?([0-9][0-9-]{8,})|urn:gsma:imei:([0-9-]{14,})")
    private val DIGITS = Regex("\\d{5,}")
    private val ALLOWED = Regex(
        "anonymous@anonymous\\.invalid|conf-factory@anonymous\\.invalid|call\\d+@anonymous\\.invalid|rtpmap:\\d{1,3} [A-Za-z0-9-]{1,20}/\\d{4,6}|b=[A-Z]{2,4}:\\d{1,7}|expires=\\d{1,6}|Expires: \\d{1,6}|" +
            "Content-Length: \\d{1,6}|IN IP4 0\\.0\\.0\\.0|SIP/2\\.0|IEEE-802\\.11|mode-set=[\\d,]*|fmtp:\\d{1,3} [A-Za-z0-9=;:, .-]{1,160}",
    )
    private val ADDRESS = Regex("\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|\\[[0-9a-fA-F:]+\\]|(?i)(?:sip|sips|tel|urn):(?!service:sos)")

    /** What [text] still reveals: an address, or a number long enough to identify someone. */
    fun leak(text: String): String? {
        val rest = ALLOWED.replace(text.replace("sip:anonymous@", "anonymous@").replace("sip:conf-factory@", "conf-factory@"), "")
        return when {
            '@' in rest -> "an address in SIP"
            ADDRESS.containsMatchIn(rest) -> "an address in SIP"
            DIGITS.containsMatchIn(rest) -> "a number in SIP"
            else -> null
        }
    }

    private val REASONS = mapOf(
        100 to "Trying", 180 to "Ringing", 181 to "Call Is Being Forwarded", 182 to "Queued", 183 to "Session Progress", 199 to "Early Dialog Terminated", 200 to "OK", 202 to "Accepted",
        300 to "Multiple Choices", 301 to "Moved Permanently", 302 to "Moved Temporarily", 305 to "Use Proxy", 380 to "Alternative Service", 400 to "Bad Request", 401 to "Unauthorized",
        402 to "Payment Required", 403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed", 406 to "Not Acceptable", 407 to "Proxy Authentication Required",
        408 to "Request Timeout", 410 to "Gone", 412 to "Conditional Request Failed", 413 to "Request Entity Too Large", 415 to "Unsupported Media Type", 416 to "Unsupported URI Scheme",
        420 to "Bad Extension", 421 to "Extension Required", 422 to "Session Interval Too Small", 423 to "Interval Too Brief", 433 to "Anonymity Disallowed", 480 to "Temporarily Unavailable",
        481 to "Call/Transaction Does Not Exist", 482 to "Loop Detected", 483 to "Too Many Hops", 484 to "Address Incomplete", 485 to "Ambiguous", 486 to "Busy Here", 487 to "Request Terminated",
        488 to "Not Acceptable Here", 489 to "Bad Event", 491 to "Request Pending", 493 to "Undecipherable", 494 to "Security Agreement Required", 500 to "Server Internal Error",
        501 to "Not Implemented", 502 to "Bad Gateway", 503 to "Service Unavailable", 504 to "Server Time-out", 505 to "Version Not Supported", 513 to "Message Too Large",
        580 to "Precondition Failure", 600 to "Busy Everywhere", 603 to "Decline", 604 to "Does Not Exist Anywhere", 606 to "Not Acceptable",
    )
}
