package com.astra.facescanner

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Нужны model.zip, hello.wav («салам алейкум») и other.wav в androidTest/assets. */
@RunWith(AndroidJUnit4::class)
class WakeDetectorTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun heard(name: String): Boolean {
        val dir = instrumentation.targetContext.cacheDir
        instrumentation.context.assets.open("model.zip").use { WakeModel.unzip(it, dir) }
        val bytes = instrumentation.context.assets.open(name).use { it.readBytes() }
        val samples = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        WakeDetector(WakeModel.directory(dir)).use { detector ->
            val chunk = ShortArray(1600)
            var found = false
            while (samples.hasRemaining()) {
                val count = minOf(chunk.size, samples.remaining())
                samples.get(chunk, 0, count)
                found = detector.hear(chunk, count) || found
            }
            return detector.finish() || found
        }
    }

    @Test
    fun wakesOnlyOnPhrase() {
        assertTrue("фраза не распознана", heard("hello.wav"))
        assertFalse("ложное срабатывание", heard("other.wav"))
    }
}
