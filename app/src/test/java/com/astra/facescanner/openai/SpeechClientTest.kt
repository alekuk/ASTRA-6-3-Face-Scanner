package com.astra.facescanner.openai

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

class SpeechClientTest {
    private val server = FakeOpenAi()
    private val client = SpeechClient(server.apiBase)
    private val heard = mutableListOf<ByteArray>()

    @After
    fun stop() = server.close()

    private fun stream(vararg pieces: String) {
        val events = pieces.joinToString("") {
            """data: {"choices":[{"delta":{"audio":{"data":"$it"}}}]}""" + "\n\n"
        }
        val start = """data: {"choices":[{"delta":{"role":"assistant"}}]}""" + "\n\n"
        server.handler = { Response(200, start + events + "data: [DONE]\n\n", "text/event-stream") }
    }

    private fun speak(cancelled: () -> Boolean = { false }) =
        client.speak("sk-secret", "Вах, какая улыбка!", cancelled, heard::add)

    private fun sound() = heard.fold(ByteArray(0)) { all, piece -> all + piece }.toList()

    private fun failure(): AstraException {
        try {
            speak()
        } catch (e: AstraException) {
            return e
        }
        fail("expected AstraException")
        throw AssertionError()
    }

    private fun base64(vararg bytes: Int) =
        Base64.getEncoder().encodeToString(ByteArray(bytes.size) { bytes[it].toByte() })

    @Test
    fun asksForTheTextReadWithAnAccent() {
        stream(base64(1, 2))
        speak()

        val request = server.requests.single()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer sk-secret", request.headers["authorization"])
        val body = JSONObject(request.body)
        assertEquals("gpt-audio-1.5", body.getString("model"))
        assertEquals("audio", body.getJSONArray("modalities").getString(1))
        assertEquals("pcm16", body.getJSONObject("audio").getString("format"))
        assertTrue(body.getBoolean("stream"))
        assertFalse(body.getBoolean("store"))
        val messages = body.getJSONArray("messages")
        assertTrue(messages.getJSONObject(0).getString("content").contains("кавказским акцентом"))
        assertEquals("Вах, какая улыбка!", messages.getJSONObject(1).getString("content"))
    }

    @Test
    fun joinsSeparatelyEncodedPieces() {
        // An odd number of bytes splits a sample between pieces.
        stream(base64(1, 2, 3, 4, 5), base64(6, 7), base64(8))
        speak()

        assertEquals((1..8).map { it.toByte() }, sound())
        assertTrue(heard.all { it.size % 2 == 0 })
    }

    @Test
    fun joinsOneEncodedStringSplitAnywhere() {
        val whole = base64(1, 2, 3, 4, 5, 6, 7, 8)
        stream(whole.substring(0, 3), whole.substring(3, 6), whole.substring(6))
        speak()

        assertEquals((1..8).map { it.toByte() }, sound())
    }

    @Test
    fun stopsWhenCancelled() {
        stream(base64(1, 2), base64(3, 4))
        speak(cancelled = { heard.isNotEmpty() })

        assertEquals(listOf<Byte>(1, 2), sound())
    }

    @Test
    fun errorsAreExplained() {
        server.handler = { Response(401, """{"error":{"code":"invalid_api_key","message":"sk-secret"}}""") }
        val key = failure()
        assertTrue(key.message!!.contains("API-ключ"))
        assertFalse(key.message!!.contains("sk-secret"))

        server.handler = { Response(404, """{"error":{"code":"model_not_found"}}""") }
        assertTrue(failure().message!!.contains("gpt-audio-1.5"))

        stream()
        assertEquals("empty_audio", failure().code)
    }
}
