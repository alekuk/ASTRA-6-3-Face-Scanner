package com.astra.facescanner

/** Правила безопасности управления экраном. Без Android-зависимостей, чтобы тестировать на JVM. */
object ScreenRules {
    private val risky = Regex(
        "отправ|оплат|плати|купить|покуп|заказать|перевести|перевод|удал|стереть|очистить|подтверд|опублик|поделиться|позвонить|вызов|выйти|" +
            "send|pay|buy|purchase|order|checkout|transfer|delete|remove|erase|clear|confirm|publish|post|share|call|log ?out|sign ?out|install|subscribe|install|submit|" +
            "установить|подписаться",
        RegexOption.IGNORE_CASE
    )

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
