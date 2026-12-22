package com.astra.facescanner

import android.Manifest
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.astra.facescanner.openai.AstraClient
import com.astra.facescanner.openai.AstraException
import com.astra.facescanner.openai.AuthException
import com.astra.facescanner.openai.Connection
import com.astra.facescanner.openai.OpenAiAuth
import com.astra.facescanner.openai.update
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class MainActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var answer: TextView
    private lateinit var answerPanel: ScrollView
    private lateinit var primaryButton: Button
    private lateinit var connectionLabel: TextView
    private lateinit var store: SecureStore
    private lateinit var auth: OpenAiAuth
    private val astra = AstraClient()
    private val executor = Executors.newSingleThreadExecutor()
    private val network = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Set when the next camera frame should be sent to Astra. */
    private val frameRequest = AtomicReference<((ByteArray?) -> Unit)?>(null)
    private var asking = false

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status.show("Доступ к камере не предоставлен")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SecureStore(this)
        auth = OpenAiAuth(store)
        window.statusBarColor = BACKGROUND
        window.navigationBarColor = BACKGROUND

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(BACKGROUND)
            setPadding(dp(12), dp(12), dp(12), dp(8))
        }
        val title = label("ASTRA 6.3\nFACE SCANNER", 24f, ACCENT)
        status = label("ИНИЦИАЛИЗАЦИЯ СКАНЕРА…", 16f, Color.WHITE).apply { setPadding(0, dp(8), 0, dp(8)) }
        preview = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        details = label("Анализ мимики и ориентиров лица\nЭто не детектор лжи.", 14f, MUTED)
            .apply { setPadding(0, dp(8), 0, dp(8)) }
        answer = label("", 15f, Color.WHITE).apply {
            gravity = Gravity.START
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextIsSelectable(true)
        }
        answerPanel = ScrollView(this).apply {
            setBackgroundColor(PANEL)
            addView(answer)
            visibility = View.GONE
        }
        primaryButton = Button(this).apply {
            isAllCaps = false
            textSize = 16f
            backgroundTintList = ColorStateList.valueOf(ACCENT)
            setTextColor(BACKGROUND)
            setOnClickListener { onPrimaryClick() }
        }
        connectionLabel = label("", 13f, MUTED).apply {
            gravity = Gravity.START
            setOnClickListener {
                if (store.load().connection == Connection.CHATGPT_PLAN) openInBrowser(USAGE_URL)
            }
        }
        val settingsButton = Button(this).apply {
            text = "Настройки"
            isAllCaps = false
            setOnClickListener { showSettings() }
        }
        val connectionRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(connectionLabel, LinearLayout.LayoutParams(0, -2, 1f))
            addView(settingsButton)
        }

        root.addView(title)
        root.addView(status)
        root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1.3f))
        root.addView(details)
        root.addView(answerPanel, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(primaryButton, LinearLayout.LayoutParams(-1, -2))
        root.addView(connectionRow, LinearLayout.LayoutParams(-1, -2))
        root.addView(label("Снимок уходит в OpenAI только по кнопке «Спросить Astra».", 12f, MUTED))
        setContentView(root)

        // Android 15+ draws apps behind the system bars, so keep the content clear of them.
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(dp(12) + bars.left, dp(12) + bars.top, dp(12) + bars.right, dp(8) + bars.bottom)
            insets
        }

        if (hasCameraPermission()) startCamera() else permission.launch(Manifest.permission.CAMERA)
    }

    override fun onStart() {
        super.onStart()
        SignInService.listener = ::onSignInEvent
        render()
    }

    override fun onStop() {
        SignInService.listener = null
        super.onStop()
    }

    private fun render() {
        val data = store.load()
        val session = data.chatGpt
        val signingIn = SignInService.inProgress
        primaryButton.text = when {
            signingIn -> "Отменить вход"
            data.connection == Connection.NONE -> "Continue with ChatGPT"
            asking -> "Astra думает…"
            else -> "Спросить Astra"
        }
        primaryButton.isEnabled = signingIn || !asking
        primaryButton.alpha = if (primaryButton.isEnabled) 1f else 0.5f
        connectionLabel.text = when {
            signingIn -> "Ждём подтверждения в браузере…"
            data.connection == Connection.CHATGPT_PLAN ->
                "Using ChatGPT plan · Manage usage ↗" + session?.email?.let { "\n$it" }.orEmpty()
            data.connection == Connection.API_KEY -> "GPT-6.3 Astra через API-ключ"
            session?.signedIn == true -> "Вход выполнен, но тратить план ChatGPT не разрешено."
            else -> "Astra не подключена. Нет Plus, Pro или Business? Добавьте API-ключ в настройках."
        }
    }

    private fun onPrimaryClick() {
        when {
            SignInService.inProgress -> SignInService.cancel()
            store.load().connection == Connection.NONE -> startSignIn()
            else -> askAstra()
        }
    }

    private fun startSignIn() {
        showAnswer("Открываю вход в ChatGPT в браузере…")
        SignInService.start(this)
        render()
    }

    private fun onSignInEvent(event: SignInService.Event) {
        when (event) {
            is SignInService.Event.OpenBrowser -> if (!openInBrowser(event.url)) {
                SignInService.cancel()
                showAnswer("Не нашёл браузер для входа.")
            }
            is SignInService.Event.Finished -> {
                showAnswer(event.message)
                if (event.planConnected && !store.load().welcomeShown) showWelcome()
            }
        }
        render()
    }

    private fun askAstra() {
        if (asking) return
        if (!hasCameraPermission()) {
            permission.launch(Manifest.permission.CAMERA)
            return
        }
        if (!store.load().consentToSend) {
            AlertDialog.Builder(this)
                .setTitle("Отправить снимок в OpenAI?")
                .setMessage(
                    "Кадр с фронтальной камеры уйдёт в OpenAI, и GPT-6.3 Astra опишет, что на нём видно. " +
                        "Приложение снимок не сохраняет. Снимайте только тех, кто на это согласен.",
                )
                .setPositiveButton("Отправить") { _, _ ->
                    store.update { it.copy(consentToSend = true) }
                    askAstra()
                }
                .setNegativeButton("Отмена", null)
                .show()
            return
        }
        asking = true
        render()
        showAnswer("Делаю снимок…")
        val request: (ByteArray?) -> Unit = { jpeg -> ui { onSnapshot(jpeg) } }
        frameRequest.set(request)
        main.postDelayed({ if (frameRequest.compareAndSet(request, null)) onSnapshot(null) }, 4_000)
    }

    private fun onSnapshot(jpeg: ByteArray?) {
        if (jpeg == null) {
            finishAsking("Не получилось сделать снимок. Проверьте, что камера работает.")
            return
        }
        showAnswer("Astra смотрит на снимок…")
        network.execute {
            var limitReached = false
            val text = try {
                val data = store.load()
                val bearer = when (data.connection) {
                    Connection.CHATGPT_PLAN -> auth.planAccessToken()
                    Connection.API_KEY -> data.apiKey!!
                    Connection.NONE -> throw AuthException("not_connected", "Astra не подключена.")
                }
                val usingPlan = data.connection == Connection.CHATGPT_PLAN
                astra.describe(bearer, usingPlan, jpeg) { partial -> ui { showAnswer(partial) } }
            } catch (e: AstraException) {
                limitReached = e.code == AstraClient.USAGE_LIMIT
                e.message!!
            } catch (e: AuthException) {
                e.message!!
            } catch (e: IOException) {
                "Нет связи с OpenAI. Проверьте интернет."
            } catch (e: Exception) {
                "Не получилось получить ответ (${e.javaClass.simpleName})."
            }
            ui {
                finishAsking(text)
                if (limitReached) showUsageLimit()
            }
        }
    }

    private fun finishAsking(text: String) {
        asking = false
        showAnswer(text)
        render()
    }

    private fun showSettings() {
        val data = store.load()
        val session = data.chatGpt
        val titles = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        fun item(title: String, action: () -> Unit) {
            titles.add(title)
            actions.add(action)
        }
        if (SignInService.inProgress) {
            item("Отменить вход") { SignInService.cancel() }
        } else if (session?.planUsage != true) {
            item("Continue with ChatGPT") { startSignIn() }
        }
        if (session?.signedIn == true) item("Выйти из ChatGPT") { signOut() }
        if (session != null && !session.signedIn && !SignInService.inProgress) {
            item("Другой аккаунт ChatGPT") {
                store.update { it.copy(chatGpt = null) }
                startSignIn()
            }
        }
        if (data.connection == Connection.CHATGPT_PLAN) item("Manage usage") { openInBrowser(USAGE_URL) }
        item(if (data.apiKey == null) "Ввести API-ключ" else "Заменить API-ключ") { showKeyDialog() }
        if (data.apiKey != null) {
            item("Удалить API-ключ") {
                store.update { it.copy(apiKey = null, preferApiKey = false) }
                render()
            }
        }
        if (data.apiKey != null && session?.planUsage == true) {
            item(if (data.preferApiKey) "Тратить план ChatGPT" else "Тратить API-ключ") {
                store.update { it.copy(preferApiKey = !it.preferApiKey) }
                render()
            }
        }
        AlertDialog.Builder(this)
            .setTitle("GPT-6.3 Astra")
            .setItems(titles.toTypedArray()) { _, index -> actions[index]() }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun showKeyDialog() {
        val input = EditText(this).apply {
            hint = "sk-…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("API-ключ OpenAI")
            .setMessage(
                "Ключ с platform.openai.com. Запросы оплачиваются отдельно от подписки ChatGPT. " +
                    "Ключ хранится в зашифрованном виде только на этом телефоне.",
            )
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ -> saveKey(input.text.toString().trim()) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun saveKey(key: String) {
        if (key.isEmpty() || key.any { it.code !in 33..126 }) {
            showAnswer("Это не похоже на API-ключ: в нём не должно быть пробелов и русских букв.")
            return
        }
        val data = store.update { it.copy(apiKey = key) }
        showAnswer(
            if (data.connection == Connection.API_KEY) "Ключ сохранён. Нажмите «Спросить Astra»."
            else "Ключ сохранён. Сейчас используется план ChatGPT; переключить можно в настройках.",
        )
        render()
    }

    private fun signOut() {
        showAnswer("Выхожу из ChatGPT…")
        network.execute {
            val revoked = auth.signOut()
            ui {
                showAnswer(
                    if (revoked) "Вы вышли из ChatGPT."
                    else "Вы вышли, но отзыв доступа не подтверждён. Отключите приложение в настройках ChatGPT.",
                )
                render()
            }
        }
    }

    private fun showWelcome() {
        store.update { it.copy(welcomeShown = true) }
        AlertDialog.Builder(this)
            .setTitle("Вы используете свой план ChatGPT")
            .setMessage(
                "Запросы к Astra из этого приложения расходуют лимит вашего плана. " +
                    "Следить за расходом и менять лимит можно в настройках ChatGPT.",
            )
            .setPositiveButton("Понятно", null)
            .show()
    }

    private fun showUsageLimit() {
        AlertDialog.Builder(this)
            .setTitle("Достигнут лимит")
            .setMessage("Проверьте лимит плана ChatGPT и лимит этого приложения в настройках ChatGPT.")
            .setPositiveButton("Manage usage") { _, _ -> openInBrowser(USAGE_URL) }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun openInBrowser(url: String): Boolean {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        // Only browsers may handle it, so an installed app cannot take over the sign-in page.
        val browsersOnly = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        return try {
            startActivity(Intent(view).apply { selector = browsersOnly })
            true
        } catch (e: ActivityNotFoundException) {
            try {
                startActivity(view)
                true
            } catch (e: ActivityNotFoundException) {
                false
            }
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val previewUseCase = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val options = FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .build()
            val detector = FaceDetection.getClient(options)

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { proxy ->
                frameRequest.getAndSet(null)?.invoke(runCatching { proxy.toJpeg() }.getOrNull())
                val media = proxy.image
                if (media == null) { proxy.close(); return@setAnalyzer }
                val input = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                detector.process(input)
                    .addOnSuccessListener { faces ->
                        runOnUiThread {
                            if (faces.isEmpty()) {
                                status.show("ЛИЦО НЕ ОБНАРУЖЕНО")
                                details.show("Расположитесь перед камерой при хорошем освещении.")
                            } else {
                                val face = faces.first()
                                status.show("ЛИЦО ОБНАРУЖЕНО • ${faces.size}")
                                val smile = face.smilingProbability?.let { "${(it * 100).toInt()}%" } ?: "нет данных"
                                val left = face.leftEyeOpenProbability?.let { "${(it * 100).toInt()}%" } ?: "нет данных"
                                val right = face.rightEyeOpenProbability?.let { "${(it * 100).toInt()}%" } ?: "нет данных"
                                details.show(
                                    "Сигналы ML Kit (не диагноз эмоций):\n" +
                                        "Вероятность улыбки: $smile\n" +
                                        "Левый глаз открыт: $left • Правый: $right\n" +
                                        "Результаты не показывают правдивость или ложь.",
                                )
                            }
                        }
                    }
                    .addOnFailureListener { runOnUiThread { status.show("АНАЛИЗ НЕДОСТУПЕН") } }
                    .addOnCompleteListener { proxy.close() }
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, previewUseCase, analysis)
            } catch (e: Exception) {
                status.show("Не удалось запустить камеру")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** The current frame as an upright JPEG. */
    private fun ImageProxy.toJpeg(): ByteArray {
        val bitmap = toBitmap()
        val upright = Matrix().apply { postRotate(imageInfo.rotationDegrees.toFloat()) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, upright, true)
        return ByteArrayOutputStream().also { rotated.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun showAnswer(text: String) {
        answer.show(text)
        answerPanel.visibility = View.VISIBLE
    }

    private fun ui(action: () -> Unit) {
        main.post { if (!isDestroyed) action() }
    }

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(color)
    }

    // Skipping unchanged text avoids a relayout on every camera frame.
    private fun TextView.show(value: String) {
        if (text.toString() != value) text = value
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
        network.shutdown()
    }

    private companion object {
        val BACKGROUND = Color.rgb(8, 12, 24)
        val PANEL = Color.rgb(18, 26, 48)
        val ACCENT = Color.rgb(72, 220, 255)
        val MUTED = Color.rgb(180, 195, 220)
        const val USAGE_URL = "https://chatgpt.com/settings/usage"
    }
}
