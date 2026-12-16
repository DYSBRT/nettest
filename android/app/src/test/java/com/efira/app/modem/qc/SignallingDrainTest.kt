package com.efira.app.modem.qc

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Helper signalling read until empty: a burst arrives whole in one round, as long as the ring held it. */
class SignallingDrainTest {
    /** The helper's ring as `write_l3` (diag_keep.h) serves it: 192 kept, 48 per reply, "last" the last one served. */
    private class Helper(private val ring: Int = 192, private val perReply: Int = 48) {
        var written = 0L
        var asked = 0

        /** Written while the app reads: [whileRead] more after each reply. */
        var whileRead = 0

        fun write(count: Int) {
            written += count
        }

        fun reply(since: Long): JSONObject {
            asked++
            val first = if (written > ring) written - ring + 1 else 1
            var from = maxOf(since + 1, first)
            if (since > written) from = first
            val msgs = JSONArray()
            var upto = from - 1
            var n = from
            while (n <= written && msgs.length() < perReply) {
                msgs.put(JSONObject().put("n", n).put("t", 1_000 + n).put("sim", 1).put("code", 0xB0C0).put("hex", "0102"))
                upto = n
                n++
            }
            val answer = JSONObject().put("ok", true).put("msgs", msgs).put("last", upto)
            written += whileRead
            return answer
        }
    }

    private fun numbers(drained: SignallingDrain.Drained) = drained.logs.map { it.number }

    @Test
    fun aBurstOverOneReplyComesWholeInOneRound() {
        val helper = Helper()
        helper.write(150)
        val drained = SignallingDrain.drain(0, helper::reply)!!
        assertEquals((1L..150L).toList(), numbers(drained))
        assertEquals(150L, drained.last)
        assertEquals(0L, drained.overwritten)
        assertEquals(4, helper.asked)
    }

    @Test
    fun aQuietRoundIsOneRequest() {
        val helper = Helper()
        helper.write(30)
        val first = SignallingDrain.drain(0, helper::reply)!!
        assertEquals(1, helper.asked)
        helper.write(5)
        val second = SignallingDrain.drain(first.last, helper::reply)!!
        assertEquals((31L..35L).toList(), numbers(second))
        assertEquals(2, helper.asked)
        val none = SignallingDrain.drain(second.last, helper::reply)!!
        assertEquals(emptyList<Long>(), numbers(none))
        assertEquals(35L, none.last)
    }

    /** A full reply may be the last: the next one is empty and ends the round. */
    @Test
    fun exactlyOneFullReplyAsksOnceMore() {
        val helper = Helper()
        helper.write(48)
        val drained = SignallingDrain.drain(0, helper::reply)!!
        assertEquals((1L..48L).toList(), numbers(drained))
        assertEquals(2, helper.asked)
    }

    @Test
    fun whatTheRingWroteOverIsCounted() {
        val helper = Helper()
        helper.write(20)
        val first = SignallingDrain.drain(0, helper::reply)!!
        helper.write(300)
        val drained = SignallingDrain.drain(first.last, helper::reply)!!
        assertEquals((129L..320L).toList(), numbers(drained))
        assertEquals(108L, drained.overwritten)
        assertEquals(320L, drained.last)
    }

    /** A restarted helper counts from 1 again: what it returns is read, and nothing counts as lost. */
    @Test
    fun aNewHelperIsNoLoss() {
        val helper = Helper()
        helper.write(10)
        val drained = SignallingDrain.drain(5_000, helper::reply)!!
        assertEquals((1L..10L).toList(), numbers(drained))
        assertEquals(0L, drained.overwritten)
        assertEquals(10L, drained.last)
    }

    /** A modem writing as fast as it is read doesn't stall the round: the rest waits for the next. */
    @Test
    fun aHelperThatNeverRunsDryStopsAfterSoManyReplies() {
        val helper = Helper()
        helper.write(48)
        helper.whileRead = 48
        val drained = SignallingDrain.drain(0, helper::reply)!!
        assertEquals(SignallingDrain.REPLIES, helper.asked)
        assertEquals((1L..SignallingDrain.REPLIES * 48L).toList(), numbers(drained))
        assertEquals(0L, drained.overwritten)
    }

    @Test
    fun aRefusalIsNoReading() {
        assertNull(SignallingDrain.drain(0) { JSONObject().put("ok", false).put("error", "no logs") })
    }

    /** Refused after a reply was read: the read part is kept and the number advances only that far. */
    @Test
    fun aRefusalLaterKeepsWhatCame() {
        val helper = Helper()
        helper.write(100)
        var calls = 0
        val drained = SignallingDrain.drain(0) { since -> if (calls++ == 0) helper.reply(since) else JSONObject().put("ok", false) }!!
        assertEquals((1L..48L).toList(), numbers(drained))
        assertEquals(48L, drained.last)
    }
}
