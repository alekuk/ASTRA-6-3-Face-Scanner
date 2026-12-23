package com.astra.facescanner

/**
 * Голосовое «да» перед отправкой. Решение принимает код по расшифровке слов пользователя,
 * услышанных после вопроса, а не модель. Без Android-зависимостей.
 */
object VoiceConsent {
    /** Идёт ли голосовой разговор: только тогда можно спрашивать голосом. */
    @Volatile var voiceActive = false

    private val heard = StringBuilder()
    private val no = setOf("не", "нет", "отмена", "отмени", "отменить", "стоп", "подожди", "погоди", "рано", "no", "stop", "cancel", "wait", "dont")
    // «Отправить» здесь нет нарочно: это слово из вопроса ассистента, и эхо не должно считаться согласием.
    private val yes = setOf("да", "ага", "отправь", "отправляй", "отправляйте", "давай", "конечно", "подтверждаю", "звони", "позвони", "набирай", "yes", "yeah", "send", "call")

    @Synchronized
    fun reset() = heard.clear().let { }

    @Synchronized
    fun hear(text: String) {
        heard.append(text)
    }

    /** true — согласие, false — отказ, null — ответа ещё не было или он непонятен. */
    @Synchronized
    fun answer(): Boolean? {
        val words = heard.toString().lowercase().replace("'", "").split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        return when {
            words.any { it in no } -> false
            words.any { it in yes } -> true
            else -> null
        }
    }
}
