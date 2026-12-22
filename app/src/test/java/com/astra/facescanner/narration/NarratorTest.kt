package com.astra.facescanner.narration

import com.astra.facescanner.narration.Narrator.Reply.Comment
import com.astra.facescanner.narration.Narrator.Reply.Failure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NarratorTest {
    /** A clock, camera, Astra and voice that the test drives by hand. */
    private class FakeHost : Narrator.Host {
        private var time = 0L
        private val tasks = mutableListOf<Pair<Long, () -> Unit>>()
        var frame: ByteArray? = byteArrayOf(1)
        var captures = 0
        val asked = mutableListOf<List<String>>() // the earlier remarks sent with each question
        private var answer: ((Narrator.Reply) -> Unit)? = null
        val spoken = mutableListOf<String>()
        var speechDone: () -> Unit = {}
        var stopReason: String? = null
        var stopFatal: Boolean? = null

        override fun schedule(delayMs: Long, action: () -> Unit) {
            tasks.add(time + delayMs to action)
        }

        fun advance(ms: Long) {
            val end = time + ms
            while (true) {
                val next = tasks.filter { it.first <= end }.minByOrNull { it.first } ?: break
                tasks.remove(next)
                time = next.first
                next.second()
            }
            time = end
        }

        override fun now() = time

        override fun capture(done: (ByteArray?) -> Unit) {
            captures++
            done(frame)
        }

        override fun describe(jpeg: ByteArray, earlier: List<String>, done: (Narrator.Reply) -> Unit) {
            asked.add(earlier)
            answer = done
        }

        override fun speak(text: String, done: () -> Unit) {
            spoken.add(text)
            speechDone = done
        }

        override fun stopped(reason: String, fatal: Boolean) {
            stopReason = reason
            stopFatal = fatal
        }

        fun reply(reply: Narrator.Reply) {
            val done = answer!!
            answer = null
            done(reply)
        }
    }

    private val host = FakeHost()
    private val narrator = Narrator(host)

    private fun startAndAsk() {
        narrator.start()
        host.advance(1_500)
    }

    @Test
    fun saysTheAnswerAndThenLooksAgain() {
        narrator.start()
        assertEquals(0, host.asked.size) // the camera is warming up
        host.advance(1_500)
        assertEquals(listOf(emptyList<String>()), host.asked)

        host.reply(Comment("раз"))
        assertEquals(listOf("раз"), host.spoken)
        host.advance(20_000) // nothing new while it is still speaking
        assertEquals(1, host.asked.size)

        host.speechDone()
        host.advance(5_999)
        assertEquals(1, host.asked.size)
        host.advance(1)
        assertEquals(listOf("раз"), host.asked[1])

        host.advance(120_000) // the timeout for the finished speech must not ask again
        assertEquals(2, host.asked.size)
    }

    @Test
    fun goesOnWhenTheVoiceNeverReportsBack() {
        startAndAsk()
        host.reply(Comment("раз"))
        host.advance(60_000 + 6_000)
        assertEquals(2, host.asked.size)
        host.speechDone() // too late: must not start a second loop
        host.advance(10_000)
        assertEquals(2, host.asked.size)
    }

    @Test
    fun remembersTheLastThreeRemarks() {
        startAndAsk()
        for (text in listOf("1", "2", "3", "4")) {
            host.reply(Comment(text))
            host.speechDone()
            host.advance(6_000)
        }
        assertEquals(listOf("2", "3", "4"), host.asked.last())
    }

    @Test
    fun ignoresAnswersThatArriveAfterStop() {
        startAndAsk()
        narrator.stop()
        host.reply(Comment("поздно"))
        host.advance(120_000)

        assertTrue(host.spoken.isEmpty())
        assertEquals(1, host.asked.size)
        assertNull(host.stopReason)
    }

    @Test
    fun doesNotRunTwoLoopsAfterARestart() {
        narrator.start()
        narrator.stop()
        narrator.start()
        host.advance(1_500)
        assertEquals(1, host.asked.size)
    }

    @Test
    fun givesUpAfterThreeFailuresInARow() {
        startAndAsk()
        repeat(2) {
            host.reply(Failure("нет связи", fatal = false))
            host.advance(10_000)
        }
        host.reply(Comment("снова"))
        host.speechDone()
        host.advance(6_000)
        repeat(2) { // the success reset the count
            host.reply(Failure("нет связи", fatal = false))
            host.advance(10_000)
        }
        assertTrue(narrator.running)
        host.reply(Failure("нет связи", fatal = false))

        assertEquals("нет связи", host.stopReason)
        assertEquals(false, host.stopFatal)
        assertEquals(false, narrator.running)
    }

    @Test
    fun aPermanentErrorStopsAtOnce() {
        startAndAsk()
        host.reply(Failure("лимит", fatal = true))
        host.advance(120_000)

        assertEquals("лимит", host.stopReason)
        assertEquals(true, host.stopFatal)
        assertEquals(1, host.asked.size)
    }

    @Test
    fun aMissingFrameIsRetried() {
        host.frame = null
        startAndAsk()
        host.advance(10_000)
        assertEquals(2, host.captures)
        assertEquals(0, host.asked.size)
    }

    @Test
    fun stopsByItselfAfterTenMinutes() {
        startAndAsk()
        while (narrator.running) {
            host.reply(Comment("ещё"))
            host.speechDone()
            host.advance(6_000)
        }
        assertEquals(100, host.asked.size) // 10 minutes at one remark per 6 s
        assertTrue(host.stopReason!!.contains("10 минут"))
        assertEquals(false, host.stopFatal)
    }
}
