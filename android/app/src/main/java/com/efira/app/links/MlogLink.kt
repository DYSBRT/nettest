package com.efira.app.links

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.efira.app.BuildConfig
import com.efira.app.R
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Uploads a modem log to efira.app behind a password. The server parses it with the app's own code (rejecting logs it
 * cannot read), stores it encrypted with the password for a period from [KEEP_HOURS], and never stores the password.
 * efira.app/viewer/<id> asks for the password, then shows the log and offers it for download. Once expired it no longer
 * opens, and open pages lose it. Links made here are stored with their keys so they can be deleted ([delete]). The
 * viewer hands a log back to the app as efira://mlog/… with a page token ([incoming]), used to download it ([fetch]).
 */
object MlogLink {
    private const val SITE = "https://efira.app"
    private val AGENT = "Efira/${BuildConfig.VERSION_NAME} (Android)"
    private val ID = Regex("[A-Za-z0-9]{10}")
    private val TOKEN = Regex("[A-Za-z0-9_-]{20,64}")

    /** Largest log efira.app accepts. */
    const val MOST_BYTES = 64L shl 20

    /** Allowed retention periods in hours: 1 h, 12 h, 1 day, 1 week, 2 weeks (the server's maximum). */
    val KEEP_HOURS = listOf(1, 12, 24, 168, 336)
    private const val KEEP_PICKED = "keep_hours"

    /** The last chosen retention period; 1 day by default and for a stored value outside [KEEP_HOURS]. */
    fun keepHours(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEEP_PICKED, 24).takeIf { it in KEEP_HOURS } ?: 24

