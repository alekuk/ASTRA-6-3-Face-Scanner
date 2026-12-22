package com.astra.facescanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommandLinksTest {
    @Test
    fun buildsAndRejectsLinks() {
        assertEquals("https://www.youtube.com/results?search_query=a%20b%26c", CommandLinks.uri("search_youtube", "a b&c"))
        assertEquals("tel:+13125550100", CommandLinks.uri("dial", "+1 (312) 555-0100"))
        assertEquals("https://example.com", CommandLinks.uri("open_website", "example.com"))
        assertNull(CommandLinks.uri("open_website", "intent://x.y/#Intent;end"))
        assertNull(CommandLinks.uri("dial", "мама"))
    }

    @Test
    fun parsesAlarmTime() {
        assertEquals(7 to 30, CommandLinks.time("07:30"))
        assertNull(CommandLinks.time("25:00"))
    }
}
