package com.astra.facescanner

/** Правила безопасности управления экраном. Без Android-зависимостей, чтобы тестировать на JVM. */
object ScreenRules {
    private val risky = Regex(
        "отправ|оплат|плати|купить|покуп|заказать|перевести|перевод|удал|стереть|очистить|подтверд|опублик|поделиться|позвонить|вызов|выйти|" +
            "send|pay|buy|purchase|order|checkout|transfer|delete|remove|erase|clear|confirm|publish|post|share|call|log ?out|sign ?out|install|subscribe|install|submit|" +
            "установить|подписаться",
        RegexOption.IGNORE_CASE
    )

    enum class Confirm { NONE, VOICE, SCREEN }

    private val sending = Regex("отправ|опублик|поделиться|send|publish|post|share|submit", RegexOption.IGNORE_CASE)
    // Деньги, удаление, установка, звонки и выход — только кнопкой на экране.
    private val serious = Regex(
        "оплат|плати|купить|покуп|заказ|перев|деньг|удал|стереть|очистить|выйти|установить|подписаться|" +
            "pay|buy|purchase|order|checkout|transfer|money|delete|remove|erase|clear|log ?out|sign ?out|install|subscribe|\\$|€|₽",
        RegexOption.IGNORE_CASE
    )
    private val calling = Regex("позвонить|вызов|вызвать|call|dialpad floating action|dial button", RegexOption.IGNORE_CASE)
    private val moneyApps = Regex("bank|wallet|pay|money|finance", RegexOption.IGNORE_CASE)

    fun isCall(label: String, viewId: String): Boolean =
        calling.containsMatchIn(label + " " + viewId.substringAfter('/').replace('_', ' '))

    fun confirmation(label: String, viewId: String, packageName: String): Confirm {
        val text = label + " " + viewId.substringAfter('/').replace('_', ' ')
        val call = isCall(label, viewId)
        if (!call && !needsConfirmation(label, viewId)) return Confirm.NONE
        val simpleSend = (call || sending.containsMatchIn(text)) && !serious.containsMatchIn(text) && !moneyApps.containsMatchIn(packageName)
        return if (simpleSend) Confirm.VOICE else Confirm.SCREEN
    }

    /** Настройки и установщики: здесь ассистент мог бы выдать себе права, поэтому доступ закрыт. */
    private val blocked = listOf(
        "com.android.settings", "packageinstaller", "permissioncontroller", "com.miui.securitycenter",
        "com.miui.permcenter", "com.lbe.security", "com.astra.facescanner"
    )

    /** Нужно ли подтверждение: смотрим и на подпись кнопки, и на её внутренний идентификатор. */
    fun needsConfirmation(label: String, viewId: String): Boolean =
        risky.containsMatchIn(label) || risky.containsMatchIn(viewId.substringAfter('/').replace('_', ' '))

    fun isBlocked(packageName: String): Boolean = blocked.any { it in packageName }
}
