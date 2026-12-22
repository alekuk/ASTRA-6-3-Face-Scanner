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
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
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
import com.astra.facescanner.narration.Narrator
import com.astra.facescanner.openai.AccountData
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
    private lateinit var onceButton: Button
    private lateinit var connectionLabel: TextView
    private lateinit var narratorLabel: TextView
    private lateinit var store: SecureStore
    private lateinit var auth: OpenAiAuth
    private lateinit var speaker: Speaker
    private val astra = AstraClient()
    private val narrator by lazy { Narrator(NarrationHost()) }
    private val executor = Executors.newSingleThreadExecutor()
    private val network = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Set when the next camera frame should be sent to Astra. */
    private val frameRequest = AtomicReference<((ByteArray?) -> Unit)?>(null)
    private var asking = false // a single snapshot is in progress
    private var visible = false
    private var dialogOpen = false // a dialog that comes before the narrator question
    @Volatile private var openAiVoiceFailed = false // use the phone's voice until changed

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            startCamera()
            maybeNarrate()
        } else {
            status.show("Доступ к камере не предоставлен")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SecureStore(this)
        auth = OpenAiAuth(store)
        speaker = Speaker(this)
        volumeControlStream = AudioManager.STREAM_MUSIC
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
        answer = label("", 16f, Color.WHITE).apply {
            gravity = Gravity.START
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextIsSelectable(true)
        }
        answerPanel = ScrollView(this).apply {
            setBackgroundColor(PANEL)
            addView(answer)
            visibility = View.GONE
        }
        primaryButton = button { onPrimaryClick() }.apply {
            textSize = 16f
            backgroundTintList = ColorStateList.valueOf(ACCENT)
            setTextColor(BACKGROUND)
        }
        onceButton = button { askOnce() }
        val buttonRow = LinearLayout(this).apply {
            addView(primaryButton, LinearLayout.LayoutParams(0, -2, 1f))
            addView(onceButton, LinearLayout.LayoutParams(-2, -2))
        }
        connectionLabel = label("", 13f, MUTED).apply {
            gravity = Gravity.START
            setOnClickListener {
                if (store.load().connection == Connection.CHATGPT_PLAN) openInBrowser(USAGE_URL)
            }
        }
        val settingsButton = button { showSettings() }.apply { text = "Настройки" }
        val connectionRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(connectionLabel, LinearLayout.LayoutParams(0, -2, 1f))
            addView(settingsButton)
        }
        narratorLabel = label("", 12f, MUTED)

        root.addView(title)
        root.addView(status)
        root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1.3f))
        root.addView(details)
        root.addView(answerPanel, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(buttonRow, LinearLayout.LayoutParams(-1, -2))
        root.addView(connectionRow, LinearLayout.LayoutParams(-1, -2))
        root.addView(narratorLabel)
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
        visible = true
        SignInService.listener = ::onSignInEvent
        render()
        maybeNarrate()
    }

    override fun onStop() {
        visible = false
        SignInService.listener = null
        stopNarration() // nothing is sent or said while the app is hidden
        super.onStop()
    }

    private fun render() {
        val data = store.load()
        val session = data.chatGpt
        val signingIn = SignInService.inProgress
        val connected = data.connection != Connection.NONE
        primaryButton.text = when {
            signingIn -> "Отменить вход"
            !connected -> "Continue with ChatGPT"
            narrator.running || speaker.busy -> "⏹ Замолчи"
            else -> "▶ Комментируй"
        }
        primaryButton.enable(signingIn || !asking)
        onceButton.text = if (asking) "Думаю…" else "Один раз"
        onceButton.visibility = if (connected && !signingIn) View.VISIBLE else View.GONE
        onceButton.enable(!asking && !narrator.running)
        connectionLabel.text = when {
            signingIn -> "Ждём подтверждения в браузере…"
            data.connection == Connection.CHATGPT_PLAN ->
                "Using ChatGPT plan · Manage usage ↗" + session?.email?.let { "\n$it" }.orEmpty()
            data.connection == Connection.API_KEY -> "GPT-6.3 Astra через API-ключ"
            session?.signedIn == true -> "Вход выполнен, но тратить план ChatGPT не разрешено."
            else -> "Astra не подключена. Нет Plus, Pro или Business? Добавьте API-ключ в настройках."
        }
        val voice = if (voiceKey(data) != null) "Голос ИИ: OpenAI." else "Голос ИИ: телефона."
        narratorLabel.visibility = if (connected) View.VISIBLE else View.GONE
        narratorLabel.text = if (narrator.running) {
            "● Комментатор включён: кадры уходят в OpenAI. $voice"
        } else {
            "Кадры уходят в OpenAI, только пока включён комментатор, и по кнопке «Один раз»."
        }
    }

    private fun onPrimaryClick() {
        val data = store.load()
        when {
            SignInService.inProgress -> SignInService.cancel()
            data.connection == Connection.NONE -> startSignIn()
            narrator.running -> {
                store.update { it.copy(narrate = false) }
                stopNarration()
            }
            speaker.busy -> stopNarration()
            !hasCameraPermission() -> permission.launch(Manifest.permission.CAMERA)
            !data.narrationConsent -> offerNarration()
            else -> {
                store.update { it.copy(narrate = true) }
                beginNarration()
            }
        }
    }

    /** Starts the narrator with the camera if the user wants that; asks the first time. */
    private fun maybeNarrate() {
        if (!visible || dialogOpen || asking || narrator.running || SignInService.inProgress) return
        if (!hasCameraPermission()) return
        val data = store.load()
        if (data.connection == Connection.NONE) return
        when {
            data.narrate == null -> offerNarration()
            data.narrate == true && data.narrationConsent -> beginNarration()
        }
    }

    private fun offerNarration() {
        dialogOpen = true
        AlertDialog.Builder(this)
            .setTitle("Включить комментатора?")
            .setMessage(
                "Пока камера открыта, приложение будет примерно каждые 15 секунд отправлять кадр в OpenAI, " +
                    "а Astra — вслух говорить, что видит. Каждая реплика расходует лимит плана или деньги " +
                    "на API-ключе. Через 10 минут комментатор замолчит сам. Снимайте только тех, кто на это согласен.",
            )
            .setPositiveButton("Включить") { _, _ ->
                store.update { it.copy(narrate = true, narrationConsent = true, consentToSend = true) }
                beginNarration()
            }
            .setNegativeButton("Не сейчас") { _, _ -> store.update { it.copy(narrate = false) } }
            .setOnDismissListener {
                dialogOpen = false
                render()
            }
            .show()
    }

    private fun beginNarration() {
        if (!visible) return
        openAiVoiceFailed = false
        speaker.stop()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val muted = getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        showAnswer(if (muted) "Звук выключен — прибавьте громкость кнопками сбоку." else "Вах, сейчас посмотрю…")
        narrator.start()
        render()
    }

    private fun stopNarration() {
        narrator.stop()
        speaker.stop()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        render()
    }

    private inner class NarrationHost : Narrator.Host {
        override fun schedule(delayMs: Long, action: () -> Unit) {
            main.postDelayed({ if (!isDestroyed) action() }, delayMs)
        }

        override fun now() = SystemClock.elapsedRealtime()

        override fun capture(done: (ByteArray?) -> Unit) = takeFrame(done)

        override fun describe(jpeg: ByteArray, earlier: List<String>, done: (Narrator.Reply) -> Unit) =
            askAstra(jpeg, live = true, earlier, done)

        override fun speak(text: String, done: () -> Unit) = say(text, done)

        override fun stopped(reason: String, fatal: Boolean) {
            // After a permanent error, do not start again by itself.
            if (fatal) store.update { it.copy(narrate = false) }
            stopNarration()
            showAnswer(reason)
        }
    }

    private fun takeFrame(done: (ByteArray?) -> Unit) {
        val request: (ByteArray?) -> Unit = { jpeg -> ui { done(jpeg) } }
        frameRequest.set(request)
        main.postDelayed({ if (frameRequest.compareAndSet(request, null)) done(null) }, 4_000)
    }

    /** One detailed description on request. */
    private fun askOnce() {
        if (asking || narrator.running) return
        if (!hasCameraPermission()) {
            permission.launch(Manifest.permission.CAMERA)
            return
        }
        if (!store.load().consentToSend) {
            AlertDialog.Builder(this)
                .setTitle("Отправить снимок в OpenAI?")
                .setMessage(
                    "Кадр с фронтальной камеры уйдёт в OpenAI, и GPT-6.3 Astra расскажет, что на нём видно. " +
                        "Приложение снимок не сохраняет. Снимайте только тех, кто на это согласен.",
                )
                .setPositiveButton("Отправить") { _, _ ->
                    store.update { it.copy(consentToSend = true) }
                    askOnce()
                }
                .setNegativeButton("Отмена", null)
                .show()
            return
        }
        speaker.stop()
        asking = true
        render()
        showAnswer("Делаю снимок…")
        takeFrame { jpeg ->
            if (jpeg == null) {
                asking = false
                showAnswer("Не получилось сделать снимок. Проверьте, что камера работает.")
                render()
            } else {
                showAnswer("Astra смотрит на снимок…")
                askAstra(jpeg, live = false, emptyList()) { reply ->
                    asking = false
                    if (reply is Narrator.Reply.Comment && visible) say(reply.text) { render() }
                    render()
                }
            }
        }
    }

    /** Sends the frame to Astra and shows the answer as it arrives. */
    private fun askAstra(jpeg: ByteArray, live: Boolean, earlier: List<String>, done: (Narrator.Reply) -> Unit) {
        network.execute {
            var limitReached = false
            val reply = try {
                val data = store.load()
                val bearer = when (data.connection) {
                    Connection.CHATGPT_PLAN -> auth.planAccessToken()
                    Connection.API_KEY -> data.apiKey!!
                    Connection.NONE -> throw AuthException("not_connected", "Astra не подключена.")
                }
                val usingPlan = data.connection == Connection.CHATGPT_PLAN
                // The phone's voice cannot add an accent, so Astra writes it into the words.
                val ask = AstraClient.Ask(live, spellAccent = voiceKey(data) == null, earlier = earlier)
                val text = astra.describe(bearer, usingPlan, jpeg, ask) { partial ->
                    ui { if (!live || narrator.running) showAnswer(partial) }
                }
                Narrator.Reply.Comment(text)
            } catch (e: AstraException) {
                limitReached = e.code == AstraClient.USAGE_LIMIT
                Narrator.Reply.Failure(e.message!!, e.fatal)
            } catch (e: AuthException) {
                Narrator.Reply.Failure(e.message!!, e.code in SIGN_IN_AGAIN)
            } catch (e: IOException) {
                Narrator.Reply.Failure("Нет связи с OpenAI. Проверьте интернет.", false)
            } catch (e: Exception) {
                Narrator.Reply.Failure("Не получилось получить ответ (${e.javaClass.simpleName}).", false)
            }
            ui {
                // A reply that arrives after "stop" must not replace what is on screen.
                if (!live || narrator.running) {
                    if (reply is Narrator.Reply.Failure) showAnswer(reply.message)
                    if (limitReached) showUsageLimit()
                }
                done(reply)
            }
        }
    }

    /** The API key to speak with OpenAI's voice, or null to use the phone's. */
    private fun voiceKey(data: AccountData) = data.speechKey.takeUnless { openAiVoiceFailed }

    private fun say(text: String, done: () -> Unit) {
        val data = store.load()
        val key = voiceKey(data)
        if (key == null) {
            sayWithPhone(text, data, done)
            return
        }
        speaker.sayWithOpenAi(key, text) { problem ->
            if (problem == null) {
                done()
            } else {
                openAiVoiceFailed = true
                showAnswer("$text\n\nГолос OpenAI не сработал: $problem Говорю голосом телефона.")
                render()
                sayWithPhone(text, data, done)
            }
        }
    }

    private fun sayWithPhone(text: String, data: AccountData, done: () -> Unit) {
        speaker.sayWithPhone(text, data.phoneVoice) { problem ->
            if (problem != null) showAnswer("$text\n\n$problem")
            done()
        }
    }

    private fun testVoice() {
        openAiVoiceFailed = false
        val phrase = if (voiceKey(store.load()) == null) SAMPLE_SPELLED else SAMPLE
        showAnswer(phrase)
        say(phrase) { render() }
        render()
    }

    private fun nextPhoneVoice() {
        val names = speaker.russianVoices().map { it.name }
        if (names.isEmpty()) return
        val next = names[(names.indexOf(store.load().phoneVoice) + 1) % names.size]
        store.update { it.copy(phoneVoice = next) }
        testVoice()
    }

    private fun openSpeechSettings() {
        try {
            startActivity(Intent("com.android.settings.TTS_SETTINGS"))
        } catch (e: ActivityNotFoundException) {
            showAnswer("Откройте настройки телефона и найдите «Синтез речи».")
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
                if (event.planConnected) {
                    if (store.load().welcomeShown) maybeNarrate() else showWelcome()
                }
            }
        }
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
        if (data.apiKey != null) {
            item(if (data.phoneVoiceOnly) "Голос OpenAI с акцентом (платно)" else "Голос телефона (бесплатно)") {
                openAiVoiceFailed = false
                store.update { it.copy(phoneVoiceOnly = !it.phoneVoiceOnly) }
                render()
            }
        }
        if (!narrator.running) item("Проверить голос") { testVoice() }
        if (voiceKey(data) == null) {
            if (!narrator.running && speaker.russianVoices().size > 1) {
                item("Другой голос телефона") { nextPhoneVoice() }
            }
            item("Настройки синтеза речи телефона") { openSpeechSettings() }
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
            item(if (data.preferApiKey) "Astra: тратить план ChatGPT" else "Astra: тратить API-ключ") {
                store.update { it.copy(preferApiKey = !it.preferApiKey) }
                render()
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Настройки")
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
                "Ключ с platform.openai.com включает голос OpenAI с кавказским акцентом, а без плана ChatGPT — " +
                    "и саму Astra. Оплата отдельно от подписки. Ключ хранится в зашифрованном виде на этом телефоне.",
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
        openAiVoiceFailed = false
        val data = store.update { it.copy(apiKey = key) }
        showAnswer(
            if (data.connection == Connection.API_KEY) "Ключ сохранён: по нему работают Astra и голос."
            else "Ключ сохранён: голос оплачивается по нему, а Astra по-прежнему тратит план ChatGPT.",
        )
        render()
        maybeNarrate()
    }

    private fun signOut() {
        stopNarration()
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
        dialogOpen = true
        AlertDialog.Builder(this)
            .setTitle("Вы используете свой план ChatGPT")
            .setMessage(
                "Запросы к Astra из этого приложения расходуют лимит вашего плана. " +
                    "Следить за расходом и менять лимит можно в настройках ChatGPT.",
            )
            .setPositiveButton("Понятно", null)
            .setOnDismissListener {
                dialogOpen = false
                maybeNarrate()
            }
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
        if (!text.startsWith(answer.text)) answerPanel.scrollTo(0, 0) // a new answer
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

    private fun button(onClick: () -> Unit) = Button(this).apply {
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun Button.enable(value: Boolean) {
        isEnabled = value
        alpha = if (value) 1f else 0.5f
    }

    // Skipping unchanged text avoids a relayout on every camera frame.
    private fun TextView.show(value: String) {
        if (text.toString() != value) text = value
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        speaker.release()
        executor.shutdown()
        network.shutdown()
    }

    private companion object {
        val BACKGROUND = Color.rgb(8, 12, 24)
        val PANEL = Color.rgb(18, 26, 48)
        val ACCENT = Color.rgb(72, 220, 255)
        val MUTED = Color.rgb(180, 195, 220)
        const val USAGE_URL = "https://chatgpt.com/settings/usage"
        const val SAMPLE = "Вах, слушай, душа моя! Смотрю в камеру и всё тебе расскажу, да?"
        const val SAMPLE_SPELLED = "Вах, слюшай, душа моя! Сматрю в камэру и всё тибе расскажу, да?"
        val SIGN_IN_AGAIN = setOf("not_connected", "sign_in_required", "reauth_required")
    }
}
