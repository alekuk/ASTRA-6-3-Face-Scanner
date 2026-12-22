@file:OptIn(ExperimentalEncodingApi::class)

package com.astra.facescanner.openai

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class AstraException(val code: String?, message: String) : Exception(message)

/**
 * Sends one camera snapshot to GPT-6.3 Astra through the Responses API. The same request works
 * with a ChatGPT plan token and with an API key, so it keeps to what plan usage allows:
 * streaming, no server-side storage, no output limit or sampling settings.
 */
class AstraClient(private val apiBase: String = "https://api.openai.com/v1") {

    internal fun requestBody(jpeg: ByteArray): JSONObject {
        val content = JSONArray()
            .put(JSONObject().put("type", "input_text").put("text", QUESTION))
            .put(
                JSONObject().put("type", "input_image")
                    .put("image_url", "data:image/jpeg;base64," + Base64.encode(jpeg))
                    .put("detail", "high"),
            )
        return JSONObject()
            .put("model", MODEL)
            .put("instructions", INSTRUCTIONS)
            .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .put("reasoning", JSONObject().put("effort", "low"))
            .put("store", false)
            .put("stream", true)
    }

    /** Blocks until the answer is complete; [onText] receives the text received so far. */
    fun describe(bearer: String, usingPlan: Boolean, jpeg: ByteArray, onText: (String) -> Unit): String {
        val connection = Http.connect(
            "$apiBase/responses", "POST",
            mapOf(
                "Authorization" to "Bearer $bearer",
                "Content-Type" to "application/json",
                "Accept" to "text/event-stream",
                "Accept-Encoding" to "identity", // compression would delay the stream
            ),
            readTimeoutMs = 180_000,
        )
        try {
            connection.doOutput = true
            connection.outputStream.use { it.write(requestBody(jpeg).toString().toByteArray()) }
            val status = connection.responseCode
            if (status != 200) {
                val body = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw failure(status, runCatching { JSONObject(body) }.getOrNull(), usingPlan)
            }
            return connection.inputStream.bufferedReader().use { readStream(it, usingPlan, onText) }
        } finally {
            connection.disconnect()
        }
    }

    /** Only `response.completed` means success; a stream can fail after it started. */
    private fun readStream(reader: BufferedReader, usingPlan: Boolean, onText: (String) -> Unit): String {
        val answer = StringBuilder()
        while (true) {
            val line = reader.readLine() ?: break
            if (!line.startsWith("data:")) continue
            val event = runCatching { JSONObject(line.substring(5).trim()) }.getOrNull() ?: continue
            when (event.stringOrNull("type")) {
                "response.output_text.delta", "response.refusal.delta" -> {
                    answer.append(event.stringOrNull("delta").orEmpty())
                    onText(answer.toString())
                }
                "response.completed" -> {
                    if (answer.isBlank()) throw AstraException("empty_response", "Astra прислала пустой ответ.")
                    return answer.toString()
                }
                "response.failed" -> throw failure(200, event.optJSONObject("response"), usingPlan)
                "response.incomplete" ->
                    throw AstraException("incomplete", "Ответ оборвался. Попробуйте ещё раз.")
                "error" -> throw failure(200, event, usingPlan)
            }
        }
        throw AstraException("stream_interrupted", "Связь прервалась до конца ответа.")
    }

    private fun failure(status: Int, body: JSONObject?, usingPlan: Boolean): AstraException {
        // Errors arrive as {"error": {…}}, {"detail": {…}} or with the fields at the top level.
        val detail = body?.optJSONObject("error") ?: body?.optJSONObject("detail") ?: body
        val code = detail?.stringOrNull("code")
        val message = when {
            code == "subscription_sharing_user_not_eligible" ->
                "Ваш план ChatGPT не даёт тратить лимит в приложениях. Для Astra нужен Plus, Pro или Business, либо API-ключ."
            code == USAGE_LIMIT -> "Достигнут лимит плана ChatGPT или лимит для этого приложения."
            code == "subscription_sharing_usage_unavailable" || code == "subscription_sharing_user_unavailable" ->
                "ChatGPT временно не может проверить лимит. Повторите позже."
            code == "insufficient_quota" ->
                "На API-счёте нет денег или исчерпана квота. Проверьте оплату на platform.openai.com."
            code == "model_not_found" -> "GPT-6.3 Astra недоступна для этого подключения."
            code == "invalid_api_key" || (status == 401 && !usingPlan) -> "OpenAI не принял API-ключ."
            status == 401 -> "OpenAI не принял вход. Выйдите из ChatGPT и войдите снова."
            status == 403 -> "OpenAI запретил запрос: проверьте права аккаунта или ключа и регион."
            status == 429 -> "Слишком много запросов. Подождите немного."
            status >= 500 -> "Сервис OpenAI временно недоступен."
            else -> "OpenAI отклонил запрос."
        }
        val diagnostics = listOfNotNull(code, status.takeIf { it != 200 }?.toString()).joinToString(", ")
        return AstraException(code, if (diagnostics.isEmpty()) message else "$message ($diagnostics)")
    }

    companion object {
        const val MODEL = "gpt-6.3-astra"
        const val USAGE_LIMIT = "subscription_sharing_usage_limit_exceeded"
        const val QUESTION = "Опиши, что видно на этом снимке."

        // Keeps the answer to what is visible, in line with OpenAI's rules on photos of people.
        const val INSTRUCTIONS =
            "Ты помощник в приложении, которое показывает пользователю его снимок с фронтальной камеры. " +
                "Ответь по-русски в 3–5 коротких предложениях обычным текстом без разметки: выражение лица " +
                "(например, есть ли улыбка), открыты ли глаза, поворот головы, освещение и качество кадра. " +
                "Описывай только то, что видно. Не пытайся узнать, кто это, и не называй имён. Не делай " +
                "выводов о честности или лжи, здоровье, возрасте, поле, происхождении, расе, религии, " +
                "характере и других личных качествах. Если лица в кадре нет, так и скажи."
    }
}
