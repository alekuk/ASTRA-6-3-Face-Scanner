package com.astra.facescanner

import org.json.JSONArray
import org.json.JSONObject

/** Сообщения Gemini Live API (BidiGenerateContent). Без Android-зависимостей, чтобы тестировать на JVM. */
object LiveProtocol {
    const val INPUT_RATE = 16_000
    const val OUTPUT_RATE = 24_000
    /** Мужской голос из готовых голосов Gemini; задан явно, чтобы не менялся вместе с моделью. */
    const val VOICE = "Charon"

    private const val PREFERRED = "models/gemini-3.8-live"
    // У этих моделей инструменты по умолчанию асинхронные, а приложению нужен порядок «действие — ответ».
    private val ASYNC_BY_DEFAULT = Regex("""gemini-(3\.8-live|4-live|live-1)""")

    class ToolCall(val id: String?, val name: String, val args: JSONObject?)

    class Event(
        val setupComplete: Boolean,
        val audio: List<String>,
        val heard: String,
        val said: String,
        val interrupted: Boolean,
        val turnComplete: Boolean,
        val toolCalls: List<ToolCall>,
        val goAway: Boolean
    )

    /** Модели с голосовым диалогом из ответа ListModels, самые подходящие первыми. */
    fun pickLiveModels(listModels: JSONObject): List<String> {
        val models = listModels.optJSONArray("models") ?: return emptyList()
        val names = (0 until models.length()).map { models.getJSONObject(it) }
            .filter { model ->
                val methods = model.optJSONArray("supportedGenerationMethods") ?: JSONArray()
                (0 until methods.length()).any { methods.getString(it) == "bidiGenerateContent" }
            }
            .map { it.getString("name") }
            .filterNot { name -> listOf("translate", "transcribe", "tts", "duplex", "extended-thinking").any { it in name } }
        val version = Regex("""gemini-(?:live-)?(\d+(?:\.\d+)?)""")
        return names.sortedWith(
            // Рекомендованная Google модель живого разговора: чувствует интонацию.
            compareByDescending<String> { it == PREFERRED }
                .thenByDescending { "flash" in it }
                .thenByDescending { "live" in it || "native-audio" in it }
                .thenByDescending { version.find(it)?.groupValues?.get(1)?.toDouble() ?: 0.0 }
                .thenByDescending { it }
        )
    }

    private fun blocking(model: String, tools: JSONArray): JSONArray {
        if (!ASYNC_BY_DEFAULT.containsMatchIn(model)) return tools
        val copy = JSONArray(tools.toString())
        for (i in 0 until copy.length()) {
            val functions = copy.getJSONObject(i).optJSONArray("functionDeclarations") ?: continue
            for (j in 0 until functions.length()) functions.getJSONObject(j).put("behavior", "BLOCKING")
        }
        return copy
    }

    private fun speech(model: String, voice: String, library: Boolean): JSONObject {
        // Голоса из библиотеки есть не у всех моделей: остальным даём обычный.
        val config = if (library && Voices.supportsLibrary(model)) JSONObject().put("voice", voice)
        else JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", if (library) VOICE else voice))
        val speech = JSONObject().put("voiceConfig", config)
        // Без языка новые модели настроены на американское произношение, и акцент пропадает.
        if (Voices.supportsLanguageCode(model)) speech.put("languageCode", "ru-RU")
        return speech
    }

    fun setup(model: String, systemPrompt: String, tools: JSONArray, voice: String = VOICE, library: Boolean = false): String = JSONObject().put(
        "setup", JSONObject()
            .put("model", model)
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", speech(model, voice, library)))
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("tools", blocking(model, tools))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
    ).toString()

    fun audio(base64Pcm: String): String = JSONObject().put(
        "realtimeInput", JSONObject().put(
            "audio", JSONObject().put("data", base64Pcm).put("mimeType", "audio/pcm;rate=$INPUT_RATE")
        )
    ).toString()

    /** Один кадр камеры (JPEG). API принимает не чаще одного в секунду. */
    fun video(base64Jpeg: String): String = JSONObject().put(
        "realtimeInput", JSONObject().put(
            "video", JSONObject().put("data", base64Jpeg).put("mimeType", "image/jpeg")
        )
    ).toString()

    fun text(text: String): String =
        JSONObject().put("realtimeInput", JSONObject().put("text", text)).toString()

    fun toolResponse(results: List<Pair<ToolCall, JSONObject>>): String {
        val responses = JSONArray()
        results.forEach { (call, result) ->
            val item = JSONObject().put("name", call.name).put("response", result)
            if (call.id != null) item.put("id", call.id)
            responses.put(item)
        }
        return JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)).toString()
    }

    fun parse(message: String): Event {
        val json = JSONObject(message)
        val content = json.optJSONObject("serverContent")
        val parts = content?.optJSONObject("modelTurn")?.optJSONArray("parts") ?: JSONArray()
        val audio = (0 until parts.length()).mapNotNull {
            parts.getJSONObject(it).optJSONObject("inlineData")?.optString("data")?.ifEmpty { null }
        }
        val calls = json.optJSONObject("toolCall")?.optJSONArray("functionCalls") ?: JSONArray()
        return Event(
            setupComplete = json.has("setupComplete"),
            audio = audio,
            heard = content?.optJSONObject("inputTranscription")?.optString("text").orEmpty(),
            said = content?.optJSONObject("outputTranscription")?.optString("text").orEmpty(),
            interrupted = content?.optBoolean("interrupted") == true,
            turnComplete = content?.optBoolean("turnComplete") == true,
            toolCalls = (0 until calls.length()).map {
                val call = calls.getJSONObject(it)
                ToolCall(
                    if (call.has("id")) call.getString("id") else null,
                    call.getString("name"),
                    call.optJSONObject("args")
                )
            },
            goAway = json.has("goAway")
        )
    }
}
