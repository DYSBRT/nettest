package com.efira.app.modem.log

import android.content.ContextWrapper
import android.content.SharedPreferences
import com.efira.app.modem.ModemProcessor
import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.sec.SdmState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

/** LogStore: a log being written is never pruned, packed or moved out from under its session. Made-up data. */
class LogStoreTest {
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }
    private val meta = LogMeta(1_000_000, "test", "Maker Model", 31, "Europe/Kyiv")

    /** The app's folders inside a temp dir; no saved-logs folder chosen (preferences start empty, in memory). */
    private class Folders(private val dir: File) : ContextWrapper(null) {
        private val values = HashMap<String, Any?>()
        override fun getExternalFilesDir(type: String?): File = dir
        override fun getFilesDir(): File = dir
        override fun getCacheDir(): File = File(dir, "cache")
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            lateinit var editor: SharedPreferences.Editor
            editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, method, args ->
                when {
                    method.name.startsWith("put") -> editor.also { values[args!![0] as String] = args[1] }
                    method.name == "remove" -> editor.also { values.remove(args!![0] as String) }
                    method.name == "commit" -> true
                    else -> null
                }
            } as SharedPreferences.Editor
            return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
                when {
                    method.name == "edit" -> editor
                    method.name == "contains" -> args!![0] in values
                    method.name.startsWith("get") && args?.size == 2 -> values[args[0] as String] ?: args[1]
                    else -> null
                }
            } as SharedPreferences
        }
    }

    private fun temp(): File = Files.createTempDirectory("log-store").toFile().apply { deleteOnExit() }

    /** Every record in [file], from packed chunks and the open end. */
    private fun records(file: File): List<LogRecord> = LogFormat.open(file).let { opened -> opened.chunks.flatMap { LogFormat.records(file, it) } }

    @Test
    fun aPruneLeavesTheLogBeingWrittenAlone() {
        // A prune right after the next session starts must not pack its open end into a replacement file: the session
        // would keep writing into the unlinked file and lose everything after its first seconds.
        val store = LogStore(Folders(temp()))
        var file = store.newSession(1_000_000)
        val live = ModemSession.live(file, meta, ModemProcessor(decoder), SdmState())
        var at = 1_000_000L
        fun lines(count: Int) {
            repeat(count) {
                at += 1_000
                live.addApp(at, -1, "line $at")
            }
            live.drain()
        }
        lines(6)
        store.prune()
        assertEquals(6, records(file).size)
        lines(30)
        assertEquals(36, records(file).size)

        // Saved while recording: still the log being written, at its new path.
        file = store.saveLive(file, "kept")
        live.file = file
        store.prune()
        lines(30)
        live.close()
        store.closed(file)

        val back = records(file)
        assertEquals(66, back.size)
        assertEquals(at, back.last().at)
        assertEquals((1..66).map { "line ${1_000_000L + it * 1_000L}" }, back.map { (it as AppRecord).text })
    }

    @Test
    fun aLogEndedForAnUpdateGoesOnInTheNextOneOnce() {
        // An update restart: the log saved in a folder ends, and only the first log after the restart continues in
        // that folder under the next name.
        val store = LogStore(Folders(temp()))
        val now = System.currentTimeMillis()
        val first = store.newSession(now)
        val live = ModemSession.live(first, meta, ModemProcessor(decoder), SdmState())
        live.addApp(now, -1, "line")
        live.drain()
        val saved = store.saveLive(first, "Drive", "Trips")
        live.file = saved
        store.goesOnAfter(saved, "the update to v1.1 (2)")
        live.close()
        store.closed(saved)

        val (from, why) = store.goesOn(now + 15_000)!!
        assertEquals(saved, from)
        assertEquals("the update to v1.1 (2)", why)
        val next = store.nextSession(from, now + 15_000)
        assertEquals(saved.parentFile, next.parentFile)
        assertEquals("Drive (2)", next.nameWithoutExtension)
        assertEquals(null, store.goesOn(now + 16_000))

        // Much later (the app was not reopened for a while): a separate log.
        store.goesOnAfter(saved, "the update to v1.1 (3)")
        assertEquals(null, store.goesOn(System.currentTimeMillis() + 11 * 60_000L))
    }

    @Test
    fun aNewLogIsKeptBeforeItsFirstRecordAndCountedIn() {
        val store = LogStore(Folders(temp()))
        val now = System.currentTimeMillis()
        // Three earlier sessions, closed, an hour apart.
        val before = (0 until 3).map { n ->
            val startedAt = 1_000_000L + n * 60_000L
            val file = store.newSession(startedAt)
            ModemSession.live(file, meta, ModemProcessor(decoder), SdmState()).apply {
                addApp(startedAt + 1, -1, "line")
                close()
            }
            store.closed(file)
            file.setLastModified(now - (3 - n) * 3_600_000L)
            file
        }
        // A reading started a new session, still empty at the prune: it is kept and counts, so two older ones stay.
        val file = store.newSession(2_000_000)
        val live = ModemSession.live(file, meta, ModemProcessor(decoder), SdmState())
        store.prune()
        assertTrue(file.exists())
        assertEquals(listOf(false, true, true), before.map { it.exists() })

        live.addApp(2_000_001, -1, "first")
        live.close()
        store.closed(file)
        assertEquals(listOf("first"), records(file).map { (it as AppRecord).text })
        // Once closed it is a log like the others: three are kept.
        store.prune()
        assertEquals(listOf(false, true, true), before.map { it.exists() })
        assertTrue(file.exists())
    }

    @Test
    fun aSavedLogGoesOnSavedUnderTheNextNumber() {
        // A saved log split for memory continues saved under the next number, not as an unsaved session.
        val store = LogStore(Folders(temp()))
        val kept = savedLog(store, 1_000_000, "mapping")
        val second = store.nextSession(kept, 2_000_000)
        assertEquals("mapping (2)", second.nameWithoutExtension)
        assertTrue(store.isSaved(second))
        val live = ModemSession.live(second, meta, ModemProcessor(decoder), SdmState())
        live.addApp(2_000_001, -1, "goes on")
        store.closed(kept)
        store.prune()
        live.addApp(2_000_002, -1, "still")
        val third = store.nextSession(second, 3_000_000)
        assertEquals("mapping (3)", third.nameWithoutExtension)
        live.close()
        store.closed(second)
        store.prune()
        assertEquals(listOf("goes on", "still"), records(second).map { (it as AppRecord).text })
        assertEquals(listOf(true, true), store.list().map { it.saved })

        // If that name is taken: the next free one; nothing is overwritten.
        assertEquals("mapping (2) (2)", store.nextSession(kept, 4_000_000).nameWithoutExtension)
        // An unsaved log continues unsaved.
        val plain = store.nextSession(store.newSession(5_000_000), 6_000_000)
        assertEquals(false, store.isSaved(plain))
        assertEquals(LogStore.stamp(6_000_000), plain.nameWithoutExtension)
    }

    @Test
    fun theNextNameCounts() {
        assertEquals("Trip (2)", LogStore.nextName("Trip"))
        assertEquals("Trip (3)", LogStore.nextName("Trip (2)"))
        assertEquals("Trip (10)", LogStore.nextName("Trip (9)"))
        // A year in parentheses is not a log number.
        assertEquals("Trip (2026) (2)", LogStore.nextName("Trip (2026)"))
    }

    /** A one-line log saved as [name] (the store still treats it as being written). */
    private fun savedLog(store: LogStore, startedAt: Long, name: String): File {
        val file = store.newSession(startedAt)
        ModemSession.live(file, meta, ModemProcessor(decoder), SdmState()).apply {
            addApp(startedAt + 1, -1, "line")
            close()
        }
        return store.saveLive(file, name)
    }

    @Test
    fun theLogBeingWrittenFollowsItsFolder() {
        // Saved into a folder while recording, then the folder is renamed (also by case only) and deleted: the session
        // keeps writing into the file wherever it now is, and nothing is lost.
        val store = LogStore(Folders(temp()))
        val live = ModemSession.live(store.newSession(1_000_000), meta, ModemProcessor(decoder), SdmState())
        var at = 1_000_000L
        fun lines(count: Int) {
            repeat(count) {
                at += 1_000
                live.addApp(at, -1, "line $at")
            }
            live.drain()
        }
        lines(6)
        live.file = store.saveLive(live.file, "trip", "Trip")
        assertEquals("Trip", store.folderOf(live.file))
        assertTrue(store.isSaved(live.file))
        // The next log after a saved one continues in its folder.
        assertEquals(live.file.parentFile, store.nextSession(live.file, at).also(store::closed).parentFile)
        store.prune()
        lines(10)

        store.renameFolder("Trip", "Berlin", live.file)?.let { live.file = it }
        assertEquals("Berlin", store.folderOf(live.file))
        store.prune()
        lines(10)
        store.renameFolder("Berlin", "berlin", live.file)?.let { live.file = it }
        assertEquals("berlin", store.folderOf(live.file))
        assertEquals(listOf("berlin"), store.listing().folders)
        store.prune()
        lines(10)

        store.dropFolderFiles("berlin", live.file)?.let { live.file = it }
        assertEquals(null, store.folderOf(live.file))
        store.prune()
        lines(5)
        live.close()
        store.closed(live.file)

        val back = records(live.file)
        assertEquals((1..41).map { "line ${1_000_000L + it * 1_000L}" }, back.map { (it as AppRecord).text })
        // The folder is removed with its last log.
        assertEquals(emptyList<String>(), store.listing().folders)
    }

    @Test
    fun aFolderStaysWhenItsLastLogMovesOut() {
        val store = LogStore(Folders(temp()))
        val file = store.newSession(1_000_000)
        ModemSession.live(file, meta, ModemProcessor(decoder), SdmState()).apply {
            addApp(1_000_001, -1, "line")
            close()
        }
        store.closed(file)
        store.save(store.list().single(), "drive")
        assertEquals("Drive A", store.createFolder("Drive A"))
        // A case-insensitive match is the same folder.
        assertEquals("Drive A", store.createFolder("drive a"))
        store.moveTo(store.list().single(), "Drive A")
        assertEquals("Drive A", store.list().single().folder)
        store.moveTo(store.list().single(), null)
        assertEquals(null, store.list().single().folder)
        assertEquals(listOf("Drive A"), store.listing().folders)
        try {
            store.createFolder("Other")
            store.renameFolder("Other", "drive a", null)
            throw AssertionError("renamed onto another folder")
        } catch (_: LogStore.FolderTaken) {
        }
    }

    @Test
    fun recordedHereEveryNewLogIsSavedInTheFolder() {
        // recordFolder: new logs start saved in the folder; after a rename they follow the new name; after the folder
        // is deleted they are unsaved sessions again.
        val store = LogStore(Folders(temp()))
        store.createFolder("Drive")
        store.recordFolder = "drive"
        val first = store.newSession(1_000_000).also(store::closed)
        assertEquals("Drive", store.folderOf(first))
        assertTrue(store.isSaved(first))
        store.renameFolder("Drive", "Drive B", null)
        assertEquals("Drive B", store.recordFolder)
        assertEquals("Drive B", store.folderOf(store.newSession(2_000_000).also(store::closed)))
        store.dropFolderFiles("drive b", null)
        assertEquals(null, store.recordFolder)
        val after = store.newSession(3_000_000).also(store::closed)
        assertEquals(false, store.isSaved(after))
        assertEquals(emptyList<String>(), store.listing().folders)
    }

    /** A store whose Documents/<app> is [home] (Android 11 and later), with its app folder beside it. */
    private fun withHome(dir: File, home: File = File(dir, "Documents/Efira")) = LogStore(Folders(File(dir, "app")), home)

    @Test
    fun sessionsNotSavedAreWrittenIntoUnsavedAndSavedThereByARename() {
        // Unsaved sessions go to Documents/Efira/unsaved, visible to file managers. Saving while recording renames the
        // log into a Documents/Efira folder; the session keeps writing through folder renames and deletion.
        val dir = temp()
        val home = File(dir, "Documents/Efira")
        val store = withHome(dir, home)
        val live = ModemSession.live(store.newSession(1_000_000), meta, ModemProcessor(decoder), SdmState())
        assertEquals(File(home, LogStore.UNSAVED), live.file.parentFile)
        assertEquals(false, store.isSaved(live.file))
        assertEquals(null, store.folderOf(live.file))
        var at = 1_000_000L
        fun lines(count: Int) {
            repeat(count) {
                at += 1_000
                live.addApp(at, -1, "line $at")
            }
            live.drain()
        }
        lines(5)
        assertEquals(listOf(false), store.list().map { it.saved })
        // Unsaved is not listed as a saved-logs folder.
        assertEquals(emptyList<String>(), store.listing().folders)

        live.file = store.saveLive(live.file, "trip", "Trip")
        assertEquals(File(home, "Trip"), live.file.parentFile)
        assertTrue(store.isSaved(live.file))
        assertEquals(listOf("Trip"), store.listing().folders)
        store.prune()
        lines(5)
        store.renameFolder("Trip", "Berlin", live.file)?.let { live.file = it }
        assertEquals(File(home, "Berlin"), live.file.parentFile)
        lines(5)
        store.dropFolderFiles("berlin", live.file)?.let { live.file = it }
        assertEquals(home, live.file.parentFile)
        lines(5)
        live.close()
        store.closed(live.file)
        store.prune()
        assertEquals((1..20).map { "line ${1_000_000L + it * 1_000L}" }, records(live.file).map { (it as AppRecord).text })
        assertEquals(listOf(true), store.list().map { it.saved })

        // Saving a closed session moves it out of Unsaved.
        val closed = store.newSession(5_000_000)
        ModemSession.live(closed, meta, ModemProcessor(decoder), SdmState()).apply {
            addApp(5_000_001, -1, "line")
            close()
        }
        store.closed(closed)
        store.save(store.list().single { !it.saved }, "walk", "Walks")
        assertTrue(File(home, "Walks/walk.${LogFormat.EXTENSION}").isFile)
        assertTrue(!closed.exists())

        // No saved-logs folder may take that name.
        for (name in listOf("Unsaved", "unsaved ")) {
            try {
                store.createFolder(name)
                throw AssertionError("a folder called $name")
            } catch (_: LogStore.FolderTaken) {
            }
        }
        try {
            store.renameFolder("Walks", "UNSAVED", null)
            throw AssertionError("renamed into Unsaved")
        } catch (_: LogStore.FolderTaken) {
        }
    }

    @Test
    fun unsavedAndTheAppsOwnAreKeptTogether() {
        // After the update: two sessions in the app's own folder, three in Unsaved; the newest three overall stay,
        // wherever they are.
        val dir = temp()
        val before = LogStore(Folders(File(dir, "app")), null)
        val now = System.currentTimeMillis()
        fun closedSession(store: LogStore, n: Int): File {
            val startedAt = 1_000_000L + n * 60_000L
            val file = store.newSession(startedAt)
            ModemSession.live(file, meta, ModemProcessor(decoder), SdmState()).apply {
                addApp(startedAt + 1, -1, "line")
                close()
            }
            store.closed(file)
            file.setLastModified(now - (10 - n) * 3_600_000L)
            return file
        }
        val old = (0 until 2).map { closedSession(before, it) }
        val store = withHome(dir)
        val fresh = (2 until 5).map { closedSession(store, it) }
        assertTrue(fresh.all { it.parentFile?.name == LogStore.UNSAVED })
        assertEquals(5, store.list().count { !it.saved })
        store.prune()
        assertEquals(listOf(false, false), old.map { it.exists() })
        assertEquals(listOf(true, true, true), fresh.map { it.exists() })
    }

    @Test
    fun unsavedMadeBeforeWithACapitalIsSpeltSmall() {
        // An earlier version's Documents/Efira/Unsaved: its sessions stay unsaved, the folder becomes "unsaved".
        val dir = temp()
        val home = File(dir, "Documents/Efira")
        val folders = Folders(File(dir, "app"))
        val before = LogStore(folders, home)
        val file = before.newSession(1_000_000)
        ModemSession.live(file, meta, ModemProcessor(decoder), SdmState()).apply {
            addApp(1_000_001, -1, "line")
            close()
        }
        before.closed(file)
        val through = File(home, "renaming")
        assertTrue(File(home, LogStore.UNSAVED).renameTo(through) && through.renameTo(File(home, "Unsaved")))
        val store = LogStore(folders, home)
        val listing = store.listing()
        assertEquals(listOf(LogStore.UNSAVED), home.list()!!.toList())
        assertEquals(listOf(false), listing.entries.map { it.saved })
        assertEquals(emptyList<String>(), listing.folders)
        assertTrue(store.unsavedName()!!.endsWith("/Efira/unsaved"))
    }

    @Test
    fun aFolderOfSavedLogsCalledUnsavedKeepsItsLogs() {
        // A saved-logs folder named "unsaved" before sessions used that name: it is renamed, and its logs
        // stay saved and are never pruned.
        val dir = temp()
        val home = File(dir, "Documents/Efira")
        val theirs = File(home, "unsaved").apply { mkdirs() }
        val log = savedLog(LogStore(Folders(File(dir, "other"))), 1_000_000, "drive").let { file ->
            File(theirs, file.name).also { file.renameTo(it) }
        }
        val store = withHome(dir, home)
        store.recordFolder = "unsaved"
        val listing = store.listing()
        assertEquals(listOf("unsaved (2)"), listing.folders)
        assertEquals(listOf(true), listing.entries.map { it.saved })
        assertEquals(null, store.recordFolder)
        assertTrue(File(home, "unsaved (2)/${log.name}").isFile)
        // Sessions go into a new unsaved folder of their own; the saved log is not counted among them.
        repeat(4) { n ->
            val file = store.newSession(2_000_000L + n)
            ModemSession.live(file, meta, ModemProcessor(decoder), SdmState()).apply {
                addApp(2_000_001L + n, -1, "line")
                close()
            }
            store.closed(file)
        }
        store.prune()
        assertTrue(File(home, "unsaved (2)/${log.name}").isFile)
        assertEquals(3, store.list().count { !it.saved })
    }

    @Test
    fun aSavedLogLeftOpenInDocumentsIsPackedOnTheNextStart() {
        // Recorded into a Documents/Efira folder, then the app is killed: the next start packs the open end in place.
        val dir = temp()
        val home = File(dir, "Documents/Efira")
        val first = withHome(dir, home)
        first.createFolder("Drive")
        first.recordFolder = "Drive"
        val file = first.newSession(1_000_000)
        assertEquals(File(home, "Drive"), file.parentFile)
        ModemSession.live(file, meta, ModemProcessor(decoder), SdmState()).apply {
            addApp(1_000_001, -1, "line")
            drain()
        }
        assertEquals(LogFormat.OPEN, LogFormat.open(file).chunks.last().codec)
        // Killed, so never closed; a new process prunes.
        withHome(dir, home).prune()
        assertTrue(LogFormat.open(file).chunks.none { it.codec == LogFormat.OPEN })
        assertEquals(listOf("line"), records(file).map { (it as AppRecord).text })
    }
}
