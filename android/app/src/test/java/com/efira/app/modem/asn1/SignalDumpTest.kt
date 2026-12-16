package com.efira.app.modem.asn1

import com.efira.app.modem.log.LogFormat
import com.efira.app.modem.log.SignalRecord
import com.efira.app.modem.qc.L3Message
import com.efira.app.modem.qc.L3Stream
import com.efira.app.modem.qc.QcDecode
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * A tool, not a test: skipped unless SIG_DUMP names a folder of .mlog logs. Writes each log's signalling messages
 * with their extracted facts to <log>.facts.txt beside it (plus each decoded tree when SIG_TREES is set).
 */
class SignalDumpTest {
    @Test
    fun dump() {
        val dir = System.getenv("SIG_DUMP")
        assumeTrue(dir != null)
        val trees = System.getenv("SIG_TREES") != null
        val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }
        for (file in File(dir!!).listFiles { f -> f.name.endsWith(".mlog") }!!.sorted()) {
            val opened = LogFormat.open(file)
            val stream = L3Stream()
            val facts = MessageFacts()
            var last: Pair<L3Message, AsnNode?>? = null
            fun decode(message: L3Message): AsnNode? {
                last?.takeIf { it.first === message }?.let { return it.second }
                return runCatching { decoder.decode(message) }.getOrNull().also { last = message to it }
            }
            val started = System.nanoTime()
            var count = 0
            File(file.path + ".facts.txt").printWriter().use { out ->
                for (chunk in opened.chunks) for (record in runCatching { LogFormat.records(file, chunk) }.getOrDefault(emptyList())) {
                    if (record !is SignalRecord) continue
                    val message = QcDecode.log(record.raw, stream) as? L3Message ?: continue
                    count++
                    val found = facts.of(message, ::decode)
                    if (found.isNotEmpty()) out.println("#${message.number} ${message.layer} ${message.uplink} | ${message.name} => ${found.joinToString(" | ")}")
                    if (trees) decode(message)?.let { out.println(it.text().prependIndent("    ")) }
                }
                out.println("== $count messages, facts in ${(System.nanoTime() - started) / 1_000_000} ms")
            }
        }
    }
}
