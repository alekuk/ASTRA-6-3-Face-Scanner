package com.astra.facescanner

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Голосовой разговор с Gemini в реальном времени. Микрофон работает только пока экран открыт. */
class VoiceActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private lateinit var toggle: Button
    private lateinit var shareSignals: CheckBox
    private var session: Session? = null
    private var lastSpeaker = ""
    private val client by lazy { OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build() }
    private val prefs by lazy { getSharedPreferences("astra_ai", MODE_PRIVATE) }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else status.text = "Нет доступа к микрофону. Разрешите его в настройках телефона."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val signals = intent.getStringExtra(ChatActivity.EXTRA_FACE_SIGNALS)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 12, 24))
        }
        status = TextView(this).apply {
            text = "Нажмите «Начать разговор»"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(72, 220, 255))
            setPadding(8, 24, 8, 24)
        }
        shareSignals = CheckBox(this).apply {
            text = if (signals != null) "Разрешить ИИ видеть показатели последнего скана" else "Нет данных скана"
            isEnabled = signals != null
            setTextColor(Color.rgb(180, 195, 220))
        }
        log = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
        }
        scroll = ScrollView(this).apply { addView(log) }
        toggle = Button(this).apply {
            text = "Начать разговор"
            setOnClickListener { if (session == null) start() else stop("Разговор остановлен") }
        }
        root.addView(status)
        root.addView(shareSignals)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(toggle, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(24 + bars.left, 24 + bars.top, 24 + bars.right, 24 + bars.bottom)
            insets
        }
        if (savedInstanceState == null) start()
    }

    private fun start() {
        if (session != null) return
        val apiKey = prefs.getString("apiKey", "").orEmpty()
        if (apiKey.isEmpty()) {
            // Ключ вводится в настройках чата.
            status.text = "Введите ключ Gemini в настройках чата и нажмите «Начать разговор»."
            startActivity(Intent(this, ChatActivity::class.java))
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        status.text = "Подключаюсь…"
        toggle.text = "Остановить"
        session = Session(apiKey).also { it.connect() }
    }

    private fun stop(message: String) {
        session?.close()
        session = null
        lastSpeaker = ""
        status.text = message
        toggle.text = "Начать разговор"
    }

    override fun onStop() {
        super.onStop()
        if (session != null) stop("Разговор остановлен")
    }

    private fun transcript(speaker: String, text: String) {
        if (text.isEmpty()) return
        if (speaker != lastSpeaker) log.append("\n\n$speaker: ")
        lastSpeaker = speaker
        log.append(text)
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    /** Одно подключение: сокет, микрофон и динамик. */
    private inner class Session(private val apiKey: String) {
        @Volatile private var closed = false
        @Volatile private var ready = false
        @Volatile private var playing = false
        @Volatile private var generation = 0
        private var socket: WebSocket? = null
        private var models = emptyList<String>()
        private var attempt = 0
        private var recorder: AudioRecord? = null
        private var player: AudioTrack? = null
        private var echoCanceler: AcousticEchoCanceler? = null
        private val speech = LinkedBlockingQueue<Pair<Int, ByteArray>>()
        private val audioManager = getSystemService(AudioManager::class.java)

        /** Выполняет действие в UI-потоке, только если сессия ещё актуальна. */
        private fun ui(action: () -> Unit) = runOnUiThread { if (!closed && session === this) action() }

        private fun fail(message: String) = ui { stop(message) }

        fun connect() {
            thread {
                runCatching { listLiveModels() }
                    .onSuccess { found ->
                        ui {
                            models = found.take(4)
                            if (models.isEmpty()) stop("Для этого ключа нет моделей с голосовым режимом.")
                            else open()
                        }
                    }
                    .onFailure { fail("Не удалось подключиться: ${it.message}") }
            }
        }

        private fun listLiveModels(): List<String> {
            val request = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000")
                .header("x-goog-api-key", apiKey)
                .build()
            client.newCall(request).execute().use { response ->
                val json = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrNull()
                if (!response.isSuccessful || json == null) {
                    val detail = json?.optJSONObject("error")?.optString("message").orEmpty()
                    throw IOException("ошибка ${response.code}. $detail")
                }
                return LiveProtocol.pickLiveModels(json)
            }
        }

        private fun open() {
            val model = models[attempt]
            val url = "wss://generativelanguage.googleapis.com/ws/" +
                "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=" +
                android.net.Uri.encode(apiKey)
            socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(LiveProtocol.setup(model, GeminiAgent.SYSTEM_PROMPT, GeminiAgent.tools()))
                }

                override fun onMessage(webSocket: WebSocket, text: String) = receive(webSocket, text)

                // Сервер присылает JSON и бинарными кадрами.
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = receive(webSocket, bytes.utf8())

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    lost(webSocket, reason.ifEmpty { "код $code" })
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                    lost(webSocket, response?.let { "ошибка ${it.code}" } ?: t.javaClass.simpleName)
            })
            window.decorView.postDelayed({
                if (!closed && !ready && models.getOrNull(attempt) == model) {
                    socket?.cancel()
                }
            }, 15_000)
        }

        private fun lost(webSocket: WebSocket, reason: String) = ui {
            if (webSocket !== socket) return@ui
            // Модель не приняла настройки — пробуем следующую.
            if (!ready && attempt + 1 < models.size) {
                attempt++
                open()
            } else {
                stop("Соединение закрыто: $reason")
            }
        }

        private fun receive(webSocket: WebSocket, message: String) {
            val event = runCatching { LiveProtocol.parse(message) }.getOrNull() ?: return
            ui {
                if (webSocket !== socket) return@ui
                if (event.setupComplete && !ready) {
                    ready = true
                    runCatching { startAudio() }
                        .onSuccess { status.text = "Говорите — я слушаю" }
                        .onFailure { stop("Не удалось включить звук: ${it.message}") }
                    if (closed) return@ui
                }
                if (event.interrupted) interrupt()
                event.audio.forEach {
                    playing = true
                    speech.put(generation to Base64.decode(it, Base64.DEFAULT))
                }
                transcript("Вы", event.heard)
                transcript("ASTRA AI", event.said)
                if (event.toolCalls.isNotEmpty()) {
                    val signals = intent.getStringExtra(ChatActivity.EXTRA_FACE_SIGNALS)
                    val allowed = if (shareSignals.isChecked && signals != null) JSONObject(signals) else null
                    webSocket.send(LiveProtocol.toolResponse(event.toolCalls.map {
                        it to GeminiAgent.runTool(it.name, it.args, allowed)
                    }))
                }
                if (event.turnComplete) lastSpeaker = ""
                if (event.goAway) status.text = "Сессия скоро завершится"
            }
        }

        @SuppressLint("MissingPermission")
        private fun startAudio() {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            useLoudspeaker()

            val format = AudioFormat.ENCODING_PCM_16BIT
            val inputMin = AudioRecord.getMinBufferSize(LiveProtocol.INPUT_RATE, AudioFormat.CHANNEL_IN_MONO, format)
            val mic = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, LiveProtocol.INPUT_RATE,
                AudioFormat.CHANNEL_IN_MONO, format, maxOf(inputMin, 6400)
            )
            recorder = mic
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "микрофон занят" }
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(mic.audioSessionId)?.apply { enabled = true }
            }

            val outputMin = AudioTrack.getMinBufferSize(LiveProtocol.OUTPUT_RATE, AudioFormat.CHANNEL_OUT_MONO, format)
            val track = AudioTrack(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
                AudioFormat.Builder().setEncoding(format).setSampleRate(LiveProtocol.OUTPUT_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                maxOf(outputMin, 9600), AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            player = track
            track.play()
            mic.startRecording()

            val fullDuplex = echoCanceler?.enabled == true
            thread {
                val chunk = ByteArray(3200) // 100 мс
                while (!closed) {
                    val read = runCatching { mic.read(chunk, 0, chunk.size) }.getOrDefault(-1)
                    if (read < 0) break
                    // Без эхоподавления не слушаем себя, пока говорим.
                    if (read == 0 || (!fullDuplex && playing)) continue
                    val ws = socket ?: continue
                    if (ws.queueSize() < 500_000) {
                        ws.send(LiveProtocol.audio(Base64.encodeToString(chunk, 0, read, Base64.NO_WRAP)))
                    }
                }
                runCatching { mic.release() }
            }
            thread {
                while (!closed) {
                    val item = speech.poll(200, TimeUnit.MILLISECONDS)
                    if (item == null) { playing = false; continue }
                    val (turn, data) = item
                    var offset = 0
                    // Небольшими порциями, чтобы перебивание срабатывало быстро.
                    while (!closed && turn == generation && offset < data.size) {
                        val written = track.write(data, offset, minOf(2400, data.size - offset))
                        if (written <= 0) break
                        offset += written
                    }
                }
                runCatching { track.release() }
            }
        }

        private fun interrupt() {
            generation++
            speech.clear()
            player?.run { pause(); flush(); play() }
            playing = false
        }

        @Suppress("DEPRECATION")
        private fun useLoudspeaker() {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val headset = outputs.any {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            if (headset) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let { audioManager.setCommunicationDevice(it) }
            } else {
                audioManager.isSpeakerphoneOn = true
            }
        }

        @Suppress("DEPRECATION")
        fun close() {
            if (closed) return
            closed = true
            socket?.close(1000, null)
            // stop() прерывает блокирующие read/write; освобождают объекты их потоки.
            runCatching { recorder?.stop() }
            runCatching { player?.pause(); player?.flush() }
            echoCanceler?.release()
            if (recorder != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audioManager.clearCommunicationDevice()
                else audioManager.isSpeakerphoneOn = false
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
    }
}
