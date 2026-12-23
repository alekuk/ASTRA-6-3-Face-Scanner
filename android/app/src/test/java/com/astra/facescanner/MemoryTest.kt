package com.astra.facescanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MemoryTest {
    @Test
    fun survivesReloadKeepsLimitAndClears() {
        val file = File.createTempFile("memory", ".json")
        Memory(file).add("Меня зовут Али", "Приятно познакомиться")
        assertTrue(Memory(file).asPrompt().contains("Меня зовут Али"))
        assertTrue(Memory(file).remember("Брата зовут Руслан"))
        repeat(210) { Memory(file).add("вопрос $it", "ответ $it") }
        assertEquals(400, Memory(file).messages().size)
        assertEquals("user" to "вопрос 10", Memory(file).messages().first())
        assertTrue(Memory(file).asPrompt().contains("Руслан"))
        assertEquals(1, Memory(file).forget("руслан"))
        assertTrue(Memory(file).facts().isEmpty())
        Memory(file).clear()
        assertEquals("", Memory(file).asPrompt())
    }

    @Test
    fun findsAppsBySpokenName() {
        val labels = listOf("YouTube Music", "YouTube", "Telegram", "Камера")
        assertEquals(1, AppNames.find("ютуб", labels))
        assertEquals(2, AppNames.find("Телеграм", labels))
        assertEquals(3, AppNames.find("камера", labels))
        assertNull(AppNames.find("банк", labels))
    }
}
