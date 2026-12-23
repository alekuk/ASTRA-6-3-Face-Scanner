package com.astra.facescanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class FaceTest {
    @Test
    fun alignsRotatedScaledPoints() {
        // Шаблон, повёрнутый на 90°, увеличенный вдвое и сдвинутый.
        val moved = FloatArray(FaceMath.TEMPLATE.size) { i ->
            if (i % 2 == 0) -2 * FaceMath.TEMPLATE[i + 1] + 300 else 2 * FaceMath.TEMPLATE[i - 1] + 40
        }
        val (a, b, tx, ty) = FaceMath.similarity(moved, FaceMath.TEMPLATE)
        for (i in 0 until 5) {
            val x = moved[2 * i]; val y = moved[2 * i + 1]
            assertEquals(FaceMath.TEMPLATE[2 * i], a * x - b * y + tx, 0.01f)
            assertEquals(FaceMath.TEMPLATE[2 * i + 1], b * x + a * y + ty, 0.01f)
        }
    }

    @Test
    fun matchesOnlyConfidentAndSavesPeople() {
        val file = File.createTempFile("faces", ".json").apply { delete() }
        FaceStore(file).put("Али", listOf(floatArrayOf(1f, 0f, 0f)))
        FaceStore(file).put("Руслан", listOf(floatArrayOf(0f, 1f, 0f)))
        val people = FaceStore(file).people
        assertEquals("Али", FaceMath.match(floatArrayOf(0.9f, 0.1f, 0f), people))
        assertNull(FaceMath.match(floatArrayOf(0f, 0f, 1f), people))
        assertNull(FaceMath.match(floatArrayOf(1f, 1f, 0f), people))
        FaceStore(file).remove("Али")
        assertEquals(setOf("Руслан"), FaceStore(file).people.keys)
    }
}
