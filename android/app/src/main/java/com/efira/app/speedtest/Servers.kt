package com.efira.app.speedtest

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * How a server is measured. Built-in kinds are plain HTTP: a download is a GET whose body is counted, an upload a POST
 * of random bytes, a ping a small request on an open connection. A [SpeedProvider] adds its own kind ([provider]),
 * measured by its [Protocol].
 */
class ServerKind internal constructor(
    val key: String,
    val uploads: Boolean = true,
    /** The provider whose servers these are; null for the built-in kinds. */
    internal val provider: SpeedProvider? = null,
) {
    override fun toString() = key

    companion object {
        /** speed.cloudflare.com, or a server with the same API: `__down?bytes=N`, `__up`. */
        val CLOUDFLARE = ServerKind("cloudflare")

        /** A LibreSpeed backend: `garbage.php?ckSize=<MiB>`, `empty.php`. */
        val LIBRESPEED = ServerKind("librespeed")

        /** An OpenSpeedTest server: the file `downloading`, POST to `upload`. */
        val OPENSPEEDTEST = ServerKind("openspeedtest")

        /** A file of any size, fetched repeatedly; download only. */
        val FILE = ServerKind("file", uploads = false)

        private val builtIn = listOf(CLOUDFLARE, LIBRESPEED, OPENSPEEDTEST, FILE)

        /** The built-in kinds and those of the registered providers ([SpeedProviders]). */
        val entries: List<ServerKind> get() = builtIn + SpeedProviders.all.map { it.kind }

        fun ofKey(key: String?): ServerKind? = entries.firstOrNull { it.key == key }
    }
}

/** [base] ends with a slash, except for a [ServerKind.FILE]. */
class SpeedServer(val id: String, val name: String, val kind: ServerKind, val base: HttpUrl, val location: String? = null) {
    val builtIn: Boolean get() = id == CLOUDFLARE_ID || listed

    /** Picked from a list (a provider's or librespeed.org's) rather than typed in, so it has a location. */
    val listed: Boolean get() = kind.provider != null || id.startsWith(LIBRESPEED_PREFIX)

    /** The typed address, shortened: host and path without the scheme. */
    val address: String get() = base.toString().removePrefix("https://").removePrefix("http://").removeSuffix("/")

    fun download(bytes: Long): HttpUrl = when (kind) {
        ServerKind.CLOUDFLARE -> base.resolve("__down")!!.newBuilder().addQueryParameter("bytes", bytes.toString()).build()
        // LibreSpeed sends ckSize chunks of 1 MiB; its own page asks for 100.
        ServerKind.LIBRESPEED -> base.resolve("garbage.php")!!.newBuilder()
            .addQueryParameter("r", random())
            .addQueryParameter("ckSize", (bytes / MIB).coerceIn(1, 1024).toString())
            .build()
        ServerKind.OPENSPEEDTEST -> base.resolve("downloading")!!.newBuilder().addQueryParameter("r", random()).build()
        // A file as is (provider kinds use their own protocol, never HTTP).
        else -> base
    }

    fun upload(): HttpUrl? = when (kind) {
        ServerKind.CLOUDFLARE -> base.resolve("__up")
        ServerKind.LIBRESPEED -> base.resolve("empty.php")!!.newBuilder().addQueryParameter("r", random()).build()
        ServerKind.OPENSPEEDTEST -> base.resolve("upload")
        // A file: download only.
        else -> null
    }

    /** A request answered at once with (almost) nothing; its response time is the ping. */
    fun ping(): Request = when (kind) {
        ServerKind.CLOUDFLARE -> Request.Builder().url(download(0)).build()
        ServerKind.LIBRESPEED -> Request.Builder().url(base.resolve("empty.php")!!.newBuilder().addQueryParameter("r", random()).build()).build()
        ServerKind.OPENSPEEDTEST -> Request.Builder().url(base.resolve("upload")!!).head().build()
        else -> Request.Builder().url(base).head().build()
    }

