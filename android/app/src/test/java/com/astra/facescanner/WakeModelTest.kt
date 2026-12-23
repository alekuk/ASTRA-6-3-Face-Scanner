package com.astra.facescanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WakeModelTest {
    private fun zip(name: String): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { it.putNextEntry(ZipEntry(name)); it.write("x".toByteArray()) }
        return ByteArrayInputStream(bytes.toByteArray())
    }

    @Test
    fun unzipsInsideTargetOnly() {
        val target = File.createTempFile("model", "").apply { delete(); mkdirs() }
        WakeModel.unzip(zip("m/a.txt"), target)
        assertEquals("x", File(target, "m/a.txt").readText())
        assertThrows(IOException::class.java) { WakeModel.unzip(zip("../evil.txt"), target) }
    }
}