    fun setKeepHours(context: Context, hours: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEEP_PICKED, hours).apply()
    }

    private const val PREFS = "mlog_link"

    /** A link as the server returned it; [key] deletes it. */
    class Link(val id: String, val url: String, val key: String, val expires: Long, val name: String)

    /**
     * A link's address: efira.app/viewer/<id>. The server still returns the old efira.app/mlog/<id>, the only form
     * older app builds accept (nginx redirects it); links stored by older builds have it too.
     */
    private fun address(id: String): String = "$SITE/viewer/$id"

    /** efira.app rejected the upload or download; [message] is the server's text. */
    class Refused(message: String) : IOException(message)

    /** A log handed over by the viewer page: its token and the log's name there. */
    class Incoming(val token: String, val name: String)

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        // The server parses the log before answering: a few seconds for hours of log.
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.MINUTES)
        .build()

    /** A suggested password: 12 characters without look-alikes (no 0/o, 1/l), in groups of four. */
    fun suggestedPassword(): String {
        val letters = "abcdefghjkmnpqrstuvwxyz23456789"
        val random = SecureRandom()
        return (0 until 3).joinToString("-") { (0 until 4).map { letters[random.nextInt(letters.length)] }.joinToString("") }
    }

    /** The server's password rule: 4 to 128 characters, no control characters. */
    fun passwordOk(password: String): Boolean =
        password.codePointCount(0, password.length) in 4..128 && password.none { it.isISOControl() }

    /**
     * Uploads the log at [uri] ([size] bytes) under [password] as [name] for [keepHours], reporting [progress] 0…1.
     * Blocking. The link is stored in [links]. Raw modem diagnostics are stripped first (in a copy in the cache): the
     * site does not show them, and they could push the log over the size limit.
     */
    fun upload(context: Context, uri: Uri, size: Long, name: String, password: String, keepHours: Int, progress: (Float) -> Unit): Link {
        val stripped = runCatching { withoutDiag(context, uri) }.getOrNull()
        try {
            return send(context, stripped?.let(Uri::fromFile) ?: uri, stripped?.length() ?: size, name, password, keepHours, progress)
        } finally {
            stripped?.delete()
        }
    }

    /** A copy of [uri]'s log without raw diagnostics, in the cache; null if it has none. */
    private fun withoutDiag(context: Context, uri: Uri): File? {
        val resolver = context.contentResolver
        val has = (resolver.openFileDescriptor(uri, "r") ?: return null).use { fd ->
            java.io.FileInputStream(fd.fileDescriptor).channel.use { com.efira.app.modem.log.LogFormat.open(it).diag.isNotEmpty() }
        }
        if (!has) return null
        val out = File(context.cacheDir, "mlog-link/upload.mlog").apply { parentFile?.mkdirs() }
        (resolver.openFileDescriptor(uri, "r") ?: return null).use { fd ->
            java.io.FileInputStream(fd.fileDescriptor).channel.use { channel ->
                out.outputStream().use { com.efira.app.modem.log.LogFormat.withoutDiag(channel, it) }
            }
        }
        return out
    }

    private fun send(context: Context, uri: Uri, size: Long, name: String, password: String, keepHours: Int, progress: (Float) -> Unit): Link {
        if (size > MOST_BYTES) throw Refused(context.getString(R.string.mlog_link_refused_size))
        val resolver = context.contentResolver
        val body = object : RequestBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = size
            override fun writeTo(sink: BufferedSink) {
                (resolver.openInputStream(uri) ?: throw IOException(context.getString(R.string.mlog_link_unreadable))).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var sent = 0L
                    while (sent < size) {
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), size - sent).toInt())
                        if (read < 0) throw IOException(context.getString(R.string.mlog_link_shorter))
                        sink.write(buffer, 0, read)
                        sent += read
                        progress(sent.toFloat() / size)
                    }
                }
            }
        }
        val request = Request.Builder().url("$SITE/api/mlog")
            .post(body)
            .header("User-Agent", AGENT)
            // Required by the server: a page on another site cannot send a custom header without a CORS preflight.
            .header("X-Efira-Mlog", "1")
            .header("X-Efira-Password", URLEncoder.encode(password, "UTF-8"))
            .header("X-Efira-Name", URLEncoder.encode(name, "UTF-8"))
            // Whole hours, 1 to 336; older servers keep every log 30 days regardless.
            .header("X-Efira-Keep", keepHours.toString())
            .build()
        http.newCall(request).execute().use { response ->
            val said = runCatching { JSONObject(response.body.string()) }.getOrNull()
            if (!response.isSuccessful) throw refused(context, response.code, said)
            val id = said?.optString("id").orEmpty()
            val url = said?.optString("url").orEmpty()
            val key = said?.optString("key").orEmpty()
            if (!ID.matches(id) || (url != "$SITE/mlog/$id" && url != address(id)) || key.isEmpty()) throw Refused(context.getString(R.string.efira_link_no_link))
            val link = Link(id, address(id), key, said?.optLong("expires") ?: 0L, name)
            remember(context, link)
            return link
        }
    }

    /** Deletes [link] from efira.app (it returns "not found" afterwards) and from [links]. Blocking. */
    fun delete(context: Context, link: Link) {
        val request = Request.Builder().url("$SITE/api/mlog/${link.id}/delete")
            .post(ByteArray(0).toRequestBody(null))
            .header("User-Agent", AGENT)
            .header("X-Efira-Mlog", "1")
            .header("X-Efira-Key", link.key)
            .build()
        http.newCall(request).execute().use { response ->
            // Already gone (expired): nothing to delete.
            if (!response.isSuccessful && response.code != 404) throw refused(context, response.code, runCatching { JSONObject(response.body.string()) }.getOrNull())
        }
        forget(context, link.id)
    }

    /** Parses a hand-over from efira.app/viewer: efira://mlog/<id or view> with the page token; else null. */
    fun incoming(intent: Intent?): Incoming? {
        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return null
        if (uri.scheme != "efira" || uri.host != "mlog") return null
        val token = intent.getStringExtra("efira_token")?.takeIf { TOKEN.matches(it) } ?: return null
        val name = intent.getStringExtra("efira_name")?.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "")?.trim()?.take(80)
        return Incoming(token, name?.ifEmpty { null } ?: "efira.app log")
    }

    /** Downloads the log [incoming] names into [folder] as <name>.mlog. Blocking. */
    fun fetch(context: Context, incoming: Incoming, folder: File): File {
        val request = Request.Builder().url("$SITE/api/mlog/file").header("User-Agent", AGENT).header("X-Efira-Token", incoming.token).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw refused(context, response.code, runCatching { JSONObject(response.body.string()) }.getOrNull())
            val length = response.body.contentLength()
            if (length > MOST_BYTES) throw Refused(context.getString(R.string.mlog_link_refused_big))
            folder.mkdirs()
            val file = File(folder, incoming.name + ".mlog")
            file.outputStream().use { out ->
                response.body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var got = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        got += read
                        if (got > MOST_BYTES) throw Refused(context.getString(R.string.mlog_link_refused_big))
                        out.write(buffer, 0, read)
                    }
                }
            }
            return file
        }
    }

    private fun refused(context: Context, code: Int, said: JSONObject?): Refused {
        val error = said?.optString("error")?.ifEmpty { null }
        return Refused(
            when (code) {
                401, 410 -> context.getString(R.string.mlog_link_refused_closed)
                413 -> context.getString(R.string.mlog_link_refused_size)
                415 -> context.getString(R.string.mlog_link_refused_not_log)
                422 -> context.getString(R.string.mlog_link_refused_unread) + (error?.let { " ($it)" } ?: "")
                429 -> context.getString(R.string.mlog_link_refused_often)
                503 -> context.getString(R.string.mlog_link_refused_busy)
                else -> context.getString(R.string.efira_link_refused, error ?: "HTTP $code")
            },
        )
    }

    // ── Links made here, with their keys ─────────────────────────────────

    private const val FILE = "mlog_links.json"

    /** Links made from this phone and not deleted, newest first; expired ones are skipped. */
    fun links(context: Context): List<Link> = synchronized(this) {
        val now = System.currentTimeMillis()
        read(context).filter { it.expires == 0L || it.expires > now }
    }

    private fun remember(context: Context, link: Link) = synchronized(this) {
        write(context, listOf(link) + read(context).filter { it.id != link.id })
    }

    private fun forget(context: Context, id: String) = synchronized(this) {
        write(context, read(context).filter { it.id != id })
    }

    private fun read(context: Context): List<Link> {
        val file = File(context.filesDir, FILE)
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                Link(o.getString("id"), address(o.getString("id")), o.getString("key"), o.optLong("expires"), o.optString("name"))
            }
        }.getOrDefault(emptyList())
    }

    private fun write(context: Context, links: List<Link>) {
        val array = JSONArray()
        for (link in links) {
            array.put(JSONObject().put("id", link.id).put("url", link.url).put("key", link.key).put("expires", link.expires).put("name", link.name))
        }
        val file = File(context.filesDir, FILE)
        val temp = File(context.filesDir, "$FILE.tmp")
        temp.writeText(array.toString())
        if (!temp.renameTo(file)) {
            file.writeText(array.toString())
            temp.delete()
        }
    }
}
