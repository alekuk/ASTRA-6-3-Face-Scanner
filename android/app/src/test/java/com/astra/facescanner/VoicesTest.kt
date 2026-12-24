package com.astra.facescanner

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicesTest {
    @Test
    fun keepsMaleCaucasianAndRussianVoices() {
        val (found, next) = Voices.parseLibrary("""{"voices":[
            {"id":"a","gender":"male","language_code":"ru-RU"},
            {"id":"b","gender":"female","language_code":"ka-GE"},
            {"id":"c","gender":"male","languageCode":"ka-GE"},
            {"id":"d","gender":"male","language_code":"en-US"}],"next_page_token":"n"}""")
        assertEquals(listOf("c", "a"), found.sortedBy { it.rank }.map { it.id })
        assertEquals("n", next)
    }

    @Test
    fun setsLanguageAndVoiceOnlyWhereSupported() {
        fun speech(model: String) = JSONObject(LiveProtocol.setup(model, "p", JSONArray(), "lib-1", true))
            .getJSONObject("setup").getJSONObject("generationConfig").getJSONObject("speechConfig")
        val new = speech("models/gemini-4-live")
        assertEquals("ru-RU", new.getString("languageCode"))
        assertEquals("lib-1", new.getJSONObject("voiceConfig").getString("voice"))
        val old = speech("models/gemini-3.1-flash-live-preview")
        assertTrue(!old.has("languageCode"))
        assertEquals("Charon", old.getJSONObject("voiceConfig").getJSONObject("prebuiltVoiceConfig").getString("voiceName"))
        assertTrue(Voices.accentPrompt(1).contains("грузинским"))
        assertEquals(8, Voices.ACCENTS.size)
        assertTrue(Voices.accentPrompt(6).contains("лётчик") && CustomVoice.description(6, "").contains("Georgian"))
        assertTrue(Voices.accentPrompt(7).contains("шофёр") && CustomVoice.description(7, "").contains("Armenian"))
    }
}
