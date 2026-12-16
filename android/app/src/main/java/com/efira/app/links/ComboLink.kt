package com.efira.app.links

import android.content.Context
import com.efira.app.BuildConfig
import com.efira.app.R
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
 * Uploads combination lists to efira.app and returns a link. The payload is what ComboShareText.upload produces: phone
 * model and firmware, when the lists were recorded, and the combinations; nothing about the SIM or location. The
 * server keeps them permanently and returns the same link for the same lists.
 */
object ComboLink {
    private const val UPLOAD = "https://efira.app/api/combos"
    private const val LINKS = "https://efira.app/combos/"
    private val AGENT = "Efira/${BuildConfig.VERSION_NAME} (Android)"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    /** The server rejected the lists; [message] is the server's text. */
    class Refused(message: String) : IOException(message)

    /** Uploads [json] gzipped (a flagship's lists: 1.7 MB, 80 KB packed) and returns the link. Blocking. */
    fun upload(context: Context, json: String): String {
        val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(json.toByteArray()) } }.toByteArray()
        val request = Request.Builder().url(UPLOAD)
            .post(packed.toRequestBody("application/json".toMediaType()))
            .header("User-Agent", AGENT)
            .header("Content-Encoding", "gzip")
            // Required by the server: a page on another site cannot send a custom header without a CORS preflight.
            .header("X-Efira-Combos", "1")
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body.string()
            val said = runCatching { JSONObject(text) }.getOrNull()
            if (!response.isSuccessful) {
                throw Refused(
                    when (response.code) {
                        429 -> context.getString(R.string.combo_link_refused_often)
                        503 -> context.getString(R.string.combo_link_refused_busy)
                        else -> context.getString(R.string.efira_link_refused, said?.optString("error")?.ifEmpty { null } ?: "HTTP ${response.code}")
                    },
                )
            }
            val link = said?.optString("url").orEmpty()
            if (!link.startsWith(LINKS)) throw Refused(context.getString(R.string.efira_link_no_link))
            return link
        }
    }
}
