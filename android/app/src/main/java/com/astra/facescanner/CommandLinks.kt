package com.astra.facescanner

import java.net.URLEncoder

/** Проверяет параметры команд телефона. Без Android-зависимостей, чтобы тестировать на JVM. */
object CommandLinks {
    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /** Ссылка для команд, которые открывают поиск, карту, сайт или набор номера; иначе null. */
    fun uri(action: String, value: String): String? {
        val text = value.trim()
        if (text.isEmpty()) return null
        return when (action) {
            "search_youtube" -> "https://www.youtube.com/results?search_query=${encode(text)}"
            "search_web" -> "https://www.google.com/search?q=${encode(text)}"
            "open_maps" -> "geo:0,0?q=${encode(text)}"
            "open_website" -> {
                val url = if ("://" in text) text else "https://$text"
                url.takeIf { Regex("""(?i)https?://[^\s/]+\.[^\s]+""").matches(it) }
            }
            "dial" -> text.filter { it.isDigit() || it == '+' }.takeIf { it.length >= 3 }?.let { "tel:$it" }
            else -> null
        }
    }

    /** "07:30" → (7, 30). */
    fun time(value: String): Pair<Int, Int>? {
        val match = Regex("""(\d{1,2}):(\d{2})""").matchEntire(value.trim()) ?: return null
        val (hour, minute) = match.destructured
        return (hour.toInt() to minute.toInt()).takeIf { it.first < 24 && it.second < 60 }
    }
}
