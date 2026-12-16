package com.efira.app.core

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import com.efira.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class GithubReleaseInfo(
    val tag: String,
    val url: String,
    val notes: String,
)

object NetTestExtras {
    const val GITHUB_REPO_URL = "https://github.com/DYSBRT/nettest"
    const val GITHUB_RELEASES_URL = "https://github.com/DYSBRT/nettest/releases/latest"
    const val AUTHOR_QQ = "3148784692"

    /**
     * One-shot check against GitHub Releases API on startup.
     * Returns [GithubReleaseInfo] if a newer release tag is published, otherwise null.
     */
    suspend fun checkGithubLatestRelease(): GithubReleaseInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL("https://api.github.com/repos/DYSBRT/nettest/releases/latest").openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "NetTest/${BuildConfig.VERSION_NAME}")
            }
            try {
                if (conn.responseCode != 200) return@runCatching null
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val tag = json.optString("tag_name", "").trim()
                val htmlUrl = json.optString("html_url", GITHUB_RELEASES_URL).ifBlank { GITHUB_RELEASES_URL }
                val notes = json.optString("body", "").trim()
                if (tag.isNotEmpty() && isNewerVersion(remoteTag = tag, localVersion = BuildConfig.VERSION_NAME)) {
                    GithubReleaseInfo(tag = tag, url = htmlUrl, notes = notes)
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun isNewerVersion(remoteTag: String, localVersion: String): Boolean {
        val rParts = parseVersionNumbers(remoteTag)
        val lParts = parseVersionNumbers(localVersion)
        if (rParts.isEmpty() || lParts.isEmpty()) return false
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    private fun parseVersionNumbers(raw: String): List<Int> {
        val clean = raw.trim().removePrefix("v").removePrefix("V")
        val match = Regex("""^\d+(?:\.\d+)*""").find(clean)?.value ?: return emptyList()
        return match.split('.').mapNotNull { it.toIntOrNull() }
    }

    fun openUrl(context: Context, url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            Toast.makeText(context, "无法打开浏览器：$url", Toast.LENGTH_SHORT).show()
        }
    }

    fun openAuthorQq(context: Context) {
        val uris = listOf(
            "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=$AUTHOR_QQ&card_type=person&source=qrcode",
            "mqqwpa://im/chat?chat_type=wpa&uin=$AUTHOR_QQ",
        )
        for (u in uris) {
            val ok = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(u)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return
        }
        // QQ not installed: copy to clipboard cleanly.
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("QQ", AUTHOR_QQ))
        Toast.makeText(context, "未检测到 QQ，已复制 QQ 号：$AUTHOR_QQ", Toast.LENGTH_SHORT).show()
    }

    /**
     * Strictly on-demand diagnostic log collection (zero background overhead).
     * Writes a single snapshot file under cacheDir/debug/ and opens the system share sheet.
     */
    suspend fun exportDiagnosticLog(context: Context) {
        val outFile = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "debug").apply { mkdirs() }
            // Keep at most 3 recent exported log snapshots so cache stays clean.
            dir.listFiles { f -> f.name.startsWith("nettest_log_") && f.name.endsWith(".txt") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(2)
                ?.forEach { it.delete() }

            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "nettest_log_$ts.txt")
            val sb = StringBuilder(65536)
            sb.appendLine("=== 网络测试 (NetTest) 诊断日志 ===")
            sb.appendLine("Time: $ts")
            sb.appendLine("Version: ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
            sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            sb.appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            sb.appendLine("ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
            sb.appendLine()

            val extraFiles = listOf(
                "crash_log" to File(context.filesDir, "crash_log"),
                "efira-diagd.err" to File(context.cacheDir, "efira-diagd.err"),
                "efira-qmid.err" to File(context.cacheDir, "efira-qmid.err"),
            )
            for ((label, f) in extraFiles) {
                if (f.isFile && f.length() > 0L) {
                    sb.appendLine("--- $label (${f.length()} bytes) ---")
                    runCatching {
                        val text = f.readText()
                        sb.appendLine(if (text.length > 24000) text.takeLast(24000) else text)
                    }
                    sb.appendLine()
                }
            }

            sb.appendLine("--- logcat (last 1500 lines) ---")
            runCatching {
                val proc = ProcessBuilder("logcat", "-d", "-t", "1500", "-v", "time")
                    .redirectErrorStream(true)
                    .start()
                val logText = proc.inputStream.bufferedReader().use { it.readText() }
                proc.waitFor()
                sb.appendLine(logText)
            }.onFailure { e ->
                sb.appendLine("logcat failed: ${e.message}")
            }

            file.writeText(sb.toString())
            file
        }

        withContext(Dispatchers.Main) {
            runCatching {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", outFile)
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "网络测试诊断日志 (${outFile.name})")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(share, "导出软件日志").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }.onFailure {
                Toast.makeText(context, "导出失败：${it.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
