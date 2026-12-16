package com.efira.app.modem.qc

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** An EFS file in a snapshot: type (15 is an NV item), size, and content (null if not read). */
class EfsFileCopy(val path: String, val type: Int, val size: Int, val content: ByteArray?)

/** A snapshot stored on the phone: when it was taken, and the file count. */
data class EfsSnapshotInfo(val file: File, val at: Long, val files: Int)

/** One difference between two snapshots. */
class EfsChange(val path: String, val kind: Kind, val before: EfsFileCopy?, val after: EfsFileCopy?) {
    enum class Kind { ADDED, REMOVED, CHANGED }

    /** A file the modem changes by itself (GNSS data, search memory, policy state, etc.), not a setting. */
    val routine: Boolean get() = ROUTINE.any { path.startsWith(it) }

    /**
     * Whether the snapshot's version can be restored: a setting (an NV item under /nv/item_files/, not RF calibration
     * under rfnv) whose old content the snapshot holds, or which did not exist then (it is deleted).
     */
    val restorable: Boolean
        get() = !routine && path.startsWith("/nv/item_files/") && !path.startsWith("/nv/item_files/rfnv") &&
            // The diagnostics helper writes items of up to 512 bytes.
            (kind == Kind.ADDED || (before?.content?.size ?: Int.MAX_VALUE) <= 512)

    private companion object {
        private val ROUTINE = listOf(
            "/GNSS/", "/SUPL/", "/cgps/", "/nv/reg_files/", "/sd/", "/policyman/persisted_items/", "/.efs/",
            "/mmgsdi/", "/data/", "/apn_throttle/", "/pdn_limit_throttle/", "/rpm/", "/mdb/",
        )
    }
}

/**
 * Read-only snapshots of the modem's file system (root, Qualcomm): every EFS file, gzipped in [dir], to see later what
 * changed after the app's own writes, another app's, a carrier config (MBN) or a firmware update. Keeps up to [KEEP],
 * dropping the oldest.
 */
class EfsSnapshots(private val dir: File) {
    /** Source for a snapshot: directory listings and file contents (null if missing). */
    interface Reader {
        fun list(path: String): List<EfsEntry>
        fun read(path: String): ByteArray?

        /** Reads a listed entry; modems that return item files only whole need its known size. */
        fun read(path: String, listed: EfsEntry): ByteArray? = read(path)
    }

    fun list(): List<EfsSnapshotInfo> = dir.listFiles { file -> file.name.endsWith(SUFFIX) }.orEmpty()
        .mapNotNull { file -> runCatching { header(file) }.getOrNull() }
        .sortedByDescending { it.at }

    /** Reads and stores the whole EFS; [progress] gets files read so far. Blocks for about a minute. */
    fun take(reader: Reader, progress: (Int) -> Unit): EfsSnapshotInfo {
        val files = ArrayList<EfsFileCopy>()
        fun walk(path: String, depth: Int) {
            if (depth > MAX_DEPTH) return
            val entries = runCatching { reader.list(path) }.getOrElse { return }
            for (entry in entries) {
                if (entry.name == "." || entry.name == "..") continue
                val full = (if (path.endsWith("/")) path else "$path/") + entry.name
                if (entry.directory) {
                    walk(full, depth + 1)
                } else {
                    val content = if (entry.size <= MAX_READ) runCatching { reader.read(full, entry) }.getOrNull() else null
                    files += EfsFileCopy(full, entry.type, entry.size, content)
                    progress(files.size)
                }
            }
        }
        walk("/", 0)
        val at = System.currentTimeMillis()
        dir.mkdirs()
        val file = File(dir, "$at$SUFFIX")
        val part = File(dir, file.name + ".part")
        DataOutputStream(GZIPOutputStream(part.outputStream().buffered())).use { out ->
            out.writeUTF(MAGIC)
            out.writeLong(at)
            out.writeInt(files.size)
            for (copy in files) {
                out.writeUTF(copy.path)
                out.writeInt(copy.type)
                out.writeInt(copy.size)
                val content = copy.content
                out.writeInt(content?.size ?: -1)
                if (content != null) out.write(content)
            }
        }
        if (!part.renameTo(file)) part.delete()
        list().drop(KEEP).forEach { it.file.delete() }
        return EfsSnapshotInfo(file, at, files.size)
    }

    fun load(info: EfsSnapshotInfo): Map<String, EfsFileCopy> =
        DataInputStream(GZIPInputStream(info.file.inputStream().buffered())).use { input ->
            check(input.readUTF().endsWith(FORMAT)) { "not an EFS snapshot" }
            input.readLong()
            val count = input.readInt()
            val out = LinkedHashMap<String, EfsFileCopy>(count)
            repeat(count) {
                val path = input.readUTF()
                val type = input.readInt()
                val size = input.readInt()
                val length = input.readInt()
                val content = if (length >= 0) ByteArray(length).also { input.readFully(it) } else null
                out[path] = EfsFileCopy(path, type, size, content)
            }
            out
        }

    private fun header(file: File): EfsSnapshotInfo = DataInputStream(GZIPInputStream(file.inputStream().buffered())).use { input ->
        check(input.readUTF().endsWith(FORMAT))
        EfsSnapshotInfo(file, input.readLong(), input.readInt())
    }

    fun delete(info: EfsSnapshotInfo) {
        info.file.delete()
    }

    companion object {
        /** Snapshot header suffix after the app name; snapshots with another app name before it are read too. */
        private const val FORMAT = "-efs-1"
        private const val MAGIC = "efira$FORMAT"
        private const val SUFFIX = ".efs.gz"
        const val KEEP = 6
        private const val MAX_DEPTH = 16
        /** Larger files are recorded by size only. */
        const val MAX_READ = 1_048_576

        /** Differences between [before] and [after] by path; settings first, then the modem's own churn. */
        fun diff(before: Map<String, EfsFileCopy>, after: Map<String, EfsFileCopy>): List<EfsChange> {
            val out = ArrayList<EfsChange>()
            for ((path, old) in before) {
                val new = after[path]
                when {
                    new == null -> out += EfsChange(path, EfsChange.Kind.REMOVED, old, null)
                    old.size != new.size || old.type != new.type -> out += EfsChange(path, EfsChange.Kind.CHANGED, old, new)
                    old.content != null && new.content != null && !old.content.contentEquals(new.content) -> out += EfsChange(path, EfsChange.Kind.CHANGED, old, new)
                }
            }
            for ((path, new) in after) if (path !in before) out += EfsChange(path, EfsChange.Kind.ADDED, null, new)
            return out.sortedWith(compareBy({ it.routine }, { it.path }))
        }
    }
}
