package com.efira.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeCheckTest {
    /** `dumpsys package` of an Android 11 phone, cut down, the package named as here. */
    private val asus = """
        Packages:
          Package [com.efira.app] (c1aa437):
            versionCode=764 minSdk=29 targetSdk=37
            Path: "PatternMatcher{GLOB: .*\..*\.mlog}"
        Dexopt state:
          [com.efira.app]
            path: /data/app/~~5J53yZEd48M8c6fGkXPE_A==/com.efira.app-9HdKnwipWVe1clYr49l1mg==/base.apk
              arm64: [status=run-from-apk] [reason=unknown]

        Compiler stats:
          [com.efira.app]
             base.apk - 1225
    """.trimIndent()

    /** Android 14+ (ART Service) puts more after the reason. */
    private val pixel = """
        Dexopt state:
          [com.efira.app]
            path: /data/app/~~x==/com.efira.app-y==/base.apk
              arm64: [status=speed-profile] [reason=install-dm] [primary-abi]
                [location is /data/app/~~x==/com.efira.app-y==/oat/arm64/base.odex]
    """.trimIndent()

    @Test
    fun readsTheStatus() {
        assertEquals("run-from-apk", CodeCheck.dexoptStatus(asus))
        assertEquals("speed-profile", CodeCheck.dexoptStatus(pixel))
    }

    @Test
    fun onlyTheDexoptPartCounts() {
        assertNull(CodeCheck.dexoptStatus("Packages:\n  [status=speed] somewhere else\n"))
        assertNull(CodeCheck.dexoptStatus(""))
    }

    @Test
    fun runningFromTheApkIsNotCompiled() {
        assertFalse(CodeCheck.compiled("run-from-apk"))
        assertFalse(CodeCheck.compiled("run-from-apk-fallback"))
        assertFalse(CodeCheck.compiled("run-from-vdex-fallback"))
        assertFalse(CodeCheck.compiled("error"))
        assertTrue(CodeCheck.compiled("speed-profile"))
        assertTrue(CodeCheck.compiled("speed"))
        assertTrue(CodeCheck.compiled("verify"))
    }
}
