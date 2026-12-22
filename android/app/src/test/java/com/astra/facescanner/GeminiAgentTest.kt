package com.astra.facescanner

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class GeminiAgentTest {
    private fun model(parts: String) =
        HttpReply(200, """{"candidates":[{"content":{"role":"model","parts":$parts}}]}""")

    @Test
    fun callsToolThenAnswers() {
        val requests = mutableListOf<JSONObject>()
        val agent = GeminiAgent({ _, body ->
            requests.add(JSONObject(body))
            if (requests.size == 1) model("""[{"functionCall":{"id":"c1","name":"get_face_signals","args":{}},"thoughtSignature":"sig"}]""")
            else model("""[{"text":"Вы улыбаетесь."}]""")
        })

        val answer = agent.reply(emptyList(), "Я улыбаюсь?", JSONObject().put("smile", 91))

        assertEquals("Вы улыбаетесь.", answer)
        val contents = requests[1].getJSONArray("contents")
        assertEquals("sig", contents.getJSONObject(1).getJSONArray("parts").getJSONObject(0).getString("thoughtSignature"))
        val result = contents.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("c1", result.getString("id"))
        assertEquals(91, result.getJSONObject("response").getInt("smile"))
    }

    @Test
    fun stopsEndlessToolLoop() {
        var calls = 0
        val agent = GeminiAgent({ _, _ -> calls++; model("""[{"functionCall":{"name":"get_current_time"}}]""") })
        assertThrows(IOException::class.java) { agent.reply(emptyList(), "время", null) }
        assertEquals(GeminiAgent.MAX_STEPS, calls)
    }

    @Test
    fun explainsBadKey() {
        val agent = GeminiAgent({ _, _ -> HttpReply(400, """{"error":{"message":"API key not valid."}}""") })
        val error = assertThrows(IOException::class.java) { agent.reply(emptyList(), "привет", null) }
        assertTrue(error.message!!.contains("Проверьте ключ"))
    }

    private val overloaded = HttpReply(503, """{"error":{"message":"high demand"}}""")

    @Test
    fun retriesThenFallsBackToAnotherModel() {
        val used = mutableListOf<String>()
        val pauses = mutableListOf<Long>()
        val agent = GeminiAgent(
            { name, _ -> used.add(name); if (name == "main") overloaded else model("""[{"text":"Привет!"}]""") },
            "main",
            pause = { pauses.add(it) }
        )
        assertEquals("Привет!", agent.reply(emptyList(), "привет", null))
        assertEquals(listOf("main", "main", "main", "gemini-3.7-flash"), used)
        assertEquals(listOf(2_000L, 5_000L), pauses)
    }

    @Test
    fun reportsOverloadWhenFallbacksUnavailable() {
        val agent = GeminiAgent(
            { name, _ -> if (name == "main") overloaded else HttpReply(404, "{}") },
            "main",
            pause = {}
        )
        val error = assertThrows(IOException::class.java) { agent.reply(emptyList(), "привет", null) }
        assertTrue(error.message!!.contains("перегружены"))
    }
}
