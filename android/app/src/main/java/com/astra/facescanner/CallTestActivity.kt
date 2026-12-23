package com.astra.facescanner

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Проверяет на конкретном телефоне, возможен ли разговор ИИ по громкой связи:
 * слышит ли собеседник голос из динамика и получает ли приложение звук с микрофона во время звонка.
 * Ничего не сохраняет и не отправляет.
 */
class CallTestActivity : ComponentActivity() {
    private lateinit var report: TextView
    private lateinit var start: Button
    private var speech: TextToSpeech? = null
    @Volatile private var closed = false

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) runTest() else report.text = "Нет доступа к микрофону."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WakeService.testActive = true
        report = TextView(this).apply {
            textSize = 17f
            setTextColor(Color.WHITE)
            text = "1. Позвоните тому, кто согласен помочь с проверкой.\n" +
                "2. Включите громкую связь.\n" +
                "3. Вернитесь сюда и нажмите «Проверить».\n" +
                "4. Попросите собеседника запомнить, какие номера вариантов он услышал, а после них что-нибудь говорить."
        }
        start = Button(this).apply {
            text = "Проверить"
            setOnClickListener {
                if (ContextCompat.checkSelfPermission(this@CallTestActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) runTest()
                else permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 12, 24))
            setPadding(40, 120, 40, 40)
            fitsSystemWindows = true
            addView(start)
            addView(ScrollView(this@CallTestActivity).apply { addView(report) })
        }
        setContentView(root)
    }

    private fun runTest() {
        start.isEnabled = false
        report.text = "Готовлю голос…"
        speech?.shutdown()
        speech = TextToSpeech(this) { status ->
            val engine = speech
            if (status != TextToSpeech.SUCCESS || engine == null) {
                finishTest("На телефоне не работает синтез речи.")
            } else {
                engine.language = Locale("ru")
                thread { test(engine) }
            }
        }
    }

    private fun show(text: String) = runOnUiThread { report.text = text }

    private fun finishTest(text: String) = runOnUiThread {
        report.text = text
        start.isEnabled = true
    }

    private fun say(engine: TextToSpeech, usage: Int, text: String) {
        val done = CountDownLatch(1)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = done.countDown()
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = done.countDown()
        })
        engine.setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "astra-test")
        done.await(10, TimeUnit.SECONDS)
        Thread.sleep(700)
    }

    @SuppressLint("MissingPermission")
    private fun test(engine: TextToSpeech) {
        val audio = getSystemService(AudioManager::class.java)
        val inCall = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
        val variants = listOf(
            AudioAttributes.USAGE_MEDIA to "один",
            AudioAttributes.USAGE_VOICE_COMMUNICATION to "два",
            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY to "три"
        )
        variants.forEach { (usage, number) ->
            if (closed) return
            show("Играю вариант $number…")
            say(engine, usage, "Это автоматическая проверка приложения. Вариант $number.")
        }
        say(engine, AudioAttributes.USAGE_MEDIA, "Теперь скажите что-нибудь.")
        if (closed) return
        show("Слушаю 8 секунд: пусть собеседник говорит, а вы молчите.")

        val result = runCatching {
            val rate = 16_000
            val size = maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 6400)
            val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
            try {
                recorder.startRecording()
                val buffer = ShortArray(1600)
                var peak = 0
                var silenced = false
                repeat(80) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    for (i in 0 until read) peak = maxOf(peak, abs(buffer[i].toInt()))
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        silenced = silenced || recorder.activeRecordingConfiguration?.isClientSilenced == true
                    }
                }
                when {
                    silenced || peak == 0 -> "Микрофон: Android отдаёт приложению ТИШИНУ."
                    peak < 1500 -> "Микрофон: звук очень слабый (уровень $peak)."
                    else -> "Микрофон: звук есть (уровень $peak)."
                }
            } finally {
                recorder.release()
            }
        }.getOrElse { "Микрофон: не удалось включить (${it.javaClass.simpleName})." }

        finishTest(
            "Звонок определён: ${if (inCall) "да" else "НЕТ — сначала позвоните"}\n$result\n" +
                "Специальные возможности ASTRA: ${if (ScreenService.instance != null) "включены" else "выключены"}\n" +
                "Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}\n\n" +
                "Спросите собеседника, какие варианты он услышал, и пришлите этот экран с ответом."
        )
    }

    override fun onDestroy() {
        closed = true
        WakeService.testActive = false
        speech?.shutdown()
        super.onDestroy()
    }
}
