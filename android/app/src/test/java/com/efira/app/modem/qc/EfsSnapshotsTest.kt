package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** A fake EFS: a snapshot is taken, read back, and compared after a setting change and modem churn. */
class EfsSnapshotsTest {
    private val files = linkedMapOf(
        "/nv/item_files/modem/lte/common/ca_disable" to byteArrayOf(1),
        "/nv/item_files/ims/IMS_enable" to byteArrayOf(1),
        "/GNSS/PE/almanac" to byteArrayOf(1, 2, 3),
    )

    private val reader = object : EfsSnapshots.Reader {
        override fun list(path: String): List<EfsEntry> {
            val prefix = if (path.endsWith("/")) path else "$path/"
            val below = files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
            val dirs = below.filter { '/' in it }.map { it.substringBefore('/') }.distinct().map { EfsEntry(it, 1, 0) }
            val here = below.filter { '/' !in it }.map { EfsEntry(it, 15, files.getValue(prefix + it).size) }
            return listOf(EfsEntry(".", 1, 0)) + dirs + here
        }

        override fun read(path: String): ByteArray? = files[path]
    }

    @Test
    fun aSnapshotIsKeptAndComparedWithLaterOne() {
        val store = EfsSnapshots(Files.createTempDirectory("efs").toFile())
        val first = store.take(reader) {}
        assertEquals(3, first.files)
        assertEquals(3, store.load(first).size)
        // A setting changed, one added, the modem's own GNSS file rewritten.
        files["/nv/item_files/modem/lte/common/ca_disable"] = byteArrayOf(0)
        files["/nv/item_files/modem/nr5g/RRC/cap_nrca_downgrade_1cc"] = byteArrayOf(1)
        files["/GNSS/PE/almanac"] = byteArrayOf(4, 5, 6)
        files.remove("/nv/item_files/ims/IMS_enable")
        Thread.sleep(2)
        val second = store.take(reader) {}
        val changes = EfsSnapshots.diff(store.load(first), store.load(second))
        val byPath = changes.associateBy { it.path }
        assertEquals(EfsChange.Kind.CHANGED, byPath.getValue("/nv/item_files/modem/lte/common/ca_disable").kind)
        assertEquals(EfsChange.Kind.ADDED, byPath.getValue("/nv/item_files/modem/nr5g/RRC/cap_nrca_downgrade_1cc").kind)
        assertEquals(EfsChange.Kind.REMOVED, byPath.getValue("/nv/item_files/ims/IMS_enable").kind)
        // Settings first, modem churn last.
        assertTrue(changes.last().routine)
        assertFalse(changes.first().routine)
        assertEquals(listOf(second.at, first.at), store.list().map { it.at })
    }
}
