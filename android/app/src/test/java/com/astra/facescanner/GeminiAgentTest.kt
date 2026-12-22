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
        val agent = GeminiAgent({ body ->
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
        val agent = GeminiAgent({ calls++; model("""[{"functionCall":{"name":"get_current_time"}}]""") })
        assertThrows(IOException::class.java) { agent.reply(emptyList(), "время", null) }
        assertEquals(5, calls)
    }

    @Test
    fun explainsBadKey() {
        val agent = GeminiAgent({ HttpReply(400, """{"error":{"message":"API key not valid."}}""") })
        val error = assertThrows(IOException::class.java) { agent.reply(emptyList(), "привет", null) }
        assertTrue(error.message!!.contains("Проверьте ключ"))
    }
}
