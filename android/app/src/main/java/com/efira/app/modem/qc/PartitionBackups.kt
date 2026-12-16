package com.efira.app.modem.qc

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One backup zip of the modem's partitions: name, size, time and location. */
class PartitionBackup(val name: String, val size: Long, val modified: Long, val uri: Uri?, val file: File?)

/**
 * Read-only backups of the modem's own partitions (root): one zip each with the images, manifest.json (sizes and
 * SHA-256) and README.txt on restoring by hand, under `backups` in the log folder ([folder], else the app's own
 * modem_logs). Qualcomm: modemst1 and modemst2 (the two live EFS copies), fsg (the golden copy) and fsc, everything
 * the modem keeps including IMEI and calibration; 25 MB raw, ~7.5 MB zipped on an X52 (encrypted, only empty
 * space compresses). Shannon (Pixel): efs (NV files, IMEI, calibration), efs_backup, modem_userdata and persist, f2fs
 * file systems the phone keeps mounted; 320 MB raw, ~2.5 MB zipped on an Exynos 5400.
 */
class PartitionBackups(private val context: Context, private val folder: () -> Uri?) {
    private val resolver get() = context.contentResolver
    private val own: File get() = File(File(context.getExternalFilesDir(null) ?: context.filesDir, "modem_logs"), BACKUPS)

    /** Partitions to back up; missing ones are skipped (not every phone has fsc). */
    private fun partitions(shannon: Boolean) = if (shannon) listOf("efs", "efs_backup", "modem_userdata", "persist") else listOf("modemst1", "modemst2", "fsg", "fsc")

    fun list(): List<PartitionBackup> {
        val tree = folder()
        val found = if (tree != null) {
            val dir = backupsDirectory(tree, create = false) ?: return emptyList()
            children(tree, DocumentsContract.getDocumentId(dir)).filter { it.name.endsWith(".zip") }
                .map { PartitionBackup(it.name, it.size, it.modified, it.uri, null) }
        } else {
            own.listFiles { file -> file.name.endsWith(".zip") }.orEmpty().map { PartitionBackup(it.name, it.length(), it.lastModified(), null, it) }
        }
        return found.sortedByDescending { it.modified }
    }

