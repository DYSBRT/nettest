package com.efira.app.update

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** Runs the root install script in a real `sh`, with stub `pm`, `log`, `am` and `pgrep` that record their calls. */
class RootInstallTest {
    @get:Rule val folder = TemporaryFolder()

    private val calls get() = File(folder.root, "calls").takeIf { it.isFile }?.readLines().orEmpty()

    private fun command(name: String, body: String) = File(folder.root, name).run {
        writeText("#!/bin/sh\necho \"$name \$*\" >> ${folder.root}/calls\n$body\n")
        setExecutable(true)
    }

    /** Runs it as the app does (inside single quotes of an outer shell); [pm] is the stub's body, `$1` its command. */
    private fun run(pm: String, profile: Boolean = true, waitForCode: Boolean = true, pgrep: String = "exit 1"): List<String> {
        val apk = File(folder.root, "app.apk").apply { writeText("0123456789") }
        val dm = File(folder.root, "app.dm").apply { writeText("abc") }
        command("pm", "cat > /dev/null; $pm")
        command("log", "")
        command("am", "")
        command("pgrep", pgrep)
        command("sleep", "")
        val script = RootInstall.script(
            "com.efira.app", apk.path, apk.length(), dm.path.takeIf { profile }, if (profile) dm.length() else 0L, "Tag", "am start", waitForCode,
        )
        assertFalse(script.contains('\''))
        val process = ProcessBuilder("sh", "-c", "sh -c '$script' </dev/null").redirectErrorStream(true).apply {
            environment()["PATH"] = "${folder.root}:/usr/bin:/bin"
        }.start()
        val out = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        assertEquals(out, 0, process.exitValue())
        return calls
    }

    private val session = "case \$1 in install-create) echo \"Success: created install session [1234]\" ;; install-write) echo \"Success: streamed\" ;;"

    @Test fun `the APK and its profile go in as one session, and the app opens`() {
        val calls = run("$session install-commit) echo Success ;; esac")
        assertEquals(
            listOf(
                "pm install-create -r -i com.efira.app -S 13", "pm install-write -S 10 1234 base.apk -", "pm install-write -S 3 1234 base.dm -",
                "pm install-commit 1234", "log -t Tag root pm: Success",
                // Waits for MIUI's compiler; none is running.
                "pgrep -f [d]ex2oat.*/com.efira.app-", "am start",
            ),
            calls,
        )
    }

    @Test fun `a profile Android refuses does not keep the update out`() {
        val calls = run("$session install-commit) echo \"Failure [INSTALL_FAILED_BAD_DEX_METADATA]\"; exit 1 ;; install) echo Success ;; esac")
        assertTrue("pm install-abandon 1234" in calls)
        assertTrue("pm install -r -i com.efira.app -S 10" in calls)
        assertTrue(calls.any { it.contains("BAD_DEX_METADATA") })
        assertEquals("am start", calls.last())
    }

    @Test fun `Android 17 took the build and left its profile - installed all the same`() {
        val calls = run("$session install-commit) echo \"Warning: Error occurred during dexopt\"; echo \"Completed with warning(s)\" ;; esac")
        assertFalse(calls.any { it.startsWith("pm install -r") })
        assertEquals("am start", calls.last())
    }

    @Test fun `no session, or one that could not be written - the plain install`() {
        val none = run("case \$1 in install-create) echo Error >&2; exit 1 ;; install) echo Success ;; esac")
        assertEquals(listOf("pm install-create -r -i com.efira.app -S 13", "pm install -r -i com.efira.app -S 10"), none.filter { it.startsWith("pm ") })
        File(folder.root, "calls").delete()
        val unwritten = run("case \$1 in install-create) echo \"Success: created install session [7]\" ;; install-write) exit 1 ;; install) echo Success ;; esac")
        assertFalse(unwritten.any { it.startsWith("pm install-commit") })
        assertTrue("pm install-abandon 7" in unwritten)
        assertEquals("am start", unwritten.last())
    }

    @Test fun `nothing went in - the app is not opened`() {
        assertFalse(run("exit 1").any { it.startsWith("am ") })
    }

    @Test fun `without a profile - as before`() {
        assertEquals(
            listOf("pm install -r -i com.efira.app -S 10", "log -t Tag root pm: Success", "am start"),
            run("echo Success", profile = false),
        )
    }

    @Test fun `the app waits for the compiler, but not for ever`() {
        val ok = "$session install-commit) echo Success ;; esac"
        // The compiler is seen twice, gone on the third poll.
        val waited = run(ok, pgrep = "[ \$(grep -c pgrep ${folder.root}/calls) -lt 3 ]")
        assertEquals(3, waited.count { it.startsWith("pgrep") })
        assertEquals("am start", waited.last())
        File(folder.root, "calls").delete()
        val never = run(ok, pgrep = "exit 0")
        assertEquals(8, never.count { it.startsWith("pgrep") })
        assertEquals("am start", never.last())
        File(folder.root, "calls").delete()
        // No relaunch: nothing to wait for.
        assertFalse(run(ok, waitForCode = false).any { it.startsWith("pgrep") })
    }

    @Test fun `the profile's zip is the one Android reads`() {
        val out = ByteArrayOutputStream()
        DexMetadata.pack(byteArrayOf(1, 2, 3), byteArrayOf(4), out)
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            assertEquals("primary.prof", zip.nextEntry?.name)
            assertArrayEquals(byteArrayOf(1, 2, 3), zip.readBytes())
            assertEquals("primary.profm", zip.nextEntry?.name)
            assertArrayEquals(byteArrayOf(4), zip.readBytes())
            assertEquals(null, zip.nextEntry)
        }
    }
}
