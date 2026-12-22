@file:OptIn(ExperimentalEncodingApi::class)

package com.astra.facescanner.openai

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** [fatal] means that asking again would fail the same way. */
class AstraException(val code: String?, message: String, val fatal: Boolean = false) : Exception(message)

/**
 * Sends one camera frame to GPT-6.3 Astra through the Responses API. The same request works
 * with a ChatGPT plan token and with an API key, so it keeps to what plan usage allows:
 * streaming, no server-side storage, no output limit or sampling settings.
 */
class AstraClient(private val apiBase: String = "https://api.openai.com/v1") {

    /**
     * [live] asks for a short remark while the camera runs. [spellAccent] writes the Caucasian
     * accent into the words, for a voice that cannot add it itself.
     */
    data class Ask(val live: Boolean, val spellAccent: Boolean, val earlier: List<String> = emptyList())

    internal fun requestBody(jpeg: ByteArray, ask: Ask): JSONObject {
        val content = JSONArray()
            .put(JSONObject().put("type", "input_text").put("text", question(ask)))
            .put(
                JSONObject().put("type", "input_image")
                    .put("image_url", "data:image/jpeg;base64," + Base64.encode(jpeg))
                    .put("detail", "high"),
            )
        return JSONObject()
            .put("model", MODEL)
            .put("instructions", instructions(ask))
            .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .put("reasoning", JSONObject().put("effort", "low"))
            .put("store", false)
            .put("stream", true)
    }

    private fun instructions(ask: Ask): String = listOf(
        PERSONA,
        RULES,
        if (ask.live) SHORT else LONG,
        if (ask.spellAccent) SPELL_THE_ACCENT else SPELL_NORMALLY,
    ).joinToString(" ")

    private fun question(ask: Ask): String {
        if (!ask.live) return "Опиши, что видно на этом снимке."
        if (ask.earlier.isEmpty()) return "Что ты сейчас видишь?"
        val said = ask.earlier.joinToString(" ") { "«$it»" }
        return "Что ты сейчас видишь? Ты уже говорил: $said Не повторяйся: заметь новое или что изменилось."
    }

    /** Blocks until the answer is complete; [onText] receives the text received so far. */
    fun describe(bearer: String, usingPlan: Boolean, jpeg: ByteArray, ask: Ask, onText: (String) -> Unit): String {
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
            connection.outputStream.use { it.write(requestBody(jpeg, ask).toString().toByteArray()) }
            val status = connection.responseCode
            if (status != 200) {
                val body = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw openAiFailure(status, runCatching { JSONObject(body) }.getOrNull(), usingPlan)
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
                "response.failed" -> throw openAiFailure(200, event.optJSONObject("response"), usingPlan)
                "response.incomplete" ->
                    throw AstraException("incomplete", "Ответ оборвался. Попробуйте ещё раз.")
                "error" -> throw openAiFailure(200, event, usingPlan)
            }
        }
        throw AstraException("stream_interrupted", "Связь прервалась до конца ответа.")
    }

    companion object {
        const val MODEL = "gpt-6.3-astra"
        const val USAGE_LIMIT = "subscription_sharing_usage_limit_exceeded"

        private const val PERSONA =
            "Ты — весёлый и добрый тамада с Кавказа: смотришь через фронтальную камеру телефона и вслух " +
                "говоришь по-русски, что видишь. Говори с кавказским колоритом: тепло, гостеприимно, с юмором, " +
                "можно «вах», «слушай», «душа моя», «генацвале». Шути по-доброму и никогда не насмехайся ни над " +
                "человеком, ни над народами."

        // Keeps the remarks to what is visible, in line with OpenAI's rules on photos of people.
        private const val RULES =
            "Говори только о том, что видно: что делает человек, выражение лица, жесты, предметы в руках, " +
                "обстановка, свет. Не пытайся узнать, кто это, и не называй имён. Не делай выводов о честности " +
                "или лжи, здоровье, возрасте, поле, происхождении, расе, религии, характере и других личных " +
                "качествах. Не используй слова, из которых следует пол собеседника. Если в кадре никого нет, " +
                "так и скажи. Только обычный текст: без разметки, смайлов и ремарок в скобках."

        private const val SHORT = "Скажи одну-две короткие фразы, не больше 25 слов."
        private const val LONG = "Расскажи в 3–5 коротких предложениях."

        private const val SPELL_THE_ACCENT =
            "Твой текст прочитает обычный синтезатор речи, поэтому передай кавказский акцент самим написанием " +
                "слов, например «слюшай», «харашо», «нэмножко», «панимаешь», «сматри», «красывый», «дэло», " +
                "и вопросом «да?» в конце фразы. Слова должны оставаться понятными."
        private const val SPELL_NORMALLY = "Пиши обычной грамотной орфографией: акцент добавит голос."
    }
}

/** Turns an OpenAI error into a message for the user. Server messages are never shown. */
internal fun openAiFailure(
    status: Int,
    body: JSONObject?,
    usingPlan: Boolean,
    model: String = "GPT-6.3 Astra",
): AstraException {
    // Errors arrive as {"error": {…}}, {"detail": {…}} or with the fields at the top level.
    val detail = body?.optJSONObject("error") ?: body?.optJSONObject("detail") ?: body
    val code = detail?.stringOrNull("code")
    var fatal = status == 400 || status == 401 || status == 403 || status == 404
    fun permanent(message: String): String {
        fatal = true
        return message
    }
    val message = when {
        code == "subscription_sharing_user_not_eligible" ->
            permanent("Ваш план ChatGPT не даёт тратить лимит в приложениях. Для Astra нужен Plus, Pro или Business, либо API-ключ.")
        code == AstraClient.USAGE_LIMIT -> permanent("Достигнут лимит плана ChatGPT или лимит для этого приложения.")
        code == "subscription_sharing_usage_unavailable" || code == "subscription_sharing_user_unavailable" ->
            "ChatGPT временно не может проверить лимит. Повторите позже."
        code == "insufficient_quota" ->
            permanent("На API-счёте нет денег или исчерпана квота. Проверьте оплату на platform.openai.com.")
        code == "model_not_found" -> permanent("$model недоступна для этого подключения.")
        code == "invalid_api_key" || (status == 401 && !usingPlan) -> permanent("OpenAI не принял API-ключ.")
        status == 401 -> "OpenAI не принял вход. Выйдите из ChatGPT и войдите снова."
        status == 403 -> "OpenAI запретил запрос: проверьте права аккаунта или ключа и регион."
        status == 429 -> "Слишком много запросов. Подождите немного."
        status >= 500 -> "Сервис OpenAI временно недоступен."
        else -> "OpenAI отклонил запрос."
    }
    val diagnostics = listOfNotNull(code, status.takeIf { it != 200 }?.toString()).joinToString(", ")
    return AstraException(code, if (diagnostics.isEmpty()) message else "$message ($diagnostics)", fatal)
}
