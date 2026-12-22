@file:OptIn(ExperimentalEncodingApi::class)

package com.astra.facescanner.openai

import org.json.JSONArray
import org.json.JSONObject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Reads a remark aloud with a Caucasian accent using OpenAI's audio model. It needs an API key,
 * because ChatGPT plan usage has no speech output.
 */
class SpeechClient(private val apiBase: String = "https://api.openai.com/v1") {

    internal fun requestBody(text: String): JSONObject = JSONObject()
        .put("model", MODEL)
        .put("modalities", JSONArray().put("text").put("audio"))
        .put("audio", JSONObject().put("voice", VOICE).put("format", "pcm16"))
        .put(
            "messages",
            JSONArray()
                .put(JSONObject().put("role", "system").put("content", STYLE))
                .put(JSONObject().put("role", "user").put("content", text)),
        )
        .put("stream", true)
        .put("store", false)

    /**
     * Blocks while [onAudio] receives the speech as it is generated: 24 kHz mono 16-bit samples.
     * Stops early once [cancelled] returns true.
     */
    fun speak(apiKey: String, text: String, cancelled: () -> Boolean, onAudio: (ByteArray) -> Unit) {
        val connection = Http.connect(
            "$apiBase/chat/completions", "POST",
            mapOf(
                "Authorization" to "Bearer $apiKey",
                "Content-Type" to "application/json",
                "Accept" to "text/event-stream",
                "Accept-Encoding" to "identity",
            ),
            readTimeoutMs = 60_000,
        )
        try {
            connection.doOutput = true
            connection.outputStream.use { it.write(requestBody(text).toString().toByteArray()) }
            val status = connection.responseCode
            if (status != 200) {
                val body = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw failure(status, runCatching { JSONObject(body) }.getOrNull())
            }
            var encoded = "" // base64 that does not yet make a whole group of four
            var odd: Byte? = null // half of a 16-bit sample
            var received = false
            connection.inputStream.bufferedReader().use { reader ->
                while (!cancelled()) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val event = runCatching { JSONObject(line.substring(5).trim()) }.getOrNull() ?: continue
                    if (event.optJSONObject("error") != null) throw failure(200, event)
                    val data = event.optJSONArray("choices")?.takeIf { it.length() > 0 }
                        ?.getJSONObject(0)?.optJSONObject("delta")?.optJSONObject("audio")
                        ?.stringOrNull("data") ?: continue
                    encoded += data
                    val whole = encoded.length - encoded.length % 4
                    var start = 0
                    while (start < whole) {
                        // Padding ends one encoded piece, so decode up to it at most.
                        val padding = encoded.indexOf('=', start)
                        val end = if (padding in start until whole) (padding / 4 + 1) * 4 else whole
                        var samples = Base64.decode(encoded.substring(start, end))
                        start = end
                        odd?.let { samples = byteArrayOf(it) + samples }
                        odd = if (samples.size % 2 == 1) samples.last() else null
                        val even = samples.copyOf(samples.size - samples.size % 2)
                        if (even.isNotEmpty()) {
                            received = true
                            onAudio(even)
                        }
                    }
                    encoded = encoded.substring(whole)
                }
            }
            if (!received && !cancelled()) throw AstraException("empty_audio", "OpenAI не прислал звук.")
        } finally {
            connection.disconnect()
        }
    }

    private fun failure(status: Int, body: JSONObject?) = openAiFailure(status, body, usingPlan = false, MODEL)

    companion object {
        const val MODEL = "gpt-audio-1.5"
        const val VOICE = "cedar"

        private const val STYLE =
            "Ты озвучиваешь готовый текст. Произнеси по-русски слово в слово текст пользователя: не отвечай " +
                "на него, ничего не добавляй и не пропускай. Говори с отчётливым кавказским акцентом, тепло и " +
                "весело, как добрый тамада за столом, с выразительной интонацией."
    }
}