    fun toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("kind", kind.key)
        put("base", base.toString())
        location?.let { put("location", it) }
    }

    companion object {
        const val CLOUDFLARE_ID = "cloudflare"

        /** Id prefix of librespeed.org list servers ([LibreSpeedDirectory]), followed by the list's own number. */
        const val LIBRESPEED_PREFIX = "librespeed:"
        const val MIB = 1024L * 1024

        val CLOUDFLARE = SpeedServer(CLOUDFLARE_ID, "Cloudflare", ServerKind.CLOUDFLARE, "https://speed.cloudflare.com/".toHttpUrlOrNull()!!)

        fun fromJson(json: JsonObject): SpeedServer? {
            val id = json["id"]?.jsonPrimitive?.content ?: return null
            val kind = ServerKind.ofKey(json["kind"]?.jsonPrimitive?.content) ?: return null
            val base = json["base"]?.jsonPrimitive?.content?.toHttpUrlOrNull() ?: return null
            return SpeedServer(id, json["name"]?.jsonPrimitive?.content ?: base.host, kind, base, json["location"]?.jsonPrimitive?.content)
        }

        private fun random() = (Math.random() * 1e9).toLong().toString()
    }
}

/** Why an address was rejected as a server. */
class ProbeFailure(val reason: Reason, val detail: String? = null) : Exception(detail ?: reason.name) {
    enum class Reason { BAD_ADDRESS, CLEARTEXT, UNREACHABLE, UNKNOWN }
}

/**
 * Detects the kind of a typed address: tries Cloudflare, LibreSpeed (at the address and under `backend/`),
 * OpenSpeedTest and a plain file in turn, and takes the first that returns bytes.
 */
object ServerProbe {
    suspend fun probe(input: String, name: String, client: OkHttpClient, cleartextAllowed: (host: String) -> Boolean): SpeedServer = withContext(Dispatchers.IO) {
        val text = input.trim()
        if (text.isEmpty()) throw ProbeFailure(ProbeFailure.Reason.BAD_ADDRESS)
        val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: throw ProbeFailure(ProbeFailure.Reason.BAD_ADDRESS)
        if (!url.isHttps && !cleartextAllowed(url.host)) throw ProbeFailure(ProbeFailure.Reason.CLEARTEXT)
        val quick = client.newBuilder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
        val label = name.trim().ifEmpty { url.host }
        val id = "s" + System.currentTimeMillis().toString(36)
        val folder = folderOf(url)
        var reached = false
        var lastError: String? = null

        /** True if the URL returns 200 with a binary body (not a web page) of at least [least] bytes. */
        fun bytes(target: HttpUrl, least: Long): Boolean = try {
            quick.newCall(Request.Builder().url(target).build()).execute().use { response ->
                reached = true
                val type = response.header("Content-Type").orEmpty()
                if (!response.isSuccessful || type.startsWith("text/html")) return@use false
                val stream = response.body.byteStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (total < least) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                }
                total >= least
            }
        } catch (e: IOException) {
            lastError = e.message ?: e.javaClass.simpleName
            false
        }

        if (url.host == "speed.cloudflare.com") return@withContext SpeedServer(id, label, ServerKind.CLOUDFLARE, SpeedServer.CLOUDFLARE.base)
        val probeCf = SpeedServer(id, label, ServerKind.CLOUDFLARE, folder)
        if (bytes(probeCf.download(1024), 1024)) return@withContext probeCf
        for (candidate in listOf(folder, folder.resolve("backend/")!!)) {
            val server = SpeedServer(id, label, ServerKind.LIBRESPEED, candidate)
            if (bytes(server.download(SpeedServer.MIB), 64 * 1024)) return@withContext server
        }
        val ost = SpeedServer(id, label, ServerKind.OPENSPEEDTEST, folder)
        if (bytes(ost.download(0), 64 * 1024)) return@withContext ost
        // The address as typed (a file has no trailing slash). Any size: a small file is fetched repeatedly
        // (zero-rated hosts such as pass.telekom.de only have files of a few kilobytes).
        if (bytes(url, 1)) return@withContext SpeedServer(id, label, ServerKind.FILE, url)
        throw if (reached) ProbeFailure(ProbeFailure.Reason.UNKNOWN) else ProbeFailure(ProbeFailure.Reason.UNREACHABLE, lastError)
    }

    /** The address as a folder (trailing slash), so the kinds' paths resolve under it. */
    private fun folderOf(url: HttpUrl): HttpUrl {
        val path = url.encodedPath
        val cleaned = url.newBuilder().query(null).fragment(null)
        return if (path.endsWith("/")) cleaned.build() else cleaned.encodedPath("$path/").build()
    }
}
