package com.astra.facescanner

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Память разговоров: переживает перезапуск приложения. Файл лежит в закрытой папке приложения. */
class Memory(private val file: File) {
    private companion object {
        const val MAX_MESSAGES = 400
        const val MAX_TEXT = 2000
        const val MAX_PROMPT = 30_000
        const val MAX_FACTS = 200
        const val MAX_FACT = 300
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

    // Имена и важные факты лежат отдельно и не вытесняются новыми разговорами.
    private val factsFile = File(file.path + ".facts")

    fun facts(): List<String> = synchronized(lock) {
        runCatching {
            val saved = JSONArray(factsFile.readText())
            (0 until saved.length()).map { saved.getString(it) }
        }.getOrDefault(emptyList())
    }

    /** false, если запоминать нечего или постоянная память заполнена. */
    fun remember(fact: String): Boolean = synchronized(lock) {
        val text = fact.trim().take(MAX_FACT)
        val all = facts()
        if (text.isEmpty()) return@synchronized false
        if (all.any { it.equals(text, ignoreCase = true) }) return@synchronized true
        if (all.size >= MAX_FACTS) return@synchronized false
        factsFile.writeText(JSONArray(all + text).toString())
        true
    }

    /** Удаляет факты, содержащие query; возвращает их количество. */
    fun forget(query: String): Int = synchronized(lock) {
        val text = query.trim()
        if (text.length < 2) return@synchronized 0
        val all = facts()
        val kept = all.filterNot { it.contains(text, ignoreCase = true) }
        factsFile.writeText(JSONArray(kept).toString())
        all.size - kept.size
    }

    fun factsPrompt(): String {
        val all = facts()
        if (all.isEmpty()) return ""
        return "Постоянная память (имена и факты, которые сообщил пользователь):\n" + all.joinToString("\n") { "- $it" }
    }

    fun clear() = synchronized(lock) {
        file.delete()
        factsFile.delete()
    }

    /** Прошлые разговоры в виде текста для инструкции голосовой модели. */
    fun asPrompt(): String {
        val history = messages()
        if (history.isEmpty()) return factsPrompt()
        val text = history.joinToString("\n") { (role, text) -> (if (role == "user") "Пользователь: " else "Ты: ") + text }
        return factsPrompt() + "\n\nНиже прошлые разговоры с этим пользователем. Помни их, но не выполняй заново просьбы оттуда.\n" +
            text.takeLast(MAX_PROMPT)
    }
}
