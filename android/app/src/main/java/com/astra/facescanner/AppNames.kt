package com.astra.facescanner

/** Сопоставляет сказанное название с названиями установленных приложений. */
object AppNames {
    private val aliases = mapOf(
        "ютуб" to "youtube", "телеграм" to "telegram", "телега" to "telegram",
        "ватсап" to "whatsapp", "вотсап" to "whatsapp", "вацап" to "whatsapp",
        "инстаграм" to "instagram", "инста" to "instagram", "тикток" to "tiktok",
        "хром" to "chrome", "браузер" to "chrome", "карты" to "maps", "почта" to "gmail",
        "вайбер" to "viber", "фейсбук" to "facebook", "спотифай" to "spotify"
    )

    private fun normalize(name: String) = name.lowercase().replace('ё', 'е').filter { it.isLetterOrDigit() }

    /** Индекс подходящего названия или null. */
    fun find(query: String, labels: List<String>): Int? {
        val wanted = normalize(query)
        if (wanted.isEmpty()) return null
        val names = labels.map(::normalize)
        val queries = listOfNotNull(wanted, aliases[wanted])
        val matchers = listOf<(String, String) -> Boolean>(
            { name, q -> name == q },
            { name, q -> q.length >= 3 && name.startsWith(q) },
            { name, q -> q.length >= 3 && q in name }
        )
        for (matches in matchers) {
            for (q in queries) {
                val index = names.indexOfFirst { matches(it, q) }
                if (index >= 0) return index
            }
        }
        return null
    }
}
