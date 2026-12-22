package com.astra.facescanner

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRulesTest {
    @Test
    fun asksBeforeRiskyButtons() {
        assertTrue(ScreenRules.needsConfirmation("Отправить", ""))
        assertTrue(ScreenRules.needsConfirmation("", "org.app:id/btn_send"))
        assertTrue(ScreenRules.needsConfirmation("Pay $5", ""))
        assertFalse(ScreenRules.needsConfirmation("Поиск", "org.app:id/search"))
    }

    @Test
    fun blocksSettingsAndItself() {
        assertTrue(ScreenRules.isBlocked("com.android.settings"))
        assertTrue(ScreenRules.isBlocked("com.google.android.packageinstaller"))
        assertTrue(ScreenRules.isBlocked("com.astra.facescanner"))
        assertFalse(ScreenRules.isBlocked("org.telegram.messenger"))
    }
}
