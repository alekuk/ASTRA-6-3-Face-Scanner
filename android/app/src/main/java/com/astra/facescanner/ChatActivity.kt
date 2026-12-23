package com.astra.facescanner

import android.app.AlertDialog
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Чат с агентом Gemini. Ключ пользователь вводит сам; он не входит в APK. */
class ChatActivity : ComponentActivity() {
    companion object {
        const val EXTRA_FACE_SIGNALS = "faceSignals"
    }

    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var send: Button
    private lateinit var shareSignals: CheckBox
    private val dialogMemory by lazy { Memory(File(filesDir, "memory.json")) }
    @Volatile private var visible = false
    private val executor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("astra_ai", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val signals = intent.getStringExtra(EXTRA_FACE_SIGNALS)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 12, 24))
        }
        val settings = Button(this).apply {
            text = "Настройки"
            setOnClickListener { showSettings() }
        }
        shareSignals = CheckBox(this).apply {
            text = if (signals != null) "Передавать ИИ показатели последнего скана" else "Нет данных скана"
            isEnabled = signals != null
            setTextColor(Color.rgb(180, 195, 220))
        }
        log = TextView(this).apply {
            text = "ASTRA AI: Здравствуйте! Чем помочь?"
            textSize = 16f
            setTextColor(Color.WHITE)
            setTextIsSelectable(true)
        }
        dialogMemory.messages().forEach { (role, text) ->
            log.append("\n\n" + (if (role == "user") "Вы: " else "ASTRA AI: ") + text)
        }
        scroll = ScrollView(this).apply { addView(log) }
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        val forget = Button(this).apply {
            text = "Очистить память"
            setOnClickListener {
                AlertDialog.Builder(this@ChatActivity)
                    .setMessage("Удалить все разговоры и запомненные имена?\n\n" +
                        dialogMemory.facts().joinToString("\n").ifEmpty { "Имён и фактов пока нет." })
                    .setPositiveButton("Удалить") { _, _ ->
                        dialogMemory.clear()
                        log.text = "ASTRA AI: Память очищена."
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        }
        input = EditText(this).apply {
            hint = "Сообщение"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            maxLines = 4
            filters = arrayOf(InputFilter.LengthFilter(4000))
        }
        send = Button(this).apply {
            text = "Отправить"
            setOnClickListener { sendMessage(signals) }
        }
        root.addView(settings)
        root.addView(forget)
        root.addView(shareSignals)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(input, LinearLayout.LayoutParams(-1, -2))
        root.addView(send, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(24 + bars.left, 24 + bars.top, 24 + bars.right, 24 + bars.bottom)
            insets
        }
        if (prefs.getString("apiKey", "").isNullOrEmpty()) showSettings()
    }

    private fun showSettings() {
        val key = EditText(this).apply {
            hint = "Ключ Gemini API"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("apiKey", ""))
        }
        val model = EditText(this).apply {
            hint = "Модель (${GeminiAgent.DEFAULT_MODEL})"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(prefs.getString("model", ""))
        }
        val help = TextView(this).apply {
            text = "Ключ: aistudio.google.com/apikey\nХранится только на этом телефоне."
            setTextIsSelectable(true)
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 16, 40, 0)
            addView(help)
            addView(key)
            addView(model)
        }
        AlertDialog.Builder(this)
            .setTitle("Настройки Gemini")
            .setView(form)
            .setPositiveButton("Сохранить") { _, _ ->
                prefs.edit()
                    .putString("apiKey", key.text.toString().filterNot { it.isWhitespace() })
                    .putString("model", model.text.toString().trim().removePrefix("models/"))
                    .apply()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun sendMessage(signals: String?) {
        val message = input.text.toString().trim()
        if (message.isEmpty()) return
        val apiKey = prefs.getString("apiKey", "").orEmpty()
        if (apiKey.isEmpty()) {
            showSettings()
            return
        }
        val model = prefs.getString("model", "").orEmpty().ifEmpty { GeminiAgent.DEFAULT_MODEL }
        val faceSignals = if (shareSignals.isChecked && signals != null) JSONObject(signals) else null
        val previous = dialogMemory.messages()

        send.isEnabled = false
        input.text.clear()
        append("Вы: $message")

        executor.execute {
            val result = runCatching {
                GeminiAgent(
                    { name, body -> post(name, apiKey, body) }, model,
                    notes = dialogMemory.factsPrompt(),
                    device = { tool, args ->
                        DeviceCommands.run(applicationContext, tool, args, visible || Settings.canDrawOverlays(applicationContext))
                    }
                ).reply(previous, message, faceSignals)
            }
            result.onSuccess { dialogMemory.add(message, it) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                send.isEnabled = true
                result.onSuccess { answer ->
                    append("ASTRA AI: $answer")
                }.onFailure {
                    input.setText(message)
                    append("Ошибка: ${it.message ?: "нет связи с Gemini"}")
                }
            }
        }
    }

    private fun post(model: String, apiKey: String, body: String): HttpReply {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${Uri.encode(model)}:generateContent"
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 70_000
            connection.doOutput = true
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("x-goog-api-key", apiKey)
            connection.outputStream.use { it.write(body.toByteArray()) }

            val code = connection.responseCode
            val stream = if (code == 200) connection.inputStream else connection.errorStream
            return HttpReply(code, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }

    private fun append(line: String) {
        log.append("\n\n$line")
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onStart() {
        super.onStart()
        visible = true
    }

    override fun onStop() {
        super.onStop()
        visible = false
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }
}
