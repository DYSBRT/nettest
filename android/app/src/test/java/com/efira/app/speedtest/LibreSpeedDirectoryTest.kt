package com.efira.app.speedtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** librespeed.org's list (two of its layouts), and entries the test cannot use. */
class LibreSpeedDirectoryTest {
    private val list = """
        [
          {"name":"Amsterdam, Netherlands (Clouvider)","server":"https:\/\/ams.speedtest.clouvider.net\/backend","id":51,
           "dlURL":"garbage.php","ulURL":"empty.php","pingURL":"empty.php","getIpURL":"getIP.php",
           "sponsorName":"Clouvider","sponsorURL":"https:\/\/www.clouvider.co.uk\/"},
          {"name":"Belgrade, Serbia (SOX)","server":"https:\/\/speedtest1.sox.rs\/librespeed\/","id":106,
           "dlURL":"backend\/garbage.php","ulURL":"backend\/empty.php","pingURL":"backend\/empty.php","getIpURL":"backend\/getIP.php",
           "sponsorName":"Serbian Open eXchange"},
          {"name":"Los Angeles, United States (1) (Clouvider)","server":"\/\/la.speedtest.clouvider.net\/backend","id":54,
           "dlURL":"garbage.php","ulURL":"empty.php","pingURL":"empty.php","sponsorName":"Clouvider"},
          {"name":"Plain http","server":"http:\/\/plain.example\/","id":7,"dlURL":"garbage.php","ulURL":"empty.php","sponsorName":"X"},
          {"name":"Other names","server":"https:\/\/go.example\/","id":8,"dlURL":"garbage","ulURL":"empty","sponsorName":"X"},
          {"name":"Two folders","server":"https:\/\/two.example\/","id":9,"dlURL":"a\/garbage.php","ulURL":"b\/empty.php","sponsorName":"X"},
          {"name":"Elsewhere","server":"https:\/\/one.example\/","id":10,"dlURL":"\/\/evil.example\/garbage.php","ulURL":"\/\/evil.example\/empty.php"},
          {"name":"No id","server":"https:\/\/noid.example\/","dlURL":"garbage.php","ulURL":"empty.php"},
          {"name":"Amsterdam again","server":"https:\/\/ams2.example\/","id":51,"dlURL":"garbage.php","ulURL":"empty.php"}
        ]
    """.trimIndent()

    @Test
    fun takesTheServersTheTestCanSpeakTo() {
        val servers = LibreSpeedDirectory.parseServers(list)
        assertEquals(listOf("librespeed:51", "librespeed:106", "librespeed:54"), servers.map { it.id })
        assertTrue(servers.all { it.kind == ServerKind.LIBRESPEED && it.listed && it.builtIn })
    }

    @Test
    fun theFolderOfItsFilesIsTheBase() {
        val (ams, sox, la) = LibreSpeedDirectory.parseServers(list)
        assertEquals("https://ams.speedtest.clouvider.net/backend/", ams.base.toString())
        assertEquals("https://speedtest1.sox.rs/librespeed/backend/", sox.base.toString())
        assertEquals("https://la.speedtest.clouvider.net/backend/", la.base.toString())
        assertEquals("/librespeed/backend/garbage.php", sox.download(4 * SpeedServer.MIB).encodedPath)
        assertEquals("4", sox.download(4 * SpeedServer.MIB).queryParameter("ckSize"))
        assertEquals("/librespeed/backend/empty.php", sox.upload()!!.encodedPath)
        assertEquals("/backend/empty.php", ams.ping().url.encodedPath)
    }

    @Test
    fun theSponsorNamesItTheBracketGoes() {
        val (ams, sox, la) = LibreSpeedDirectory.parseServers(list)
        assertEquals("Clouvider", ams.name)
        assertEquals("Amsterdam, Netherlands", ams.location)
        // A bracket that is not the sponsor's name stays.
        assertEquals("Belgrade, Serbia (SOX)", sox.location)
        assertEquals("Los Angeles, United States (1)", la.location)
    }

    @Test
    fun aPickedServerIsKeptAsItCame() {
        val ams = LibreSpeedDirectory.parseServers(list).first()
        val again = SpeedServer.fromJson(ams.toJson())!!
        assertEquals(ams.id, again.id)
        assertEquals(ams.base, again.base)
        assertEquals(ams.location, again.location)
        assertTrue(again.listed)
    }

    @Test
    fun notAListIsAnError() {
        assertThrows(IOException::class.java) { LibreSpeedDirectory.parseServers("<html>") }
        assertThrows(IOException::class.java) { LibreSpeedDirectory.parseServers("{}") }
    }
}
