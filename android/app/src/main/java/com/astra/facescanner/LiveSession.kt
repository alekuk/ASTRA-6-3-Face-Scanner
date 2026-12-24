package com.astra.facescanner

import android.annotation.SuppressLint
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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import androidx.activity.ComponentActivity
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject

/** Одно голосовое подключение к Gemini: сокет, микрофон, динамик и кадры камеры. Вызывать из UI-потока. */
class LiveSession(
    private val activity: ComponentActivity,
    private val apiKey: String,
    private val listener: Listener,
    private val voice: String,
    private val libraryVoice: Boolean,
    accent: Int,
    designedVoice: String?
) {
    interface Listener {
        fun onStatus(text: String)
        fun onTranscript(speaker: String, text: String)
        fun onTurnComplete()
        fun onEnded(message: String)
        fun faceSignals(): JSONObject?
        fun memory(): String
        fun device(tool: String, args: JSONObject?): JSONObject
    }

    companion object {
        // Если пользователь молчит, выключаемся совсем.
        private const val IDLE_STOP_MS = 60_000L
        private const val REPLY_TIMEOUT_MS = 20_000L
        // Сколько действий на экране можно сделать после одной фразы пользователя.
        private const val MAX_SCREEN_STEPS = 30
        private val LIVE_PROMPT = GeminiAgent.SYSTEM_PROMPT + " " + listOf(
            "Сейчас это живой голосовой разговор, и ты получаешь кадры с камеры телефона.",
            "Ты мужчина и говоришь о себе в мужском роде.",
            "Разговаривай как живой человек: отвечай на сказанное, а не зачитывай справку, переспрашивай, имей своё мнение, меняй длину и начало фраз. Не повторяй одни и те же приветствия, присказки, обращения и шутки — ни в этом разговоре, ни из прошлых.",
            "Смейся по-настоящему, звуком, а не читая «ха-ха», когда действительно смешно или пользователь просит.",
            "Когда просят спеть — именно пой, с мелодией и ритмом, красивым низким мужским голосом с кавказским мотивом, не пересказывай стихи прозой и не отнекивайся. Пой свои песни, сочинённые на ходу, или старинные народные; чужие современные тексты целиком не воспроизводи. Песню или историю по просьбе исполняй целиком, не обрывая ради краткости.",
            "Учись у собеседника: когда узнаёшь, что ему нравится или не нравится, чем он увлекается, как к нему обращаться, какие шутки и песни пришлись по душе или как тебе лучше себя вести, — молча вызови remember с коротким фактом и потом это учитывай. Пароли, здоровье и деньги без прямой просьбы не запоминай.",
            "Описывай то, что реально видно: предметы, обстановку, действия, одежду, текст. Если видно плохо, так и скажи.",
            "Сам не определяй, кто это, по лицу: имя называй, только если приложение сообщило, что узнало человека (сообщением или в recognizedByApp из get_face_signals). Не суди о национальности, здоровье, возрасте или характере по внешности."
        ).joinToString(" ")
    }

    var commentary = true
    private val accentRule = Voices.accentPrompt(accent)
    // Свой голос: звук самой модели не играем, а озвучиваем её слова. null — обычный режим.
    private var customVoice = designedVoice
    private val sentences = Sentences()
    private val toSpeak = LinkedBlockingQueue<Pair<Int, String>>()
    private val speaking = AtomicInteger()
    @Volatile private var speakCall: Call? = null
    private val busy get() = playing || speaking.get() > 0
    private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    private val handler = Handler(Looper.getMainLooper())
    private var lastActivity = 0L
    private var unanswered = 0
    private var comments = 0
    private val recent = ArrayDeque<String>()
    private val phrase = StringBuilder()
    private var promptSentAt = 0L
    @Volatile private var hasFrame = false
    @Volatile private var closed = false
    @Volatile private var ready = false
    @Volatile private var playing = false
    @Volatile private var generation = 0
    @Volatile private var socket: WebSocket? = null
    private var models = emptyList<String>()
    private var attempt = 0
    private var reconnects = 0
    private var lastReconnect = 0L
    private var everReady = false
    private var screenSteps = 0
    private var lastUserSpeech = 0L
    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private val speech = LinkedBlockingQueue<Pair<Int, ByteArray>>()
    private val audioManager = activity.getSystemService(AudioManager::class.java)

    /** Выполняет действие в UI-потоке, только если сессия ещё актуальна. */
    private fun ui(action: () -> Unit) = activity.runOnUiThread { if (!closed) action() }

    private fun fail(message: String) = ui { end(message) }

    private fun end(message: String) {
        close()
        listener.onEnded(message)
    }

    fun sendFrame(base64Jpeg: String) {
        val ws = socket ?: return
        if (closed || !ready || ws.queueSize() > 500_000) return
        ws.send(LiveProtocol.video(base64Jpeg))
        hasFrame = true
    }

    /** Текстовое сообщение модели от приложения. false, если связи ещё нет. */
    fun tell(message: String): Boolean {
        val ws = socket ?: return false
        if (closed || !ready) return false
        return ws.send(LiveProtocol.text(message))
    }

    /** Камера недоступна, пока приложение свёрнуто: не комментируем старый кадр. */
    fun cameraPaused() {
        hasFrame = false
    }

    /** Если стало тихо, просим модель прокомментировать картинку. */
    private val commentTick = object : Runnable {
        override fun run() {
            if (closed) return
            val now = SystemClock.elapsedRealtime()
            if (busy) lastActivity = now
            // Не обрываем песню или рассказ на середине.
            if (everReady && !busy && now - lastUserSpeech >= IDLE_STOP_MS) {
                end("ИИ выключен: 1 минута без разговора. Это экономит батарею.")
                return
            }
            val waiting = promptSentAt != 0L && now - promptSentAt < REPLY_TIMEOUT_MS
            if (commentary && ready && hasFrame && !busy && !waiting && now - lastActivity >= Chatter.quietMs(unanswered)) {
                socket?.send(LiveProtocol.text(Chatter.prompt(comments++, recent)))
                unanswered++
                promptSentAt = now
            }
            handler.postDelayed(this, 500)
        }
    }

    fun connect() {
        thread {
            runCatching { listLiveModels() }
                .onSuccess { found ->
                    ui {
                        val ordered = if (libraryVoice) found.sortedByDescending { Voices.supportsLibrary(it) } else found
                        models = ordered.take(4)
                        if (models.isEmpty()) end("Для этого ключа нет моделей с голосовым режимом.")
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
        val opened = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                // Правило об акценте стоит и в начале, и после длинной памяти, чтобы не терялось.
                val prompt = accentRule + "\n\n" + LIVE_PROMPT + "\n\n" + listener.memory() + "\n\n" + accentRule
                webSocket.send(LiveProtocol.setup(model, prompt, GeminiAgent.tools(), voice, libraryVoice))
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
        socket = opened
        handler.postDelayed({
            if (!closed && !ready && socket === opened) opened.cancel()
        }, 15_000)
    }

    private fun lost(webSocket: WebSocket, reason: String) = ui {
        if (webSocket !== socket) return@ui
        val now = SystemClock.elapsedRealtime()
        if (now - lastReconnect > 60_000) reconnects = 0
        if (everReady && reconnects < 3) {
            // Google ограничивает длину сессии, и сеть может пропадать: подключаемся заново.
            reconnects++
            lastReconnect = now
            ready = false
            promptSentAt = 0L
            socket = null
            listener.onStatus("Переподключаюсь…")
            handler.postDelayed({ if (!closed) open() }, reconnects * 1_000L)
        } else if (!everReady && attempt + 1 < models.size) {
            // Модель не приняла настройки — пробуем следующую.
            attempt++
            open()
        } else {
            end("Соединение закрыто: $reason")
        }
    }

    private fun receive(webSocket: WebSocket, message: String) {
        val event = runCatching { LiveProtocol.parse(message) }.getOrNull() ?: return
        ui {
            if (webSocket !== socket) return@ui
            if (event.setupComplete && !ready) {
                ready = true
                if (everReady) {
                    listener.onStatus("ИИ видит и слушает")
                } else {
                    everReady = true
                    VoiceConsent.voiceActive = true
                    lastUserSpeech = SystemClock.elapsedRealtime()
                    runCatching { startAudio() }
                        .onSuccess {
                            listener.onStatus("ИИ видит и слушает")
                            // Первый комментарий — через пару секунд после подключения.
                            lastActivity = SystemClock.elapsedRealtime() - Chatter.quietMs(0) + 2_000
                            handler.post(commentTick)
                        }
                        .onFailure { end("Не удалось включить звук: ${it.message}") }
                }
                if (closed) return@ui
            }
            if (event.interrupted) interrupt()
            if (customVoice == null) event.audio.forEach {
                playing = true
                speech.put(generation to Base64.decode(it, Base64.DEFAULT))
            } else {
                // Сервер считает, что уже всё сказал, а озвучка ещё идёт: перебиваем сами.
                if (event.heard.count { it.isLetter() } >= 3 && busy) interrupt()
                sentences.add(event.said).forEach { say(it) }
                if (event.turnComplete) sentences.flush()?.let { say(it) }
            }
            if (event.heard.isNotEmpty() || event.audio.isNotEmpty()) lastActivity = SystemClock.elapsedRealtime()
            listener.onTranscript("Вы", event.heard)
            listener.onTranscript("ASTRA AI", event.said)
            phrase.append(event.said)
            if (event.heard.isNotEmpty() && !playing) VoiceConsent.hear(event.heard)
            if (event.heard.isNotEmpty()) {
                screenSteps = 0
                unanswered = 0
                lastUserSpeech = SystemClock.elapsedRealtime()
            }
            // Выполнение команды по экрану — тоже активность.
            if (event.toolCalls.isNotEmpty()) lastUserSpeech = SystemClock.elapsedRealtime()
            if (event.toolCalls.isNotEmpty()) {
                val screen = event.toolCalls.any { it.name == "screen_action" }
                if (screen) screenSteps++
                // Даём экрану обновиться после предыдущего действия.
                handler.postDelayed({
                    if (closed || webSocket !== socket) return@postDelayed
                    val signals = listener.faceSignals()
                    webSocket.send(LiveProtocol.toolResponse(event.toolCalls.map {
                        it to if (it.name == "screen_action" && screenSteps > MAX_SCREEN_STEPS) {
                            JSONObject().put("done", false).put("reason", "Слишком много действий подряд. Спроси пользователя, продолжать ли.")
                        } else GeminiAgent.runTool(it.name, it.args, signals, device = listener::device)
                    }))
                }, when {
                    // Расшифровка «да» может прийти чуть позже вызова инструмента.
                    event.toolCalls.any { it.args?.optString("action") == "confirm" } -> 1_800L
                    screen -> 900L
                    else -> 0L
                })
            }
            if (event.turnComplete) {
                promptSentAt = 0L
                lastActivity = SystemClock.elapsedRealtime()
                if (phrase.isNotBlank()) recent.addLast(phrase.toString().trim())
                while (recent.size > 6) recent.removeFirst()
                phrase.clear()
                listener.onTurnComplete()
            }
            if (event.goAway) listener.onStatus("Сессия скоро завершится")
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
                // До подтверждения настроек звук слать нельзя.
                val ws = socket?.takeIf { ready } ?: continue
                if (ws.queueSize() < 500_000) {
                    ws.send(LiveProtocol.audio(Base64.encodeToString(chunk, 0, read, Base64.NO_WRAP)))
                }
            }
            runCatching { mic.release() }
        }
        if (customVoice != null) thread { speakLoop() }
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

    private fun say(text: String) {
        speaking.incrementAndGet()
        toSpeak.put(generation to text)
    }

    /** Поток озвучки своим голосом: по предложению за раз, чтобы порядок не путался. */
    private fun speakLoop() {
        while (!closed) {
            val (turn, text) = toSpeak.poll(200, TimeUnit.MILLISECONDS) ?: continue
            val voice = customVoice
            if (voice != null && turn == generation) {
                runCatching {
                    val call = CustomVoice.speakCall(apiKey, voice, text)
                    speakCall = call
                    CustomVoice.speak(call, { !closed && turn == generation }) {
                        playing = true
                        speech.put(turn to Base64.decode(it, Base64.DEFAULT))
                    }
                }.onFailure {
                    if (!closed && turn == generation) ui {
                        customVoice = null
                        listener.onStatus("Свой голос не сработал (${it.message}). Говорю обычным.")
                    }
                }
            }
            speaking.decrementAndGet()
        }
    }

    private fun interrupt() {
        generation++
        sentences.clear()
        speakCall?.cancel()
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
        speakCall?.cancel()
        VoiceConsent.voiceActive = false
        VoiceConsent.reset()
        handler.removeCallbacksAndMessages(null)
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
