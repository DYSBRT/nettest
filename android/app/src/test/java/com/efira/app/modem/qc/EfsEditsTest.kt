package com.efira.app.modem.qc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

/** The editor over a fake file system: every change saves what it replaces, and undo restores it exactly. */
class EfsEditsTest {
    /** Files by path (true: NV item file), directories, links by path, numbered items by "number:slot". */
    private class Modem : EfsStore {
        val files = LinkedHashMap<String, Pair<ByteArray, Boolean>>()
        val folders = linkedSetOf("/nv", "/nv/item_files", "/policyman")
        val links = HashMap<String, String>()
        val numbered = HashMap<String, ByteArray>()
        /** Permissions other than a new file's (0666) or directory's (0777), by path. */
        val permissions = HashMap<String, Int>()
        var noChmod = false
        var locked = false
        var cut = false
        val log = ArrayList<String>()

        override fun list(path: String): EfsListing {
            val entries = folders.filter { it.substringBeforeLast('/').ifEmpty { "/" } == path && it != path }.map { EfsEntry(it.substringAfterLast('/'), 1, 0, 0x4000 or (permissions[it] ?: 0x1FF)) } +
                files.filter { it.key.substringBeforeLast('/') == path }.map { (name, file) -> EfsEntry(name.substringAfterLast('/'), if (file.second) 15 else 0, file.first.size, (if (file.second) 0xE000 else 0x8000) or (permissions[name] ?: 0x1B6)) } +
                links.filter { it.key.substringBeforeLast('/') == path }.map { (name, target) -> EfsEntry(name.substringAfterLast('/'), 2, target.length, 0xA1FF, link = target) }
            return EfsListing(entries, cut)
        }

        override fun stat(path: String): EfsStat? = when {
            path in links -> EfsStat(0xA1FF, 0, 0, links[path])
            path in folders -> EfsStat(0x4000 or (permissions[path] ?: 0x1FF), 0, 0, null)
            path in files -> files.getValue(path).let { EfsStat((if (it.second) 0xE000 else 0x8000) or (permissions[path] ?: 0x1B6), it.first.size, 0, null) }
            else -> null
        }

        override fun read(path: String, max: Int, listed: Int?): ByteArray? = files[path]?.first?.let { it.copyOf(minOf(it.size, max)) }

        override fun write(path: String, content: ByteArray, item: Boolean) {
            // Like the helper: parent directories are created with the file.
            var folder = ""
            for (part in path.trim('/').split('/').dropLast(1)) {
                folder += "/$part"
                folders += folder
            }
            // Like the modem: a rewritten file gets a new file's permissions.
            permissions.remove(path)
            files[path] = content to item
            log += "write $path"
        }

        override fun chmod(path: String, mode: Int) {
            if (noChmod) throw EfsFailure("chmod", 1)
            if (path !in files && path !in folders) throw EfsFailure("chmod", 2)
            permissions[path] = mode
            log += "chmod $path ${mode.toString(8)}"
        }

        override fun delete(path: String, directory: Boolean) {
            if (directory) {
                if (files.keys.any { it.startsWith("$path/") } || folders.any { it.startsWith("$path/") }) throw EfsFailure("rmdir", 39)
                if (!folders.remove(path)) throw EfsFailure("rmdir", 2)
            } else {
                files.remove(path)
            }
            permissions.remove(path)
            log += "delete $path"
        }

        override fun mkdir(path: String) {
            var folder = ""
            for (part in path.trim('/').split('/')) {
                folder += "/$part"
                folders += folder
            }
        }

        override fun nvRead(item: Int, slot: Int): NvItem = when {
            item > 7000 -> NvItem(6, ByteArray(128))
            else -> numbered["$item:$slot"]?.let { NvItem(0, it) } ?: NvItem(5, ByteArray(128))
        }

        override fun nvWrite(item: Int, slot: Int, content: ByteArray): Int {
            if (locked) throw DiagRefusal(0x42)
            if (item == 13) return 7
            numbered["$item:$slot"] = content.copyOf(128)
            return 0
        }
    }

