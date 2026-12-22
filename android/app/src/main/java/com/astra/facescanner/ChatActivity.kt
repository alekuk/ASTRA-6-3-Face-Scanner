package com.astra.facescanner

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Чат с агентом Gemini. Ключ Gemini есть только на сервере. */
class ChatActivity : ComponentActivity() {
    companion object {
        const val EXTRA_FACE_SIGNALS = "faceSignals"
    }

    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var send: Button
    private lateinit var shareSignals: CheckBox
    private val history = mutableListOf<JSONObject>()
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
        scroll = ScrollView(this).apply { addView(log) }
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
        if (prefs.getString("url", "").isNullOrEmpty()) showSettings()
    }

    private fun showSettings() {
        val url = EditText(this).apply {
            hint = "https://адрес-сервера"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.getString("url", ""))
        }
        val token = EditText(this).apply {
            hint = "Токен доступа (ASTRA_APP_TOKEN)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("token", ""))
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 16, 40, 0)
            addView(url)
            addView(token)
        }
        AlertDialog.Builder(this)
            .setTitle("Сервер ASTRA AI")
            .setView(form)
            .setPositiveButton("Сохранить") { _, _ ->
                prefs.edit()
                    .putString("url", url.text.toString().trim().trimEnd('/'))
                    .putString("token", token.text.toString().trim())
                    .apply()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun sendMessage(signals: String?) {
        val message = input.text.toString().trim()
        if (message.isEmpty()) return
        val url = prefs.getString("url", "").orEmpty()
        if (!url.startsWith("https://")) {
            showSettings()
            return
        }
        val token = prefs.getString("token", "").orEmpty()
        val body = JSONObject()
            .put("message", message)
            .put("history", JSONArray(history.takeLast(12)))
        if (shareSignals.isChecked && signals != null) body.put("faceSignals", JSONObject(signals))

        send.isEnabled = false
        input.text.clear()
        append("Вы: $message")

        executor.execute {
            val result = runCatching { request("$url/chat", token, body.toString()) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                send.isEnabled = true
                result.onSuccess { answer ->
                    history.add(JSONObject().put("role", "user").put("text", message))
                    history.add(JSONObject().put("role", "model").put("text", answer))
                    append("ASTRA AI: $answer")
                }.onFailure {
                    input.setText(message)
                    append("Ошибка: ${it.message ?: "нет связи с сервером"}")
                }
            }
        }
    }

    private fun request(url: String, token: String, body: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 70_000
            connection.doOutput = true
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (token.isNotEmpty()) connection.setRequestProperty("Authorization", "Bearer $token")
            connection.outputStream.use { it.write(body.toByteArray()) }

            val ok = connection.responseCode == 200
            val stream = if (ok) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (!ok || json == null) {
                throw IOException(json?.optString("error")?.ifEmpty { null } ?: "Ответ сервера: ${connection.responseCode}")
            }
            return json.getString("answer")
        } finally {
            connection.disconnect()
        }
    }

    private fun append(line: String) {
        log.append("\n\n$line")
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }
}
