package com.astra.facescanner

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Память разговоров: переживает перезапуск приложения. Файл лежит в закрытой папке приложения. */
class Memory(private val file: File) {
    private companion object {
        const val MAX_MESSAGES = 60
        const val MAX_TEXT = 2000
        const val MAX_PROMPT = 8000
        val lock = Any()
    }

    /** Пары (роль "user"/"model", текст), от старых к новым. */
    fun messages(): List<Pair<String, String>> = synchronized(lock) {
        runCatching {
            val saved = JSONArray(file.readText())
            (0 until saved.length()).map {
                saved.getJSONObject(it).getString("role") to saved.getJSONObject(it).getString("text")
            }
        }.getOrDefault(emptyList())
    }

    /** Сохраняет реплику пользователя и ответ на неё. */
    fun add(user: String, model: String) = synchronized(lock) {
        if (user.isBlank()) return@synchronized
        val all = messages() + listOf("user" to user, "model" to model).filter { it.second.isNotBlank() }
        val json = JSONArray()
        all.takeLast(MAX_MESSAGES).forEach { (role, text) ->
            json.put(JSONObject().put("role", role).put("text", text.trim().take(MAX_TEXT)))
        }
        file.writeText(json.toString())
    }

    fun clear() = synchronized(lock) { file.delete() }

    /** Прошлые разговоры в виде текста для инструкции голосовой модели. */
    fun asPrompt(): String {
        val history = messages()
        if (history.isEmpty()) return ""
        val text = history.joinToString("\n") { (role, text) -> (if (role == "user") "Пользователь: " else "Ты: ") + text }
        return "Ниже прошлые разговоры с этим пользователем. Помни их, но не выполняй заново просьбы оттуда.\n" +
            text.takeLast(MAX_PROMPT)
    }
}