    private val modem = Modem().apply {
        files["/nv/item_files/mode"] = byteArrayOf(5, 0) to true
        files["/policyman/policy.xml"] = "<policy/>".toByteArray() to false
    }
    private val dir = Files.createTempDirectory("edits").toFile()
    private var clock = 1000L
    private val edits = EfsEdits(dir, modem) { clock++ }

    private fun snapshot() = Triple(modem.files.mapValues { (_, file) -> file.first.toList() to file.second }, modem.folders.toSet(), modem.permissions.toMap())

    @Test
    fun aWriteKeepsWhatWasThereOnceAndPutsItBack() {
        val before = snapshot()
        edits.write("/nv/item_files/mode", byteArrayOf(9), item = true)
        edits.write("/nv/item_files/mode", byteArrayOf(7, 7, 7), item = false)
        val kept = edits.kept().single()
        assertEquals(EfsKept.Kind.ITEM, kept.kind)
        assertArrayEquals(byteArrayOf(5, 0), edits.content(kept))
        // Saved state outlives the app: another editor over the same folder finds it.
        val later = EfsEdits(dir, modem)
        assertNull(later.restore(later.kept()))
        assertEquals(before, snapshot())
        assertTrue(later.kept().isEmpty())
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".bin") })
    }

    @Test
    fun aNewFileGoesAwayAgainWithTheDirectoriesMadeForIt() {
        val before = snapshot()
        edits.write("/policyman/deep/er/new.xml", "x".toByteArray(), item = false)
        assertEquals(listOf("/policyman/deep", "/policyman/deep/er", "/policyman/deep/er/new.xml"), edits.kept().map { it.target }.sorted())
        assertTrue(edits.kept().all { it.kind == EfsKept.Kind.ABSENT })
        assertNull(edits.restore(edits.kept()))
        assertEquals(before, snapshot())
    }

    @Test
    fun aDirectoryIsRemovedOnlyOnceAllOfItIsKept() {
        modem.mkdir("/tree/a/empty")
        modem.files["/tree/one"] = byteArrayOf(1) to true
        modem.files["/tree/a/two"] = byteArrayOf(2, 2) to false
        val before = snapshot()
        assertEquals(2, edits.remove("/tree"))
        assertFalse(modem.folders.any { it.startsWith("/tree") })
        assertFalse(modem.files.keys.any { it.startsWith("/tree") })
        assertNull(edits.restore(edits.kept()))
        assertEquals(before, snapshot())

        // A short listing, a link in it, a file too long to save: nothing is removed.
        for (trouble in 0..2) {
            modem.log.clear()
            when (trouble) {
                0 -> modem.cut = true
                1 -> modem.links["/tree/a/link"] = "/nv/item_files/mode"
                else -> modem.files["/tree/a/huge"] = ByteArray(EfsEdits.FILE_MAX + 1) to false
            }
            val failed = runCatching { edits.remove("/tree") }.exceptionOrNull()
            assertTrue("$trouble", failed is IOException)
            assertTrue("$trouble", modem.log.isEmpty())
            modem.cut = false
            modem.links.clear()
        }
        assertEquals(0, edits.remove("/none"))

        // What the editor created and removed again leaves nothing to restore.
        edits.restore(edits.kept())
        edits.makeFolder("/own/sub")
        edits.write("/own/sub/file", byteArrayOf(1), item = true)
        assertEquals(3, edits.kept().size)
        assertEquals(1, edits.remove("/own/sub"))
        assertEquals(listOf("/own"), edits.kept().map { it.target })
        edits.write("/own/file", byteArrayOf(1), item = false)
        assertEquals(1, edits.remove("/own/file"))
        assertEquals(listOf("/own"), edits.kept().map { it.target })
    }

    @Test
    fun linksAndDirectoriesAreNotWrittenOver() {
        modem.links["/nv/item_files/last"] = "/nv/item_files/mode"
        assertTrue(runCatching { edits.write("/nv/item_files/last", byteArrayOf(1), true) }.isFailure)
        assertTrue(runCatching { edits.remove("/nv/item_files/last") }.isFailure)
        assertTrue(runCatching { edits.write("/policyman", byteArrayOf(1), false) }.isFailure)
        assertTrue(runCatching { edits.write("/policyman/policy.xml/under", byteArrayOf(1), false) }.isFailure)
        assertTrue(runCatching { edits.makeFolder("/policyman") }.isFailure)
        assertTrue(edits.kept().isEmpty())
        assertTrue(modem.log.isEmpty())
    }

    @Test
    fun aFolderMadeIsRemovedAgainUnlessSomethingElseIsInIt() {
        edits.makeFolder("/made/here")
        assertTrue("/made/here" in modem.folders)
        modem.files["/made/here/foreign"] = byteArrayOf(1) to true          // not the editor's
        val failure = edits.restore(edits.kept())
        assertTrue(failure!!.startsWith("/made/here"))
        assertEquals(listOf("/made", "/made/here"), edits.kept().map { it.target }.sorted())
        modem.files.remove("/made/here/foreign")
        assertNull(edits.restore(edits.kept()))
        assertFalse("/made" in modem.folders)
    }

    @Test
    fun permissionsAreKeptAndPutBackAndOutliveAWrite() {
        modem.permissions["/policyman/policy.xml"] = 0x124                  // 0444
        val before = snapshot()
        // Permissions only: saved as such, and dropped from the list once the path has its own again.
        edits.chmod("/policyman/policy.xml", 0x180)
        edits.chmod("/policyman/policy.xml", 0x1FF)
        val kept = edits.kept().single()
        assertEquals(EfsKept.Kind.MODE, kept.kind)
        assertEquals(0x124, kept.mode)
        edits.chmod("/policyman/policy.xml", 0x124)
        assertTrue(edits.kept().isEmpty())
        edits.chmod("/policyman/policy.xml", 0x124)                         // what it has: nothing asked of the modem
        assertEquals(3, modem.log.size)

        // Then the content too: the path is saved whole with its original permissions; the write leaves the file
        // with its current ones.
        edits.chmod("/policyman/policy.xml", 0x1A4)
        edits.write("/policyman/policy.xml", "<other/>".toByteArray(), item = false)
        assertEquals(0x1A4, modem.permissions["/policyman/policy.xml"])
        assertEquals(EfsKept.Kind.FILE, edits.kept().single().kind)
        assertEquals(0x124, edits.kept().single().mode)
        assertArrayEquals("<policy/>".toByteArray(), edits.content(edits.kept().single()))
        // An item turned into a regular file is a new file: no permissions carried over.
        edits.write("/nv/item_files/mode", byteArrayOf(1), item = false)
        assertNull(modem.permissions["/nv/item_files/mode"])
        // Permissions are saved on the phone with the rest: another editor over the same folder reads them.
        assertEquals(setOf(0x124, 0x1B6), EfsEdits(dir, modem).kept().map { it.mode }.toSet())
        assertNull(edits.restore(edits.kept()))
        assertEquals(before, snapshot())

        // A directory with everything in it: restored with every file's and directory's permissions.
        modem.mkdir("/tree/a")
        modem.files["/tree/a/two"] = byteArrayOf(2, 2) to true
        modem.permissions["/tree/a/two"] = 0x100
        modem.permissions["/tree/a"] = 0x1ED
        edits.chmod("/tree", 0x1C0)                                         // kept as permissions, then as the folder
        val tree = snapshot().let { Triple(it.first, it.second, it.third + ("/tree" to 0x1FF)) }
        assertEquals(1, edits.remove("/tree"))
        assertEquals(setOf(0x1FF, 0x1ED, 0x100), edits.kept().map { it.mode }.toSet())
        assertNull(edits.restore(edits.kept()))
        assertEquals(tree.first, snapshot().first)
        assertEquals(tree.second, snapshot().second)
        assertEquals(mapOf("/policyman/policy.xml" to 0x124, "/tree/a/two" to 0x100, "/tree/a" to 0x1ED), modem.permissions.filterValues { it != 0x1FF })

        // Refused by the modem: nothing saved for what didn't change. A link or a missing path: not attempted.
        modem.noChmod = true
        assertTrue(runCatching { edits.chmod("/tree/a/two", 0x1B6) }.exceptionOrNull() is EfsFailure)
        modem.noChmod = false
        modem.links["/nv/item_files/last"] = "/nv/item_files/mode"
        assertTrue(runCatching { edits.chmod("/nv/item_files/last", 0) }.isFailure)
        assertTrue(runCatching { edits.chmod("/none", 0) }.isFailure)
        assertTrue(edits.kept().isEmpty())
    }

    @Test
    fun whatWasKeptBeforePermissionsWereIsStillPutBack() {
        dir.mkdirs()
        java.io.File(dir, "0.bin").writeBytes(byteArrayOf(5, 0))
        java.io.File(dir, "index.json").writeText("""[{"target":"/nv/item_files/mode","kind":"ITEM","at":5,"size":2,"blob":"0.bin"}]""")
        modem.files["/nv/item_files/mode"] = byteArrayOf(9) to true
        modem.permissions["/nv/item_files/mode"] = 0x124
        val old = EfsEdits(dir, modem)
        assertEquals(-1, old.kept().single().mode)
        assertNull(old.restore(old.kept()))
        assertArrayEquals(byteArrayOf(5, 0), modem.files.getValue("/nv/item_files/mode").first)
        assertTrue(modem.log.none { it.startsWith("chmod") })
    }

    @Test
    fun aNumberedItemIsKeptAndPutBack() {
        modem.numbered["10:0"] = ByteArray(128) { 3 }
        assertEquals(0, edits.writeNv(10, 0, byteArrayOf(1, 2)))
        assertEquals(0, edits.writeNv(10, 0, byteArrayOf(4)))
        assertEquals(0, edits.writeNv(11, 1, byteArrayOf(8)))               // never set before
        assertEquals(7, edits.writeNv(13, 0, byteArrayOf(8)))               // read-only: not taken, nothing kept
        assertTrue(runCatching { edits.writeNv(7001, 0, byteArrayOf(8)) }.isFailure)
        val kept = edits.kept()
        assertEquals(setOf("NV 10", "NV 11 · SIM 2"), kept.map { it.label }.toSet())
        val failure = edits.restore(kept)
        assertTrue(failure!!.startsWith("NV 11 · SIM 2"))                   // an item cannot be unset
        assertArrayEquals(ByteArray(128) { 3 }, modem.numbered["10:0"])
        assertEquals(listOf("NV 11 · SIM 2"), edits.kept().map { it.label })
        edits.forget(edits.kept())
        assertTrue(edits.kept().isEmpty())

        // Locked: the write fails and nothing is saved for what didn't change.
        modem.locked = true
        assertTrue(runCatching { edits.writeNv(10, 0, byteArrayOf(1)) }.exceptionOrNull() is DiagRefusal)
        assertTrue(edits.kept().isEmpty())
    }

    @Test
    fun importedChangesAreReadAsTheyAreWritten() {
        val ops = EfsImport.parse(
            """{"dualsim":{"/nv/item_files/modem/nr5g/RRC/":{"cap_dss_control":{"op":"w","data":"00 00"},"gone":{"op":"d"}}},
               "sim1":{"/nv/x":{"a_Subscription01":{"op":"w","data":"FF"}}}}""",
        )
        assertEquals(
            setOf(
                "/nv/item_files/modem/nr5g/RRC/cap_dss_control=0000@0", "/nv/item_files/modem/nr5g/RRC/gone=null@0",
                "/nv/item_files/modem/nr5g/RRC/cap_dss_control_Subscription01=0000@1", "/nv/item_files/modem/nr5g/RRC/gone_Subscription01=null@1",
                "/nv/x/a_Subscription01=ff@1",
            ),
            ops.map { "${it.path}=${it.content?.joinToString("") { b -> "%02x".format(b) }}@${it.slot}" }.toSet(),
        )
        for (bad in listOf(
            "[]", "{}", """{"sim2":{}}""", """{"sim0":{"nv/x":{"a":{"op":"d"}}}}""", """{"sim0":{"/nv/x":{"a":{"op":"w","data":"0"}}}}""",
            """{"sim0":{"/nv/x":{"a":{"op":"w"}}}}""", """{"sim0":{"/nv/x":{"a":{"op":"x"}}}}""", """{"sim0":{"/nv/../x":{"a":{"op":"d"}}}}""",
            """{"sim0":{"/nv/x":{"a/b":{"op":"d"}}}}""", """{"sim0":{"/nv/x":"a"}}""",
        )) {
            assertTrue(bad, runCatching { EfsImport.parse(bad) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
}

/** A directory saved as a zip, and the order a directory listing shows its entries in. */
class EfsExportTest {
    private val files = linkedMapOf("/a/one" to byteArrayOf(1), "/a/b/two" to byteArrayOf(2, 2), "/a/b/lost" to byteArrayOf(3), "/other" to byteArrayOf(9))

    private val store = object : EfsStore {
        override fun list(path: String): EfsListing {
            val prefix = if (path.endsWith("/")) path else "$path/"
            val below = files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
            val folders = below.filter { '/' in it }.map { it.substringBefore('/') }.distinct().map { EfsEntry(it, 1, 0) }
            val here = below.filter { '/' !in it }.map { EfsEntry(it, 0, files.getValue(prefix + it).size, modified = 1_700_000_000) }
            val link = if (path == "/a") listOf(EfsEntry("last", 2, 6, link = "/a/one")) else emptyList()
            return EfsListing(folders + here + link, false)
        }

        override fun stat(path: String): EfsStat? = null
        override fun read(path: String, max: Int, listed: Int?): ByteArray? = if (path.endsWith("lost")) throw EfsFailure("open", 13) else files[path]
        override fun write(path: String, content: ByteArray, item: Boolean) = Unit
        override fun delete(path: String, directory: Boolean) = Unit
        override fun mkdir(path: String) = Unit
        override fun chmod(path: String, mode: Int) = Unit
        override fun nvRead(item: Int, slot: Int) = NvItem(5, ByteArray(128))
        override fun nvWrite(item: Int, slot: Int, content: ByteArray) = 0
    }

    @Test
    fun aDirectoryGoesIntoAZipWithWhatCouldNotBeReadNamed() {
        val out = java.io.ByteArrayOutputStream()
        val saved = EfsExport.zip(store, "/a", out) {}
        assertEquals(2, saved.files)
        assertEquals(listOf("/a/b/lost"), saved.unread)
        val entries = LinkedHashMap<String, String>()
        java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entries[it.name] = zip.readBytes().joinToString(",") }
        }
        assertEquals(setOf("b/two", "one", "last.link", "unread.txt"), entries.keys)
        assertEquals("2,2", entries["b/two"])
        assertEquals("/a/one", String(entries.getValue("last.link").split(",").map { it.toInt().toByte() }.toByteArray()))
        // The root itself: only the slash is stripped.
        val whole = java.io.ByteArrayOutputStream()
        assertEquals(3, EfsExport.zip(store, "/", whole) {}.files)
    }

    @Test
    fun entriesAreFoundAndPutInOrder() {
        val entries = listOf(
            EfsEntry("zeta", 1, 3), EfsEntry("Alpha", 0, 10, modified = 1_700_000_000), EfsEntry("beta_item", 15, 500, modified = EfsEntry.UNDATED),
            EfsEntry("gamma", 0, 20, modified = 1_800_000_000),
        )
        assertEquals(listOf("zeta", "Alpha", "beta_item", "gamma"), EfsExport.shown(entries, "", EfsOrder.NAME).map { it.name })
        assertEquals(listOf("beta_item", "gamma", "Alpha", "zeta"), EfsExport.shown(entries, " ", EfsOrder.SIZE).map { it.name })
        assertEquals(listOf("gamma", "Alpha", "beta_item", "zeta"), EfsExport.shown(entries, "", EfsOrder.DATE).map { it.name })
        assertEquals(listOf("Alpha"), EfsExport.shown(entries, "LP", EfsOrder.NAME).map { it.name })
        assertEquals(listOf("beta_item"), EfsExport.shown(entries, "ITEM", EfsOrder.DATE).map { it.name })
    }
}
