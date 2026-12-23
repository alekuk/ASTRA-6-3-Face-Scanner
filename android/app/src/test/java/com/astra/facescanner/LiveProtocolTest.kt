package com.astra.facescanner

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveProtocolTest {
    @Test
    fun picksVoiceModelsNewestFlashFirst() {
        fun model(name: String, method: String = "bidiGenerateContent") =
            """{"name":"models/$name","supportedGenerationMethods":["$method"]}"""
        val list = listOf(
            model("gemini-2.5-flash-native-audio-preview"), model("gemini-3.1-flash-live-preview"),
            model("gemini-3.5-live-translate-preview"), model("gemini-9-flash", "generateContent")
        ).joinToString(",")
        assertEquals(
            listOf("models/gemini-3.1-flash-live-preview", "models/gemini-2.5-flash-native-audio-preview"),
            LiveProtocol.pickLiveModels(JSONObject("""{"models":[$list]}"""))
        )
    }

    @Test
    fun parsesAudioTranscriptAndToolCall() {
        val event = LiveProtocol.parse(
            """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"data":"AAA="}}]},"outputTranscription":{"text":"Привет"}},
               "toolCall":{"functionCalls":[{"id":"1","name":"get_current_time","args":{}}]}}"""
        )
        assertEquals(listOf("AAA="), event.audio)
        assertEquals("Привет", event.said)
        val reply = LiveProtocol.toolResponse(listOf(event.toolCalls[0] to JSONObject().put("now", "x")))
        assertTrue(reply.contains("\"functionResponses\""))
        assertTrue(reply.contains("\"id\":\"1\""))
    }

    @Test
    fun buildsVideoAndTextMessages() {
        val video = JSONObject(LiveProtocol.video("abc")).getJSONObject("realtimeInput").getJSONObject("video")
        assertEquals("image/jpeg", video.getString("mimeType"))
        assertEquals("x", JSONObject(LiveProtocol.text("x")).getJSONObject("realtimeInput").getString("text"))
    }

    @Test
    fun setupAsksForFixedMaleVoice() {
        val setup = JSONObject(LiveProtocol.setup("models/x", "p", org.json.JSONArray())).getJSONObject("setup")
        val voice = setup.getJSONObject("generationConfig").getJSONObject("speechConfig")
            .getJSONObject("voiceConfig").getJSONObject("prebuiltVoiceConfig")
        assertEquals("Charon", voice.getString("voiceName"))
    }
}
