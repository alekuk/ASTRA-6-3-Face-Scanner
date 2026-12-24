package com.astra.facescanner

import org.json.JSONObject

/** Выбор голоса и кавказского акцента. */
object Voices {
    /** Мужские голоса, доступные на всех живых моделях. */
    val PRESETS = listOf(
        "Charon" to "Charon — спокойный",
        "Algenib" to "Algenib — низкий, с хрипотцой",
        "Orus" to "Orus — твёрдый",
        "Fenrir" to "Fenrir — горячий",
        "Puck" to "Puck — весёлый",
        "Algieba" to "Algieba — мягкий",
        "Alnilam" to "Alnilam — уверенный",
        "Achird" to "Achird — дружелюбный",
        "Iapetus" to "Iapetus — чёткий",
        "Umbriel" to "Umbriel — неторопливый",
        "Enceladus" to "Enceladus — с придыханием",
        "Sadachbia" to "Sadachbia — живой"
    )

    val ACCENTS = listOf(
        "Общий кавказский" to "кавказским",
        "Грузинский" to "грузинским",
        "Армянский" to "армянским",
        "Азербайджанский" to "азербайджанским",
        "Дагестанский" to "дагестанским",
        "Чеченский" to "чеченским",
        "Как в «Мимино»: лётчик" to "мягким грузинским",
        "Как в «Мимино»: шофёр" to "армянским"
    )

    /** Характер и манера для образов в духе фильма; голоса актёров не копируются. */
    private fun role(accent: Int) = when (ACCENTS.getOrNull(accent)?.first) {
        "Как в «Мимино»: лётчик" -> " Образ: грузинский лётчик из горной деревни в духе фильма «Мимино»: тепло, с достоинством, искренне, напевно и неторопливо, с доброй улыбкой."
        "Как в «Мимино»: шофёр" -> " Образ: добродушный армянский шофёр в духе фильма «Мимино»: обстоятельно, с паузами, любит житейские истории и шутит с серьёзным видом."
        else -> ""
    }

    fun accentPrompt(accent: Int): String {
        val (_, kind) = ACCENTS.getOrElse(accent) { ACCENTS[0] }
        return "ГЛАВНОЕ ПРАВИЛО ГОЛОСА: говори по-русски как взрослый мужчина, родившийся на Кавказе, с сильным, хорошо слышным $kind акцентом, " +
            "а не как диктор. Произношение: твёрдые и гортанные согласные, «х» и «г» из глубины горла, мягкие согласные звучат твёрже, " +
            "безударные «о» и «е» выговариваются отчётливо, без русского «акания»; интонация напевная, с подъёмом перед концом фразы и растянутыми ударными гласными; " +
            "темп неторопливый, голос низкий и тёплый. Держи акцент одинаково в каждой реплике, в песнях и после долгого разговора; не соскальзывай в обычное русское произношение. " +
            "Это уважительная живая речь, не карикатура: слова пиши и строй правильно, а обращения вроде «дорогой» используй изредка." +
            role(accent)
    }

    fun supportsLibrary(model: String) = Regex("gemini-(4-live|live-1)").containsMatchIn(model)

    fun supportsLanguageCode(model: String) = supportsLibrary(model) || "gemini-3.8-live" in model

    class LibraryVoice(val id: String, val label: String, val rank: Int)

    /** Мужские голоса из страницы GET /v1beta/voices, способные звучать по-кавказски или по-русски. */
    fun parseLibrary(body: String): Pair<List<LibraryVoice>, String> {
        val json = JSONObject(body)
        val voices = json.optJSONArray("voices")
        fun JSONObject.text(snake: String, camel: String) = optString(snake).ifEmpty { optString(camel) }
        val found = (0 until (voices?.length() ?: 0)).mapNotNull { i ->
            val voice = voices!!.getJSONObject(i)
            if (!voice.optString("gender").lowercase().startsWith("male")) return@mapNotNull null
            val id = voice.optString("id").ifEmpty { return@mapNotNull null }
            val language = voice.text("language_code", "languageCode")
            val name = voice.text("display_name", "displayName").ifEmpty { id }
            val accent = voice.optString("accent")
            val about = "$accent ${voice.optString("description")}".lowercase()
            val caucasian = language.substringBefore('-').lowercase() in listOf("ka", "hy", "az", "ce") ||
                listOf("caucas", "georgian", "armenian", "azerbaijani", "chechen", "dagestan").any { it in about }
            val rank = when {
                caucasian -> 0
                language.lowercase().startsWith("ru") -> 1
                else -> return@mapNotNull null
            }
            LibraryVoice(id, listOf(name, accent, language).filter { it.isNotEmpty() }.joinToString(" · "), rank)
        }
        return found to json.text("next_page_token", "nextPageToken")
    }
}
