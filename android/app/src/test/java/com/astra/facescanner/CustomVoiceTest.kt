package com.astra.facescanner

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomVoiceTest {
    @Test
    fun buildsRequestsAndReadsAudio() {
        val design = JSONObject(CustomVoice.designRequest(CustomVoice.description(1, "ниже")))
        assertTrue(design.getBoolean("store"))
        assertTrue(design.getJSONObject("voice").getJSONObject("prompted").getString("input").contains("Georgian"))
        val speak = JSONObject(CustomVoice.speakRequest("voice_1", "Салам", true))
        assertEquals("voice_1", speak.getJSONObject("generation_config").getJSONArray("speech_config").getJSONObject(0).getString("voice"))
        assertEquals("AAA=", CustomVoice.streamAudio("""data: {"event_type":"step.delta","delta":{"type":"audio","data":"AAA="}}"""))
        assertNull(CustomVoice.streamAudio("event: step.delta"))
        assertEquals("BBB=", CustomVoice.replyAudio("""{"steps":[{"type":"model_output","content":[{"type":"audio","data":"BBB="}]}]}"""))
    }

    @Test
    fun splitsSpeechIntoSentences() {
        val sentences = Sentences()
        assertTrue(sentences.add("Вах! Дорогой мой, как ты сего").isEmpty())
        assertEquals(listOf("Вах! Дорогой мой, как ты сегодня?"), sentences.add("дня? Расска"))
        sentences.add("жи")
        assertEquals("Расскажи", sentences.flush())
        assertNull(sentences.flush())
    }
}
