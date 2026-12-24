package com.astra.facescanner

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Свой голос: Google создаёт его по описанию (Voice Design), а TTS озвучивает им ответы. */
object CustomVoice {
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    private const val DESIGN_MODEL = "gemini-3.8-flash-tts"
    // Быстрая модель: в разговоре важна задержка.
    private const val SPEAK_MODEL = "gemini-3.8-flash-lite-tts"
    private val ACCENTS = listOf("Caucasian", "Georgian", "Armenian", "Azerbaijani", "Dagestani", "Chechen", "soft Georgian", "Armenian")
    val client = OkHttpClient.Builder().readTimeout(90, TimeUnit.SECONDS).build()

    private val PILOT = "A man about forty from a Georgian mountain village, speaking Russian with a noticeable soft Georgian accent. " +
        "Warm velvety baritone with a slight rasp, guttural consonants, melodic unhurried intonation, dignified, sincere, smiling."
    private val DRIVER = "A man about forty-five from a small Armenian town, speaking Russian with a strong Armenian accent. " +
        "Thick low slightly nasal voice, guttural kh, rolled r, sing-song questioning intonation, deliberate with pauses, good-natured and dryly funny."

    fun description(accent: Int, wishes: String): String {
        val extra = if (wishes.isBlank()) "" else " Additional wishes: ${wishes.trim()}"
        if (accent == 6) return PILOT + extra
        if (accent == 7) return DRIVER + extra
        val kind = ACCENTS.getOrElse(accent) { ACCENTS[0] }
        return "A man in his forties born and raised in the Caucasus, speaking Russian with a strong, unmistakable $kind accent. " +
            "Deep, warm, chesty baritone with a slight rasp. Guttural consonants, hardened soft consonants, clearly pronounced " +
            "unstressed vowels, melodic intonation that rises before the end of a phrase, unhurried and hospitable delivery." + extra
    }

    fun designRequest(description: String): String = JSONObject().put("store", true).put(
        "voice", JSONObject().put("model", DESIGN_MODEL).put("type", "prompted").put("display_name", "ASTRA")
            .put("gender", "male").put("language_code", "ru-RU")
            .put("prompted", JSONObject().put("input", description))
    ).toString()

    fun speakRequest(voice: String, text: String, stream: Boolean): String {
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", text))
        val format = JSONObject().put("type", "audio")
        if (stream) format.put("mime_type", "audio/l16")
        val request = JSONObject().put("model", SPEAK_MODEL)
            .put("input", JSONArray().put(JSONObject().put("type", "user_input").put("content", content)))
            .put("response_format", format)
            .put("generation_config", JSONObject().put("speech_config", JSONArray().put(JSONObject().put("voice", voice))))
        if (stream) request.put("stream", true)
        return request.toString()
    }

    /** Кусок звука из строки потока (SSE) или null. */
    fun streamAudio(line: String): String? {
        if (!line.startsWith("data:")) return null
        val event = runCatching { JSONObject(line.substring(5).trim()) }.getOrNull() ?: return null
        val delta = event.optJSONObject("delta") ?: return null
        return if (delta.optString("type") == "audio") delta.optString("data").ifEmpty { null } else null
    }

    /** Звук из обычного (не потокового) ответа. */
    fun replyAudio(body: String): String? {
        val steps = JSONObject(body).optJSONArray("steps") ?: return null
        var found: String? = null
        for (i in 0 until steps.length()) {
            val content = steps.getJSONObject(i).optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val part = content.getJSONObject(j)
                if (part.optString("type") == "audio") found = part.optString("data").ifEmpty { null }
            }
        }
        return found
    }

    private fun request(path: String, apiKey: String) =
        Request.Builder().url(BASE + path).header("x-goog-api-key", apiKey)

    private fun body(json: String) = json.toRequestBody("application/json".toMediaType())

    private fun error(code: Int, body: String): IOException {
        val detail = runCatching { JSONObject(body).getJSONObject("error").optString("message") }.getOrDefault("")
        return IOException("ошибка $code. $detail".take(300))
    }

    private fun send(request: Request): String = client.newCall(request).execute().use {
        val text = it.body?.string().orEmpty()
        if (!it.isSuccessful) throw error(it.code, text)
        text
    }

    /** Долгие операции: вызывать не из UI-потока. */
    fun design(apiKey: String, description: String): String =
        JSONObject(send(request("/voices", apiKey).post(body(designRequest(description))).build())).getString("id")

    fun delete(apiKey: String, voice: String) {
        send(request("/voices/$voice", apiKey).delete().build())
    }

    /** WAV с пробной фразой. */
    fun sample(apiKey: String, voice: String, text: String): String =
        replyAudio(send(request("/interactions", apiKey).post(body(speakRequest(voice, text, false))).build()))
            ?: throw IOException("Google не вернул звук.")

    fun speakCall(apiKey: String, voice: String, text: String): Call =
        client.newCall(request("/interactions", apiKey).post(body(speakRequest(voice, text, true))).build())

    /** Отдаёт звук кусками по мере синтеза; пока keep() возвращает true. */
    fun speak(call: Call, keep: () -> Boolean, chunk: (String) -> Unit) {
        call.execute().use {
            if (!it.isSuccessful) throw error(it.code, it.body?.string().orEmpty())
            val source = it.body?.source() ?: throw IOException("пустой ответ")
            var heard = false
            while (keep()) {
                val line = source.readUtf8Line() ?: break
                streamAudio(line)?.let { data -> heard = true; chunk(data) }
            }
            if (!heard && keep()) throw IOException("Google не вернул звук.")
        }
    }
}

/** Собирает расшифровку речи в предложения, чтобы озвучивать по мере поступления. */
class Sentences {
    private val text = StringBuilder()
    private val end = Regex("[.!?…]+[»\")]*\\s")

    fun add(part: String): List<String> {
        text.append(part)
        val ready = mutableListOf<String>()
        while (true) {
            // Слишком короткие куски склеиваются, чтобы речь не рвалась.
            val match = end.findAll(text).firstOrNull { it.range.last >= 25 } ?: break
            ready.add(text.substring(0, match.range.last + 1).trim())
            text.delete(0, match.range.last + 1)
        }
        return ready
    }

    fun flush(): String? = text.toString().trim().also { text.clear() }.ifEmpty { null }

    fun clear() {
        text.clear()
    }
}
