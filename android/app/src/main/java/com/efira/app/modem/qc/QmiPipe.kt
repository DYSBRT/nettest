package com.efira.app.modem.qc

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Transport to the modem's QMI services. The root helper (modemd/efira-qmid.c) relays requests and returns the modem's
 * replies untouched. All message semantics live on this side: the helper only manages clients and refuses messages it
 * doesn't list, and changes among them unless the request sets `write` ([ask]).
 *
 * [exchange] sends one JSON line to the helper and returns its reply (RootHelper.request); tests plug in a fake modem.
 */
internal class QmiPipe(private val exchange: (JSONObject) -> JSONObject) {
    /**
     * The result of one request: the modem's reply, the indication after it when one was awaited, or [failure]
     * ("timeout", "send", "refused" from the helper, or the helper's error for the whole exchange).
     */
    class Answer(val bytes: ByteArray?, val indication: ByteArray?, val failure: String?) {
        /** The parsed reply; null if none came or it doesn't parse. */
        val reply: QmiReply? = bytes?.let { runCatching { QmiReply.parse(it) }.getOrNull() }

        /** The reply, if the request succeeded. */
        val done: QmiReply? get() = reply?.takeIf { it.ok }
    }

    /**
     * One of the helper's clients of a service: its number there, the requests sent when the helper opens it ([open],
     * e.g. binding to a SIM), and the resend period ([renewMs]; 0 never).
     */
    class Client(val number: Int, val open: List<QmiRequest> = emptyList(), val renewMs: Int = 0)

    /** Whether the modem has replied yet; until then, a helper that finds no service is an error. */
    @Volatile
    private var reached = false

    /**
     * Sends [requests] on a client of [service] and returns one answer each, in order. With [indicationMs], each reply
     * is followed by a wait for an indication of the same message (how the modem reports long jobs). Throws when the
     * helper can't be reached, or finds no such service before the modem has ever replied.
     */
    fun ask(
        service: Int,
        requests: List<QmiRequest>,
        client: Client = SHARED,
        write: Boolean = false,
        waitMs: Int = 0,
        indicationMs: Int = 0,
        close: Boolean = false,
    ): List<Answer> {
        if (requests.isEmpty()) return emptyList()
        val line = body("qmi", service, client).put("send", JSONArray(requests.map { it.wire }))
        if (write) line.put("write", true)
        if (close) line.put("close", true)
        if (waitMs > 0) line.put("ms", waitMs)
        if (indicationMs > 0) line.put("ind", indicationMs)
        val said = exchange(line)
        val got = said.optJSONArray("got")
        if (!said.optBoolean("ok") || got == null) {
            val why = said.optString("error").ifEmpty { "no answer from the helper" }
            if (!reached) throw IOException(why)
            return requests.map { Answer(null, null, why) }
        }
        return requests.indices.map { index ->
            val item = got.optJSONObject(index) ?: return@map Answer(null, null, "no answer")
            val bytes = item.optString("rx").takeIf { it.isNotEmpty() }?.let { runCatching { hexToBytes(it) }.getOrNull() }
            val indication = item.optString("ind").takeIf { it.isNotEmpty() }?.let { runCatching { hexToBytes(it) }.getOrNull() }
            if (bytes != null) reached = true
            Answer(bytes, indication, if (bytes == null) item.optString("err").ifEmpty { "no answer" } else null)
        }
    }

    fun ask(service: Int, request: QmiRequest, client: Client = SHARED, write: Boolean = false, waitMs: Int = 0, close: Boolean = false): Answer =
        ask(service, listOf(request), client, write, waitMs, close = close).first()

    /** Closes a client the helper holds, e.g. one opened for a single job. */
    fun close(service: Int, client: Client = SHARED) {
        exchange(JSONObject().put("cmd", "close").put("svc", service).put("chan", client.number))
    }

    /**
     * Sends a request whose reply takes minutes (a network scan) on its own client, so the helper keeps serving others.
     * Returns the ID for [late]. Throws with the helper's error if it doesn't send it.
     */
    fun start(service: Int, request: QmiRequest, open: List<QmiRequest> = emptyList(), write: Boolean = false, waitMs: Int = 0): Int {
        val line = body("later", service, Client(0, open)).put("send", request.wire)
        line.remove("chan")
        if (write) line.put("write", true)
        if (waitMs > 0) line.put("ms", waitMs)
        val said = exchange(line)
        if (!said.optBoolean("ok")) throw IOException(said.optString("error").ifEmpty { "no answer from the helper" })
        return said.optInt("id")
    }

    /** State of a request sent with [start]. */
    class Late(
        /** "waiting"; "done" with [answer]; "timeout"; "gone" for an ID the helper no longer holds. */
        val state: String,
        val ms: Int,
        val answer: ByteArray?,
    )

    fun late(id: Int): Late {
        val said = exchange(JSONObject().put("cmd", "taken").put("id", id))
        if (!said.optBoolean("ok")) throw IOException(said.optString("error").ifEmpty { "no answer from the helper" })
        val answer = said.optString("rx").takeIf { it.isNotEmpty() }?.let { runCatching { hexToBytes(it) }.getOrNull() }
        if (answer != null) reached = true
        return Late(said.optString("state"), said.optInt("ms"), answer)
    }

    /** Abandons a request sent with [start]: its client is closed and the modem stops the job. */
    fun drop(id: Int) {
        exchange(JSONObject().put("cmd", "drop").put("id", id))
    }

    private fun body(command: String, service: Int, client: Client): JSONObject {
        val line = JSONObject().put("cmd", command).put("svc", service).put("chan", client.number)
        if (client.open.isNotEmpty()) line.put("open", JSONArray(client.open.map { it.wire }))
        if (client.renewMs > 0) line.put("renew", client.renewMs)
        return line
    }

    companion object {
        /** The client for requests not tied to a SIM. */
        val SHARED = Client(0)
    }
}
