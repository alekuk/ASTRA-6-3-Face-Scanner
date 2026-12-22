package com.astra.facescanner

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.astra.facescanner.openai.AstraException
import com.astra.facescanner.openai.SpeechClient
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Reads text aloud, with the phone's own voice or with OpenAI's. Call from the main thread.
 * A new utterance replaces the previous one; `done` runs once, with a message if it failed.
 */
class Speaker(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val player = Executors.newCachedThreadPool()
    private val openAi = SpeechClient()

    @Volatile private var current = 0 // the utterance that may still be heard
    @Volatile private var track: AudioTrack? = null
    private var done: ((String?) -> Unit)? = null

    /** True from the start of an utterance until it has been heard or stopped. */
    val busy get() = done != null

    private var phoneReady = false
    private var phoneProblem: String? = null
    private var waitingForPhone: (() -> Unit)? = null

    // Android may report the engine status from inside this constructor, hence the post.
    private val phone: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        main.post { onPhoneReady(status) }
    }

    private fun onPhoneReady(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            phoneProblem = "На телефоне не работает синтез речи."
        } else {
            // A little lower and slower suits the toastmaster better.
            phone.setPitch(0.85f)
            phone.setSpeechRate(0.95f)
            phone.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) = finishLater(utteranceId?.toIntOrNull(), null)

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) =
                    finishLater(utteranceId?.toIntOrNull(), "Телефон не смог это прочитать.")

                override fun onStop(utteranceId: String?, interrupted: Boolean) =
                    finishLater(utteranceId?.toIntOrNull(), null)
            })
        }
        phoneReady = true
        waitingForPhone?.invoke()
        waitingForPhone = null
    }

    fun sayWithPhone(text: String, voiceName: String?, onDone: (String?) -> Unit) {
        val id = begin(onDone)
        val speak = speak@{
            if (id != current) return@speak
            phoneProblem?.let {
                finish(id, it)
                return@speak
            }
            // Checked every time: the voice may have been installed a minute ago.
            val language = phone.setLanguage(Locale("ru", "RU"))
            if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
                finish(id, "На телефоне нет русского голоса. Установите его в настройках синтеза речи.")
                return@speak
            }
            voiceName?.let { name -> russianVoices().firstOrNull { it.name == name }?.let { phone.setVoice(it) } }
            if (phone.speak(text, TextToSpeech.QUEUE_FLUSH, null, id.toString()) != TextToSpeech.SUCCESS) {
                finish(id, "Телефон не смог это прочитать.")
            }
        }
        if (phoneReady) speak() else waitingForPhone = speak
    }

    /** Installed Russian voices that work offline, in a stable order. */
    fun russianVoices() = runCatching {
        phone.voices.orEmpty()
            .filter {
                it.locale.language == "ru" && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
            }
            .sortedBy { it.name }
    }.getOrDefault(emptyList())

    fun sayWithOpenAi(apiKey: String, text: String, onDone: (String?) -> Unit) {
        val id = begin(onDone)
        player.execute {
            var output: AudioTrack? = null
            var problem: String? = null
            try {
                openAi.speak(apiKey, text, cancelled = { id != current }) { audio ->
                    val target = output ?: newTrack().also {
                        output = it
                        track = it
                        it.play()
                    }
                    target.write(audio, 0, audio.size)
                }
                val target = output
                if (target != null && id == current) {
                    // Writing a buffer of silence returns once the speech before it has been played.
                    val silence = ByteArray(target.bufferSizeInFrames * 2)
                    target.write(silence, 0, silence.size)
                    Thread.sleep(200) // the device's own output delay
                }
            } catch (e: AstraException) {
                problem = e.message
            } catch (e: IOException) {
                problem = "Нет связи с OpenAI."
            } catch (e: Exception) {
                problem = "Ошибка звука (${e.javaClass.simpleName})."
            } finally {
                if (track === output) track = null
                output?.release()
            }
            finishLater(id, problem)
        }
    }

    private fun newTrack(): AudioTrack {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minimum = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        return AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minimum, SAMPLE_RATE / 2)) // a quarter of a second
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    /** Silences whatever is being said; its `done` is dropped. */
    fun stop() {
        current++
        done = null
        waitingForPhone = null
        runCatching { phone.stop() }
        runCatching {
            track?.pause()
            track?.flush()
        }
    }

    fun release() {
        stop()
        player.shutdown()
        phone.shutdown()
    }

    private fun begin(onDone: (String?) -> Unit): Int {
        stop()
        done = onDone
        return current
    }

    private fun finishLater(id: Int?, problem: String?) {
        main.post { if (id != null) finish(id, problem) }
    }

    private fun finish(id: Int, problem: String?) {
        if (id != current) return
        val callback = done
        done = null
        callback?.invoke(problem)
    }

    private companion object {
        const val SAMPLE_RATE = 24_000
    }
}
