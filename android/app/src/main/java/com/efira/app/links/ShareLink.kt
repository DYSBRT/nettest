package com.efira.app.links

import android.net.Uri
import com.efira.app.BuildConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/**
 * Uploads a settings file or scripts to efira.app and returns a link (efira.app/settings/<id>,
 * efira.app/scripts/<id>). The link opens a web page and, on a phone with Efira, the app itself (an App Link,
 * web/.well-known/assetlinks.json), which fetches the file and asks before changing anything. The server keeps it
 * permanently and returns the same link for the same content.
 */
object ShareLink {
    private const val UPLOAD = "https://efira.app/api/shares"
    private const val SITE = "https://efira.app/"
    private val AGENT = "Efira/${BuildConfig.VERSION_NAME} (Android)"
    private val ID = Regex("[A-Za-z0-9]{10}")

    enum class Kind(val path: String) { SETTINGS("settings"), SCRIPTS("scripts") }

    /** An efira.app link to a settings file or scripts. */
    class Target(val kind: Kind, val id: String) {
        val json: String get() = "$SITE${kind.path}/$id.json"
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    /** The server rejected the upload or has nothing under the link; [message] is the server's text. */
    class Refused(message: String) : IOException(message)

    /** Parses [uri] as such a link (https, efira.app, /settings/<id> or /scripts/<id>); null for anything else. */
    fun target(uri: Uri?): Target? {
        uri ?: return null
        if (uri.scheme != "https" || (uri.host != "efira.app" && uri.host != "www.efira.app")) return null
        val segments = uri.pathSegments
        if (segments.size != 2 || !ID.matches(segments[1])) return null
        val kind = Kind.entries.firstOrNull { it.path == segments[0] } ?: return null
        return Target(kind, segments[1])
    }

    /** Uploads [json] (a settings file or scripts, as the app writes them) gzipped and returns the link. Blocking. */
    fun upload(json: String): String {
        val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(json.toByteArray()) } }.toByteArray()
        val request = Request.Builder().url(UPLOAD)
            .post(packed.toRequestBody("application/json".toMediaType()))
            .header("User-Agent", AGENT)
            .header("Content-Encoding", "gzip")
            // Required by the server: a page on another site cannot send a custom header without a CORS preflight.
            .header("X-Efira-Shares", "1")
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body.string()
            val said = runCatching { JSONObject(text) }.getOrNull()
            if (!response.isSuccessful) {
                throw Refused(
                    when (response.code) {
                        429 -> "efira.app accepts only a few links a minute; try again later"
                        503 -> "efira.app is not taking links just now"
                        else -> "efira.app: ${said?.optString("error")?.ifEmpty { null } ?: "HTTP ${response.code}"}"
                    },
                )
            }
            val link = said?.optString("url").orEmpty()
            if (target(Uri.parse(link)) == null) throw Refused("efira.app: no link in the answer")
            return link
        }
    }

    /** Downloads the file behind [target], as it was shared. Blocking. */
    fun fetch(target: Target): String {
        val request = Request.Builder().url(target.json).header("User-Agent", AGENT).build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) throw Refused("efira.app has nothing under this link")
            if (!response.isSuccessful) throw Refused("efira.app: HTTP ${response.code}")
            return response.body.string()
        }
    }
}
