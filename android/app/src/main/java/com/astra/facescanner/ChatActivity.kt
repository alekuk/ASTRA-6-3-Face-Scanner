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
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Чат с агентом: Gemini или Arena API. Ключи пользователь вводит сам; они не входят в APK. */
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
        if (prefs.getString("apiKey", "").isNullOrEmpty() && prefs.getString("arenaKey", "").isNullOrEmpty()) showSettings()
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
        val arenaKey = EditText(this).apply {
            hint = "Ключ Arena API (необязательно)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("arenaKey", ""))
        }
        val arenaModel = EditText(this).apply {
            hint = "Модель Arena"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(prefs.getString("arenaModel", ""))
        }
        val pick = Button(this).apply {
            text = "Выбрать модель Arena"
            setOnClickListener { pickArenaModel(arenaKey.text.toString().filterNot { it.isWhitespace() }, arenaModel) }
        }
        val arenaHelp = TextView(this).apply {
            text = "\nArena (только этот текстовый чат): platform.arena.ai → Keys. Запросы платные, с баланса Arena. " +
                "Если ключ Arena заполнен, чат отвечает через Arena; в неё уходят переписка и запомненные факты. " +
                "Голосовой ИИ всегда работает через Gemini."
            setTextIsSelectable(true)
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
            addView(arenaHelp)
            addView(arenaKey)
            addView(arenaModel)
            addView(pick)
        }
        AlertDialog.Builder(this)
            .setTitle("Настройки ИИ")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("Сохранить") { _, _ ->
                prefs.edit()
                    .putString("apiKey", key.text.toString().filterNot { it.isWhitespace() })
                    .putString("model", model.text.toString().trim().removePrefix("models/"))
                    .putString("arenaKey", arenaKey.text.toString().filterNot { it.isWhitespace() })
                    .putString("arenaModel", arenaModel.text.toString().trim())
                    .apply()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun pickArenaModel(key: String, field: EditText) {
        if (key.isEmpty()) {
            field.error = "Сначала введите ключ Arena"
            return
        }
        executor.execute {
            val result = runCatching {
                val reply = arena("/models", key, null)
                if (reply.code != 200) throw IOException(ArenaAgent.describeError(reply.code, reply.body))
                ArenaAgent.models(reply.body)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val names = result.getOrNull()
                val dialog = AlertDialog.Builder(this).setTitle("Модель Arena")
                if (names.isNullOrEmpty()) {
                    dialog.setMessage(result.exceptionOrNull()?.message ?: "Список моделей пуст.")
                } else {
                    dialog.setItems(names.toTypedArray()) { _, i -> field.setText(names[i]) }
                }
                dialog.setNegativeButton("Закрыть", null).show()
            }
        }
    }

    private fun arena(path: String, key: String, body: String?): HttpReply =
        http(ArenaAgent.BASE_URL + path, "Authorization", "Bearer $key", body)

    private fun sendMessage(signals: String?) {
        val message = input.text.toString().trim()
        if (message.isEmpty()) return
        val apiKey = prefs.getString("apiKey", "").orEmpty()
        val arenaKey = prefs.getString("arenaKey", "").orEmpty()
        val arenaModel = prefs.getString("arenaModel", "").orEmpty()
        if (arenaKey.isEmpty() && apiKey.isEmpty() || arenaKey.isNotEmpty() && arenaModel.isEmpty()) {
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
                val device = { tool: String, args: JSONObject? ->
                    DeviceCommands.run(applicationContext, tool, args, visible || Settings.canDrawOverlays(applicationContext))
                }
                if (arenaKey.isNotEmpty()) {
                    ArenaAgent({ arena("/chat/completions", arenaKey, it) }, arenaModel, device, dialogMemory.factsPrompt())
                        .reply(previous, message, faceSignals)
                } else {
                    GeminiAgent(
                        { name, body -> post(name, apiKey, body) }, model,
                        notes = dialogMemory.factsPrompt(), device = device
                    ).reply(previous, message, faceSignals)
                }
            }
            result.onSuccess { dialogMemory.add(message, it) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                send.isEnabled = true
                result.onSuccess { answer ->
                    append("ASTRA AI: $answer")
                }.onFailure {
                    input.setText(message)
                    append("Ошибка: ${it.message ?: "нет связи с ИИ"}")
                }
            }
        }
    }

    private fun post(model: String, apiKey: String, body: String): HttpReply = http(
        "https://generativelanguage.googleapis.com/v1beta/models/${Uri.encode(model)}:generateContent",
        "x-goog-api-key", apiKey, body
    )

    /** GET, если body == null, иначе POST с JSON. */
    private fun http(url: String, header: String, value: String, body: String?): HttpReply {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 70_000
            // Ключ не должен уйти на другой адрес.
            connection.instanceFollowRedirects = false
            connection.setRequestProperty(header, value)
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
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
