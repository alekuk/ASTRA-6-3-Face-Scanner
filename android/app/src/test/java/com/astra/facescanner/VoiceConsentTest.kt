package com.astra.facescanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceConsentTest {
    private fun answer(vararg chunks: String): Boolean? {
        VoiceConsent.reset()
        chunks.forEach(VoiceConsent::hear)
        return VoiceConsent.answer()
    }

    @Test
    fun acceptsOnlyClearYes() {
        assertEquals(true, answer(" Да,", " отправляй"))
        assertEquals(true, answer("давай"))
        assertEquals(false, answer("нет, не отправляй"))
        assertEquals(false, answer("да подожди"))
        assertNull(answer("Отправить?"))
        assertNull(answer("а что там написано"))
        assertNull(answer())
    }

    @Test
    fun voiceOnlyForSending() {
        val kind = { label: String, app: String -> ScreenRules.confirmation(label, "", app) }
        assertEquals(ScreenRules.Confirm.VOICE, kind("Отправить", "org.telegram.messenger"))
        assertEquals(ScreenRules.Confirm.SCREEN, kind("Send money", "org.telegram.messenger"))
        assertEquals(ScreenRules.Confirm.SCREEN, kind("Отправить", "com.example.bank"))
        assertEquals(ScreenRules.Confirm.SCREEN, kind("Удалить", "org.telegram.messenger"))
        assertEquals(ScreenRules.Confirm.NONE, kind("Поиск", "org.telegram.messenger"))
    }
}
