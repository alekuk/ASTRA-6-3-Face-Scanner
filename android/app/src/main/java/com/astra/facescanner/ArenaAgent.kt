package com.astra.facescanner

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Тот же агент, но через Arena API (формат OpenAI Chat Completions). Только текст. */
class ArenaAgent(
    private val post: (body: String) -> HttpReply,
    private val model: String,
    private val device: ((String, JSONObject?) -> JSONObject)? = null,
    private val notes: String = "",
    private val pause: (Long) -> Unit = { Thread.sleep(it) }
) {
    companion object {
        const val BASE_URL = "https://api.arena.ai/v1"

        /** Имена моделей из ответа GET /models. */
        fun models(body: String): List<String> {
            val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
            return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id")?.ifEmpty { null } }.sorted()
        }

        /** Объявления инструментов Gemini в формате OpenAI. */
        fun tools(): JSONArray {
            val functions = GeminiAgent.tools().getJSONObject(0).getJSONArray("functionDeclarations")
            val result = JSONArray()
            for (i in 0 until functions.length()) {
                val function = functions.getJSONObject(i)
                val parameters = function.optJSONObject("parameters")
                    ?: JSONObject().put("type", "OBJECT").put("properties", JSONObject())
                lowerTypes(parameters)
                function.put("parameters", parameters)
                result.put(JSONObject().put("type", "function").put("function", function))
            }
            return result
        }

        private fun lowerTypes(schema: JSONObject) {
            (schema.opt("type") as? String)?.let { schema.put("type", it.lowercase()) }
            schema.keys().asSequence().toList().forEach { key -> (schema.opt(key) as? JSONObject)?.let { lowerTypes(it) } }
        }

        fun describeError(code: Int, body: String): String {
            val detail = runCatching { JSONObject(body).getJSONObject("error").optString("message") }.getOrDefault("")
            val hint = when (code) {
                401 -> "Проверьте ключ Arena в «Настройках»."
                402 -> "Пополните баланс Arena."
                403 -> "Эта модель недоступна для вашего ключа. Проверьте баланс или выберите другую."
                404 -> "Модель не найдена. Выберите другую в «Настройках»."
                429 -> "Слишком много запросов. Попробуйте позже."
                else -> "Ошибка Arena ($code)."
            }
            return if (detail.isEmpty()) hint else "$hint\n$detail"
        }
    }

    private fun message(role: String, content: String) = JSONObject().put("role", role).put("content", content)

    /** history — пары (роль "user"/"model", текст). */
    fun reply(history: List<Pair<String, String>>, text: String, faceSignals: JSONObject?): String {
        val messages = JSONArray().put(message("system", (GeminiAgent.SYSTEM_PROMPT + "\n\n" + notes).trim()))
        history.takeLast(100).forEach { (role, content) ->
            messages.put(message(if (role == "user") "user" else "assistant", content))
        }
        messages.put(message("user", text))

        repeat(GeminiAgent.MAX_STEPS) {
            val request = JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("tools", tools())
                // Arena отклоняет запросы без лимита.
                .put("max_tokens", 4096)
            val response = post(request.toString())
            if (response.code != 200) throw IOException(describeError(response.code, response.body))
            val answer = runCatching {
                JSONObject(response.body).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            }.getOrNull() ?: throw IOException("Arena вернула непонятный ответ.")
            val calls = answer.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) {
                val content = if (answer.isNull("content")) "" else answer.optString("content").trim()
                return content.ifEmpty { throw IOException("Arena вернула пустой ответ.") }
            }
            messages.put(answer)
            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                val function = call.getJSONObject("function")
                val name = function.getString("name")
                val args = runCatching { JSONObject(function.optString("arguments")) }.getOrNull()
                if (name == "screen_action") pause(900)
                val result = GeminiAgent.runTool(name, args, faceSignals, device = device)
                messages.put(message("tool", result.toString()).put("tool_call_id", call.getString("id")))
            }
        }
        throw IOException("Агент превысил лимит шагов.")
    }
}