    /**
     * Reads the partitions (root) of a Qualcomm or, if [shannon], a Shannon modem and writes the zip. [progress] gets
     * the partition being read. Blocks for a few seconds.
     */
    fun take(shannon: Boolean = false, progress: (String) -> Unit): PartitionBackup {
        val work = File(context.cacheDir, "partition_backup").apply { deleteRecursively(); mkdirs() }
        val uid = Process.myUid()
        val read = ArrayList<JSONObject>()
        try {
            // Shannon partitions are mounted file systems: flush pending writes first.
            if (shannon) RootShell.run("sync", 30_000)
            for (name in partitions(shannon)) {
                progress(name)
                // Copy the raw image to the app's cache; report the partition size and the copy's hash (a mounted
                // partition may change between two reads).
                val script = "f=\$(ls /dev/block/by-name/$name /dev/block/bootdevice/by-name/$name 2>/dev/null | head -1); [ -n \"\$f\" ] || exit 3; " +
                    "r=\$(readlink -f \$f); dd if=\$r of='${work.absolutePath}/$name.img' bs=1048576 2>/dev/null && chown $uid:$uid '${work.absolutePath}/$name.img' && " +
                    "echo \"\$(blockdev --getsize64 \$r) \$(sha256sum '${work.absolutePath}/$name.img' | cut -d' ' -f1) \$r\""
                val result = RootShell.run(script, 60_000) ?: throw IOException("root did not answer")
                if (result.code == 3) continue
                val parts = result.out.trim().split(" ")
                val image = File(work, "$name.img")
                if (result.code != 0 || parts.size < 3 || !image.isFile) throw IOException("$name could not be read")
                read += JSONObject().put("name", name).put("size", parts[0].toLongOrNull() ?: image.length()).put("sha256", parts[1]).put("device", parts[2])
            }
            if (read.isEmpty()) throw IOException("this phone has none of the modem's partitions")
            val stamp = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
            val name = "modem_partitions_${Build.MODEL.replace(Regex("[^A-Za-z0-9]+"), "-")}_$stamp.zip"
            val manifest = JSONObject()
                .put("made", System.currentTimeMillis())
                .put("maker", Build.MANUFACTURER).put("model", Build.MODEL).put("device", Build.DEVICE)
                .put("fingerprint", Build.FINGERPRINT)
                .put("baseband", RootShell.run("getprop gsm.version.baseband")?.out?.trim().orEmpty())
                .put("modem", if (shannon) "shannon" else "qualcomm")
                .put("partitions", JSONArray(read))
            val (out, result) = open(name)
            out.use { stream ->
                ZipOutputStream(stream.buffered()).use { zip ->
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write(manifest.toString(2).toByteArray())
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("README.txt"))
                    zip.write(readme(read.map { it.getString("name") }, shannon).toByteArray())
                    zip.closeEntry()
                    for (part in read) {
                        val image = File(work, part.getString("name") + ".img")
                        zip.putNextEntry(ZipEntry(image.name))
                        image.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            return result()
        } finally {
            work.deleteRecursively()
        }
    }

    fun delete(backup: PartitionBackup) {
        backup.uri?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
        backup.file?.delete()
    }

    /** A URI other apps can read the backup through (for sharing). */
    fun shareUri(backup: PartitionBackup): Uri = backup.uri ?: FileProvider.getUriForFile(context, context.packageName + ".files", backup.file!!)

    /** Opens the zip under the picked folder's `backups` (else the app's own); the lambda returns what was written. */
    private fun open(name: String): Pair<OutputStream, () -> PartitionBackup> {
        val tree = folder()
        if (tree != null) {
            val dir = backupsDirectory(tree, create = true) ?: throw IOException("the folder for the logs cannot be written")
            val uri = DocumentsContract.createDocument(resolver, dir, "application/zip", name) ?: throw IOException("the folder for the logs cannot be written")
            val stream = resolver.openOutputStream(uri) ?: throw IOException("the folder for the logs cannot be written")
            return stream to { list().firstOrNull { it.name == name } ?: PartitionBackup(name, 0, System.currentTimeMillis(), uri, null) }
        }
        own.mkdirs()
        val file = File(own, name)
        return file.outputStream() to { PartitionBackup(name, file.length(), file.lastModified(), null, file) }
    }

    private fun readme(names: List<String>, shannon: Boolean): String = buildString {
        appendLine("Efira: a backup of the modem's partitions (${names.joinToString(", ")}) of this phone: ${Build.MANUFACTURER} ${Build.MODEL}.")
        appendLine("They hold all the modem keeps of itself: its file system (NV settings), the IMEI and the radio calibration.")
        if (shannon) {
            appendLine("They are f2fs file systems the phone keeps mounted (the copy was taken while they were): never write them back")
            appendLine("while Android runs. Put back ONLY on this same phone, from the bootloader (fastboot), then reboot:")
            for (name in names) appendLine("  fastboot flash $name $name.img")
        } else {
            appendLine("Put back ONLY on this same phone, with root, the phone then rebooted:")
            for (name in names) appendLine("  dd if=$name.img of=/dev/block/by-name/$name")
        }
        appendLine("Check the images against manifest.json (sha256sum) before writing them.")
    }

    private class Child(val uri: Uri, val name: String, val directory: Boolean, val size: Long, val modified: Long)

    private fun backupsDirectory(tree: Uri, create: Boolean): Uri? = runCatching {
        val treeId = DocumentsContract.getTreeDocumentId(tree)
        children(tree, treeId).firstOrNull { it.directory && it.name == BACKUPS }?.uri
            ?: if (create) DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, treeId), Document.MIME_TYPE_DIR, BACKUPS) else null
    }.getOrNull()

    private fun children(tree: Uri, parentId: String): List<Child> {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val out = ArrayList<Child>()
        runCatching {
            resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId), columns, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    out += Child(
                        DocumentsContract.buildDocumentUriUsingTree(tree, id), cursor.getString(1).orEmpty(), cursor.getString(2) == Document.MIME_TYPE_DIR,
                        if (cursor.isNull(3)) 0L else cursor.getLong(3), if (cursor.isNull(4)) 0L else cursor.getLong(4),
                    )
                }
            }
        }
        return out
    }

    private companion object {
        const val BACKUPS = "backups"
    }
}
