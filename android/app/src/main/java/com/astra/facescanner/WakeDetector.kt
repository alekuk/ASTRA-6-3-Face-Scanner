package com.astra.facescanner

import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

/** Офлайн-распознавание фразы «салам алейкум» (Vosk). Звук никуда не отправляется. */
class WakeDetector(modelDir: File) : AutoCloseable {
    private val model = Model(modelDir.absolutePath)
    private val recognizer = Recognizer(model, SAMPLE_RATE, """["салам алейкум", "[unk]"]""").apply { setWords(true) }

    companion object {
        const val SAMPLE_RATE = 16_000f
    }

    /** true, когда фраза прозвучала и за ней наступила пауза. */
    fun hear(samples: ShortArray, count: Int): Boolean =
        recognizer.acceptWaveForm(samples, count) && matches(recognizer.result)

    fun finish(): Boolean = matches(recognizer.finalResult)

    private fun matches(json: String): Boolean {
        val result = JSONObject(json)
        if (!result.optString("text").contains("салам алейкум")) return false
        val words = result.optJSONArray("result") ?: return false
        val confidence = (0 until words.length()).map { words.getJSONObject(it).optDouble("conf", 0.0) }
        return confidence.isNotEmpty() && confidence.average() >= 0.6
    }

    override fun close() {
        recognizer.close()
        model.close()
    }
}
