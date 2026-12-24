package com.astra.facescanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.app.AlertDialog
import android.net.Uri
import android.provider.Settings
import android.util.Base64
import android.media.MediaPlayer
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Toast
import android.util.Size
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.text.InputFilter
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.face.Face
import org.json.JSONArray
import kotlin.math.abs
import kotlin.concurrent.thread
import java.io.ByteArrayOutputStream
import java.io.File
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.Button
import android.widget.FrameLayout
import android.os.Build
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import okhttp3.OkHttpClient
import okhttp3.Request
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.Executors

class MainActivity : ComponentActivity(), LiveSession.Listener {
    companion object {
        private const val SAMPLES = 5
        const val EXTRA_START_AI = "startAi"
        /** Когда экран в последний раз открылся по фразе: служба проверяет, сработал ли запуск. */
        @Volatile var openedByVoiceAt = 0L
    }

    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var details: TextView
    @Volatile private var faceSignals: String? = null
    private var lensFacing = CameraSelector.LENS_FACING_FRONT
    private var cameraProvider: ProcessCameraProvider? = null
    private lateinit var switchButton: Button
    // Один детектор на весь экран: переключение камеры не создаёт новый.
    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .build()
        )
    }
    private var visible = false
    private var overlayAsked = false
    private var startAiRequested = false
    private lateinit var wakeButton: Button
    private val wakePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) enableWake() else showAiStatus("Нет доступа к микрофону.")
    }
    private var screenAsked = false
    @Volatile private var live: LiveSession? = null
    private var lastFrameAt = 0L
    private var lastRecognitionAt = 0L
    private val faceStore by lazy { FaceStore(File(filesDir, "faces.json")) }
    // Модель и найденные имена использует только поток анализа.
    private var recognizer: FaceRecognizer? = null
    private var names = emptyList<String>()
    private val greeted = HashMap<String, Long>()
    private class Enrollment(val name: String, val samples: MutableList<FloatArray> = mutableListOf(), val started: Long = SystemClock.elapsedRealtime())
    @Volatile private var enrollment: Enrollment? = null
    // Подсказка на экране: что происходит с запоминанием или почему не работает распознавание.
    @Volatile private var faceHint = ""
    @Volatile private var faceHintUntil = 0L
    private var lastSpeaker = ""
    private val heard = StringBuilder()
    private val said = StringBuilder()
    private val dialogMemory by lazy { Memory(File(filesDir, "memory.json")) }
    private lateinit var aiStatus: TextView
    private lateinit var hintView: TextView
    private lateinit var caption: TextView
    private lateinit var aiButton: Button
    private lateinit var commentBox: CheckBox
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startLive() else showAiStatus("Нет доступа к микрофону. Разрешите его в настройках телефона.")
    }
    private val executor = Executors.newSingleThreadExecutor()

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status.text = "Доступ к камере не предоставлен"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lensFacing = savedInstanceState?.getInt("lensFacing", lensFacing) ?: lensFacing
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.argb(150, 8, 12, 24))
        }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.argb(150, 8, 12, 24))
        }
        val title = TextView(this).apply {
            text = "ASTRA 6.3\nFACE SCANNER"
            textSize = 24f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(72, 220, 255))
        }
        status = TextView(this).apply {
            text = "ИНИЦИАЛИЗАЦИЯ СКАНЕРА…"; textSize = 16f
            gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setPadding(8, 14, 8, 14)
        }
        preview = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        details = TextView(this).apply {
            text = "Анализ мимики и ориентиров лица\nЭто не детектор лжи."
            textSize = 14f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(180, 195, 220)); setPadding(8, 16, 8, 8)
        }
        switchButton = Button(this).apply {
            text = "Камера ⟲"
            isEnabled = false
            setOnClickListener { switchCamera() }
        }
        val chatButton = Button(this).apply {
            text = "Чат"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, ChatActivity::class.java)
                    .putExtra(ChatActivity.EXTRA_FACE_SIGNALS, faceSignals))
            }
        }
        aiButton = Button(this).apply {
            text = "ИИ: старт"
            setOnClickListener { if (live == null) startLive() else stopLive("ИИ остановлен") }
        }
        aiStatus = TextView(this).apply {
            gravity = Gravity.CENTER; setTextColor(Color.rgb(72, 220, 255)); visibility = View.GONE
        }
        caption = TextView(this).apply {
            textSize = 16f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            maxLines = 4; visibility = View.GONE
        }
        commentBox = CheckBox(this).apply {
            text = "Комментировать самому"
            isChecked = true
            setTextColor(Color.WHITE)
            visibility = View.GONE
            setOnCheckedChangeListener { _, checked -> live?.commentary = checked }
        }
        val buttons = LinearLayout(this).apply {
            addView(switchButton, LinearLayout.LayoutParams(0, -2, 1f))
            addView(aiButton, LinearLayout.LayoutParams(0, -2, 1f))
            addView(chatButton, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val faceButtons = LinearLayout(this).apply {
            addView(Button(this@MainActivity).apply {
                text = "Запомнить лицо"
                setOnClickListener { askName() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(this@MainActivity).apply {
                text = "Мои лица"
                setOnClickListener { showPeople() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        hintView = TextView(this).apply {
            textSize = 18f; gravity = Gravity.CENTER; setTextColor(Color.YELLOW); visibility = View.GONE
        }
        faceButtons.addView(Button(this).apply {
            text = "Тест звонка"
            setOnClickListener {
                // Тесту нужен свободный микрофон.
                if (live != null) stopLive("ИИ остановлен")
                startActivity(Intent(this@MainActivity, CallTestActivity::class.java))
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        wakeButton = Button(this).apply { setOnClickListener { toggleWake() } }
        faceButtons.addView(wakeButton, LinearLayout.LayoutParams(0, -2, 1f))
        updateWakeButton(prefs().getBoolean(WakeService.PREFERENCE, false))
        takeStartRequest(intent)
        top.addView(title)
        top.addView(status)
        top.addView(hintView)
        bottom.addView(aiStatus)
        bottom.addView(caption, LinearLayout.LayoutParams(-1, -2))
        bottom.addView(details)
        bottom.addView(commentBox)
        bottom.addView(Button(this).apply {
            text = "Голос и акцент"
            setOnClickListener { chooseVoice() }
        }, LinearLayout.LayoutParams(-1, -2))
        bottom.addView(faceButtons, LinearLayout.LayoutParams(-1, -2))
        bottom.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
        // Камера занимает весь экран, а текст и кнопки не заезжают под вырез и панели.
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            top.setPadding(24 + safe.left, 12 + safe.top, 24 + safe.right, 4)
            bottom.setPadding(24 + safe.left, 4, 24 + safe.right, 12 + safe.bottom)
            insets
        }
        hideSystemBars()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else permission.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            cameraProvider = providerFuture.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun hasCamera(facing: Int): Boolean {
        val selector = CameraSelector.Builder().requireLensFacing(facing).build()
        return runCatching { cameraProvider?.hasCamera(selector) == true }.getOrDefault(false)
    }

    private fun otherLens() =
        if (lensFacing == CameraSelector.LENS_FACING_FRONT) CameraSelector.LENS_FACING_BACK
        else CameraSelector.LENS_FACING_FRONT

    private fun switchCamera() {
        lensFacing = otherLens()
        bindCamera()
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        // Если выбранной камеры нет, берём другую.
        if (!hasCamera(lensFacing) && hasCamera(otherLens())) lensFacing = otherLens()
        switchButton.isEnabled = hasCamera(otherLens())
        faceSignals = null
        status.text = if (lensFacing == CameraSelector.LENS_FACING_FRONT) "ФРОНТАЛЬНАЯ КАМЕРА" else "ТЫЛОВАЯ КАМЕРА"
        val previewUseCase = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }

        val analysis = ImageAnalysis.Builder()
            // Крупнее стандартных 640×480: лицо дальше от камеры остаётся различимым.
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(Size(960, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build()
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(executor) { proxy ->
            val media = proxy.image
            if (media == null) { proxy.close(); return@setAnalyzer }
            // Пока ИИ включён, раз в секунду отправляем ему кадр.
            val now = SystemClock.elapsedRealtime()
            val session = live
            if (session != null && now - lastFrameAt >= 1_000) {
                lastFrameAt = now
                runCatching { encodeFrame(proxy) }.onSuccess { frame -> runOnUiThread { session.sendFrame(frame) } }
            }
            val input = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
            runCatching { Tasks.await(detector.process(input)) }
                .onSuccess { faces ->
                    // Ошибка распознавания имён не должна останавливать сканер.
                    runCatching { recognize(proxy, faces) }.onFailure { error ->
                        names = emptyList()
                        enrollment = null
                        hint("Распознавание не работает: ${error.javaClass.simpleName} ${error.message.orEmpty().take(150)}", 30_000)
                    }
                    val known = names
                    runOnUiThread {
                        showFaceHint()
                        if (faces.isEmpty()) {
                            faceSignals = null
                            status.text = "ЛИЦО НЕ ОБНАРУЖЕНО"
                            details.text = "Расположитесь перед камерой при хорошем освещении."
                        } else {
                            val face = faces.first()
                            status.text = if (known.isEmpty()) "ЛИЦО ОБНАРУЖЕНО • ${faces.size}" else "УЗНАЮ: ${known.joinToString()}"
                            greet(known)
                            val smile = face.smilingProbability?.let { "${(it * 100).toInt()}%" } ?: "нет данных"
                            val left = face.leftEyeOpenProbability?.let { "${(it * 100).toInt()}%" } ?: "нет данных"
                            val right = face.rightEyeOpenProbability?.let { "${(it * 100).toInt()}%" } ?: "нет данных"
                            faceSignals = JSONObject().apply {
                                put("faces", faces.size)
                                if (known.isNotEmpty()) put("recognizedByApp", JSONArray(known))
                                face.smilingProbability?.let { put("smile", (it * 100).toInt()) }
                                face.leftEyeOpenProbability?.let { put("leftEyeOpen", (it * 100).toInt()) }
                                face.rightEyeOpenProbability?.let { put("rightEyeOpen", (it * 100).toInt()) }
                            }.toString()
                            details.text = "Сигналы ML Kit (не диагноз эмоций):\n" +
                                "Вероятность улыбки: $smile\n" +
                                "Левый глаз открыт: $left • Правый: $right\n" +
                                "Результаты не показывают правдивость или ложь."
                        }
                    }
                }
                .onFailure { runOnUiThread { status.text = "АНАЛИЗ НЕДОСТУПЕН" } }
            proxy.close()
        }
        try {
            provider.unbindAll()
            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            provider.bindToLifecycle(this, selector, previewUseCase, analysis)
        } catch (e: Exception) {
            status.text = "Не удалось запустить камеру"
        }
    }

    /** Поток анализа: дважды в секунду сверяет лица с добавленными людьми и набирает образцы. */
    private fun recognize(proxy: ImageProxy, faces: List<Face>) {
        val adding = enrollment
        if (faces.isEmpty()) names = emptyList()
        val now = SystemClock.elapsedRealtime()
        if (adding != null) {
            val progress = "Запоминаю «${adding.name}»: ${adding.samples.size} из $SAMPLES."
            val problem = enrollmentProblem(faces)
            if (now - adding.started > 45_000) {
                enrollment = null
                hint("Не получилось запомнить «${adding.name}». ${problem ?: "Попробуйте при хорошем свете."}", 10_000)
                return
            }
            hint("$progress ${problem ?: "Не двигайтесь…"}", 2_000)
        }
        val people = faceStore.people
        if (faces.isEmpty() || (people.isEmpty() && adding == null) || now - lastRecognitionAt < 400) return
        lastRecognitionAt = now
        val model = recognizer ?: FaceRecognizer(applicationContext).also { recognizer = it }
        val source = proxy.toBitmap()
        val rotation = Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()) }
        val upright = Bitmap.createBitmap(source, 0, 0, source.width, source.height, rotation, true)
        val largest = faces.sortedByDescending { it.boundingBox.width() }.take(3)
        names = largest.mapNotNull { face -> model.embed(upright, face)?.let { FaceMath.match(it, people) } }.distinct()

        if (adding == null || enrollmentProblem(faces) != null) return
        val sample = model.embed(upright, largest.first())
        if (sample == null) {
            hint("Запоминаю «${adding.name}»: не видно глаз, носа или рта.", 2_000)
            return
        }
        adding.samples.add(sample)
        if (adding.samples.size >= SAMPLES) {
            enrollment = null
            faceStore.put(adding.name, adding.samples)
            hint("Запомнил: ${adding.name}", 5_000)
            toast("Запомнил: ${adding.name}")
        }
    }

    /** Почему из этого кадра нельзя взять образец; null — можно. */
    private fun enrollmentProblem(faces: List<Face>): String? {
        val widths = faces.map { it.boundingBox.width() }.sortedDescending()
        val face = faces.maxByOrNull { it.boundingBox.width() } ?: return "Лицо не видно."
        return when {
            widths.size > 1 && widths[1] > widths[0] * 0.6 -> "В кадре несколько лиц — оставьте одно."
            widths[0] < 80 -> "Подойдите ближе."
            abs(face.headEulerAngleY) > 30 -> "Смотрите прямо в камеру."
            else -> null
        }
    }

    private fun hint(text: String, milliseconds: Long) {
        faceHint = text
        faceHintUntil = SystemClock.elapsedRealtime() + milliseconds
        runOnUiThread { showFaceHint() }
    }

    private fun showFaceHint() {
        if (SystemClock.elapsedRealtime() < faceHintUntil) {
            hintView.text = faceHint
            hintView.visibility = View.VISIBLE
        } else {
            hintView.visibility = View.GONE
        }
    }

    private fun toast(text: String) = runOnUiThread { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }

    /** Сообщает включённому ИИ, кто появился в кадре (не чаще раза в 5 минут на человека). */
    private fun greet(known: List<String>) {
        val session = live ?: return
        val now = SystemClock.elapsedRealtime()
        val new = known.filter { now - (greeted[it] ?: -300_000L) >= 300_000L }
        if (new.isEmpty()) return
        if (session.tell("(Сообщение приложения, не слова пользователя.) Распознавание на телефоне узнало в кадре: ${new.joinToString()}. Коротко поприветствуй по имени.")) {
            new.forEach { greeted[it] = now }
        }
    }

    private fun askName() {
        val name = EditText(this).apply {
            hint = "Имя"
            filters = arrayOf(InputFilter.LengthFilter(40))
        }
        val consent = CheckBox(this).apply { text = "Этот человек согласен, чтобы приложение узнавало его по лицу" }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 16, 40, 0)
            addView(name)
            addView(consent)
        }
        AlertDialog.Builder(this)
            .setTitle("Запомнить лицо")
            .setView(form)
            .setPositiveButton("Начать", null)
            .setNegativeButton("Отмена", null)
            .show()
            .apply {
                getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    // Убираем символы, которыми имя могло бы притвориться инструкцией для ИИ.
                    val clean = name.text.toString().filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.trim()
                    when {
                        clean.isEmpty() -> name.error = "Введите имя"
                        !consent.isChecked -> toast("Отметьте галочку согласия.")
                        else -> {
                            enrollment = Enrollment(clean)
                            hint("Запоминаю «$clean»: смотрите прямо в камеру.", 3_000)
                            dismiss()
                        }
                    }
                }
            }
    }

    private fun showPeople() {
        val known = faceStore.people.keys.sorted()
        val dialog = AlertDialog.Builder(this).setTitle("Мои лица").setNegativeButton("Закрыть", null)
        if (known.isEmpty()) dialog.setMessage("Пока никого. Нажмите «Запомнить лицо».")
        else dialog.setItems(known.toTypedArray()) { _, index ->
            val name = known[index]
            AlertDialog.Builder(this).setMessage("Забыть лицо «$name»?")
                .setPositiveButton("Забыть") { _, _ -> faceStore.remove(name) }
                .setNegativeButton("Отмена", null)
                .show()
        }
        dialog.show()
    }

    /** Кадр в правильной ориентации, не больше 768 px, JPEG в base64. */
    private fun encodeFrame(proxy: ImageProxy): String {
        val source = proxy.toBitmap()
        val scale = minOf(1f, 768f / maxOf(source.width, source.height))
        val matrix = Matrix().apply {
            postScale(scale, scale)
            postRotate(proxy.imageInfo.rotationDegrees.toFloat())
        }
        val upright = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        val jpeg = ByteArrayOutputStream()
        upright.compress(Bitmap.CompressFormat.JPEG, 70, jpeg)
        return Base64.encodeToString(jpeg.toByteArray(), Base64.NO_WRAP)
    }

    private fun startLive() {
        if (live != null) return
        val apiKey = getSharedPreferences("astra_ai", MODE_PRIVATE).getString("apiKey", "").orEmpty()
        if (apiKey.isEmpty()) {
            showAiStatus("Введите ключ Gemini в настройках чата.")
            startActivity(Intent(this, ChatActivity::class.java))
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        // Без этого разрешения Android не даст открывать приложения, пока ASTRA свёрнута.
        if (!Settings.canDrawOverlays(this) && !overlayAsked) {
            overlayAsked = true
            askOverlayPermission()
            return
        }
        if (ScreenService.instance == null && !screenAsked) {
            screenAsked = true
            askScreenControl()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            // Уведомление с кнопкой «Остановить»; разговор работает и без него.
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        LiveService.onStopRequested = { if (live != null) stopLive("ИИ остановлен") }
        ContextCompat.startForegroundService(this, Intent(this, LiveService::class.java))
        showAiStatus("Подключаюсь…")
        aiButton.text = "ИИ: стоп"
        details.visibility = View.GONE
        commentBox.visibility = View.VISIBLE
        caption.text = ""
        caption.visibility = View.VISIBLE
        WakeService.aiActive = true
        live = LiveSession(
            this, apiKey, this,
            prefs().getString("voice", null) ?: LiveProtocol.VOICE,
            prefs().getBoolean("voiceLibrary", false),
            prefs().getInt("accent", 0),
            prefs().getString("designedVoice", null)?.takeIf { prefs().getBoolean("designedOn", false) }
        ).also {
            it.commentary = commentBox.isChecked
            it.connect()
        }
    }

    private fun chooseVoice() {
        val accent = Voices.ACCENTS.getOrElse(prefs().getInt("accent", 0)) { Voices.ACCENTS[0] }.first
        val designed = prefs().getString("designedVoice", null)
        val own = designed != null && prefs().getBoolean("designedOn", false)
        val voice = if (own) "мой созданный" else prefs().getString("voiceLabel", null) ?: Voices.PRESETS[0].second
        val items = mutableListOf("Создать свой кавказский голос", "Акцент: $accent", "Голос: $voice", "Найти голоса в библиотеке Google")
        if (designed != null && !own) items.add("Вернуть мой созданный голос")
        AlertDialog.Builder(this)
            .setTitle("Голос и акцент")
            .setItems(items.toTypedArray()) { _, item ->
                when (item) {
                    0 -> askVoiceWishes()
                    4 -> {
                        prefs().edit().putBoolean("designedOn", true).apply()
                        applyVoice()
                    }
                    1 -> AlertDialog.Builder(this).setTitle("Акцент")
                        .setItems(Voices.ACCENTS.map { it.first }.toTypedArray()) { _, i ->
                            prefs().edit().putInt("accent", i).apply()
                            applyVoice()
                        }.show()
                    2 -> AlertDialog.Builder(this).setTitle("Мужской голос")
                        .setItems(Voices.PRESETS.map { it.second }.toTypedArray()) { _, i ->
                            saveVoice(Voices.PRESETS[i].first, Voices.PRESETS[i].second, false)
                        }.show()
                    else -> loadLibraryVoices()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun saveVoice(id: String, label: String, library: Boolean) {
        prefs().edit().putString("voice", id).putString("voiceLabel", label).putBoolean("voiceLibrary", library)
            .putBoolean("designedOn", false).apply()
        applyVoice()
    }

    /** Перезапускаем разговор, чтобы сразу услышать выбранный голос. */
    private fun applyVoice() {
        if (live != null) stopLive("Меняю голос…")
        startLive()
    }

    private fun askVoiceWishes() {
        if (prefs().getString("apiKey", "").isNullOrEmpty()) {
            showAiStatus("Введите ключ Gemini в настройках чата.")
            return
        }
        val wishes = EditText(this).apply {
            hint = "Пожелания, например: старше, ниже, с хрипотцой"
            filters = arrayOf(InputFilter.LengthFilter(200))
        }
        AlertDialog.Builder(this)
            .setTitle("Свой голос")
            .setMessage("Google создаст новый мужской голос с выбранным акцентом. Это платные запросы по вашему ключу.")
            .setView(wishes)
            .setPositiveButton("Создать") { _, _ -> designVoice(wishes.text.toString()) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun designVoice(wishes: String) {
        val apiKey = prefs().getString("apiKey", "").orEmpty()
        val accent = prefs().getInt("accent", 0)
        val description = CustomVoice.description(accent, wishes)
        // Пока голос проверяется, микрофон и динамик не должны быть заняты разговором.
        if (live != null) stopLive("ИИ остановлен")
        showAiStatus("Создаю голос… это может занять минуту")
        thread {
            val result = runCatching {
                val id = CustomVoice.design(apiKey, description)
                val wav = File(cacheDir, "voice.wav")
                val phrase = when (accent) {
                    6 -> "Здравствуй, дорогой! Садись, да? Я тебе так скажу: небо — оно большое, а дом — один. Расскажи, как день прошёл, а я послушаю."
                    7 -> "Слушай, вот ты спросил — я отвечу, да? У нас в городе один человек тоже всё спешил. И что? Пришёл раньше всех, а чай ещё не готов!"
                    else -> "Салам алейкум, дорогой! Я твой помощник. Садись, рассказывай, как прошёл день? Для хорошего человека мне времени не жалко."
                }
                wav.writeBytes(Base64.decode(CustomVoice.sample(apiKey, id, phrase), Base64.DEFAULT))
                id to wav
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                result.onSuccess { (id, wav) -> offerVoice(id, wav, wishes) }
                    .onFailure { showAiStatus("Не удалось создать голос: ${it.message}") }
            }
        }
    }

    private fun offerVoice(id: String, wav: File, wishes: String) {
        showAiStatus("Голос готов, послушайте")
        val player = MediaPlayer()
        runCatching {
            player.setDataSource(wav.path)
            player.prepare()
            player.start()
        }
        val apiKey = prefs().getString("apiKey", "").orEmpty()
        // Ненужный голос удаляем, чтобы не занимал место в аккаунте.
        fun discard() {
            thread { runCatching { CustomVoice.delete(apiKey, id) } }
        }
        AlertDialog.Builder(this)
            .setTitle("Нравится голос?")
            .setCancelable(false)
            .setPositiveButton("Использовать") { _, _ ->
                prefs().edit().putString("designedVoice", id).putBoolean("designedOn", true).apply()
                applyVoice()
            }
            .setNeutralButton("Создать другой") { _, _ ->
                discard()
                designVoice(wishes)
            }
            .setNegativeButton("Отмена") { _, _ -> discard() }
            .show()
            .setOnDismissListener { player.release() }
    }

    private fun loadLibraryVoices() {
        val apiKey = prefs().getString("apiKey", "").orEmpty()
        if (apiKey.isEmpty()) {
            showAiStatus("Введите ключ Gemini в настройках чата.")
            return
        }
        showAiStatus("Ищу голоса…")
        thread {
            val result = runCatching {
                val client = OkHttpClient()
                val all = mutableListOf<Voices.LibraryVoice>()
                var page = ""
                for (i in 0 until 10) {
                    val url = "https://generativelanguage.googleapis.com/v1beta/voices?type=prebuilt&page_size=1000" +
                        if (page.isEmpty()) "" else "&page_token=" + Uri.encode(page)
                    client.newCall(Request.Builder().url(url).header("x-goog-api-key", apiKey).build()).execute().use {
                        check(it.isSuccessful) { "ошибка ${it.code}" }
                        val (found, next) = Voices.parseLibrary(it.body?.string().orEmpty())
                        all += found
                        page = next
                    }
                    if (page.isEmpty()) break
                }
                all.sortedBy { it.rank }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val voices = result.getOrNull()
                if (voices.isNullOrEmpty()) {
                    showAiStatus(result.exceptionOrNull()?.let { "Не удалось получить голоса: ${it.message}" }
                        ?: "Подходящих мужских голосов не найдено.")
                } else {
                    showAiStatus("Найдено голосов: ${voices.size}")
                    AlertDialog.Builder(this).setTitle("Голоса Google (нужна модель gemini-4-live)")
                        .setItems(voices.map { it.label }.toTypedArray()) { _, i ->
                            saveVoice(voices[i].id, voices[i].label, true)
                        }
                        .setNegativeButton("Закрыть", null)
                        .show()
                }
            }
        }
    }

    private fun askOverlayPermission() {
        AlertDialog.Builder(this)
            .setTitle("Команды из фона")
            .setMessage("Чтобы ASTRA открывала приложения, пока свёрнута, включите для неё «Поверх других приложений». Потом вернитесь и нажмите «ИИ: старт».")
            .setPositiveButton("Открыть настройки") { _, _ ->
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            .setNegativeButton("Без этого") { _, _ -> startLive() }
            .show()
    }

    private fun askScreenControl() {
        AlertDialog.Builder(this)
            .setTitle("Управление приложениями")
            .setMessage(getString(R.string.screen_service_description) +
                "\n\nВключите «${getString(R.string.screen_service_name)}» в специальных возможностях, вернитесь и нажмите «ИИ: старт».")
            .setPositiveButton("Открыть настройки") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNegativeButton("Без этого") { _, _ -> startLive() }
            .show()
    }

    private fun stopLive(message: String) {
        live?.close()
        onEnded(message)
    }

    private fun prefs() = getSharedPreferences("astra_ai", MODE_PRIVATE)

    private fun updateWakeButton(enabled: Boolean) {
        wakeButton.text = if (enabled) "Салам: вкл" else "Салам: выкл"
    }

    private fun toggleWake() {
        if (prefs().getBoolean(WakeService.PREFERENCE, false)) {
            prefs().edit().putBoolean(WakeService.PREFERENCE, false).apply()
            stopService(Intent(this, WakeService::class.java))
            updateWakeButton(false)
            showAiStatus("Запуск по фразе выключен")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            wakePermission.launch(Manifest.permission.RECORD_AUDIO)
        } else enableWake()
    }

    private fun enableWake() {
        // Без этого разрешения Android не даст открыть приложение из фона.
        if (!Settings.canDrawOverlays(this)) {
            showAiStatus("Включите «Поверх других приложений», вернитесь и нажмите «Салам» ещё раз.")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (WakeModel.isReady(filesDir)) {
            prefs().edit().putBoolean(WakeService.PREFERENCE, true).apply()
            startWake()
            showAiStatus("Скажите «Салам алейкум»")
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            askBackgroundWindows()
            return
        }
        wakeButton.isEnabled = false
        showAiStatus("Скачиваю модель распознавания (46 МБ)…")
        val files = filesDir
        val cache = cacheDir
        thread {
            val result = runCatching {
                WakeModel.download(files, cache) { percent -> runOnUiThread { showAiStatus("Скачиваю модель: $percent%") } }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                wakeButton.isEnabled = true
                result.onSuccess { showAiStatus("Модель скачана. Нажмите «Салам» ещё раз.") }
                    .onFailure { showAiStatus("Не удалось скачать модель: ${it.message}") }
            }
        }
    }

    // У этих производителей есть отдельный запрет на открытие из фона, проверить его из кода нельзя.
    private fun askBackgroundWindows() {
        val maker = Build.MANUFACTURER.lowercase()
        if (listOf("xiaomi", "redmi", "poco", "vivo", "oppo", "realme", "huawei", "honor").none { it in maker }) return
        AlertDialog.Builder(this)
            .setTitle("Открытие с главного экрана")
            .setMessage("На этом телефоне откройте настройки ASTRA и разрешите «Всплывающие окна в фоновом режиме» " +
                "(обычно в разделе «Другие разрешения») и «Автозапуск», если они есть.")
            .setPositiveButton("Открыть настройки") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            .setNegativeButton("Позже", null)
            .show()
    }

    private fun startWake() {
        updateWakeButton(true)
        if (WakeService.running) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        runCatching { ContextCompat.startForegroundService(this, Intent(this, WakeService::class.java)) }
    }

    private fun takeStartRequest(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_START_AI, false) == true) {
            intent.removeExtra(EXTRA_START_AI)
            startAiRequested = true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeStartRequest(intent)
    }

    override fun onResume() {
        super.onResume()
        // Служба запускается только пока приложение на экране; после перезагрузки телефона — при первом открытии.
        val wake = prefs().getBoolean(WakeService.PREFERENCE, false) && WakeModel.isReady(filesDir)
        if (wake) startWake() else updateWakeButton(false)
        if (startAiRequested) {
            startAiRequested = false
            openedByVoiceAt = SystemClock.elapsedRealtime()
            // Запуск голосом не должен останавливаться на окнах с подсказками.
            overlayAsked = true
            screenAsked = true
            startLive()
        }
    }

    private fun showAiStatus(text: String) {
        aiStatus.text = text
        aiStatus.visibility = View.VISIBLE
    }

    override fun onStatus(text: String) = showAiStatus(text)

    override fun onTranscript(speaker: String, text: String) {
        if (text.isEmpty()) return
        (if (speaker == "Вы") heard else said).append(text)
        if (speaker != lastSpeaker) caption.text = "$speaker: "
        lastSpeaker = speaker
        // На экране остаётся только конец фразы, чтобы не закрывать камеру.
        caption.text = (caption.text.toString() + text).takeLast(160)
    }

    // Комментарии камеры без слов пользователя в память не попадают.
    private fun remember() {
        dialogMemory.add(heard.toString(), said.toString())
        heard.clear()
        said.clear()
    }

    override fun memory(): String = dialogMemory.asPrompt()

    override fun device(tool: String, args: JSONObject?): JSONObject =
        DeviceCommands.run(this, tool, args, visible || Settings.canDrawOverlays(this))

    override fun onTurnComplete() {
        remember()
        lastSpeaker = ""
    }

    override fun onEnded(message: String) {
        remember()
        live = null
        WakeService.aiActive = false
        LiveService.onStopRequested = null
        stopService(Intent(this, LiveService::class.java))
        lastSpeaker = ""
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        showAiStatus(message)
        aiButton.text = "ИИ: старт"
        commentBox.visibility = View.GONE
        caption.visibility = View.GONE
        details.visibility = View.VISIBLE
    }

    override fun faceSignals(): JSONObject? = faceSignals?.let { JSONObject(it) }

    override fun onStart() {
        super.onStart()
        visible = true
    }

    // Разговор продолжается в фоне (LiveService), а камера отключается вместе с экраном.
    override fun onStop() {
        super.onStop()
        visible = false
        live?.cameraPaused()
    }

    // Поворот не пересоздаёт экран (разговор не обрывается), но камере нужна новая ориентация.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindCamera()
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("lensFacing", lensFacing)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (live != null) stopLive("ИИ остановлен")
        executor.execute {
            recognizer?.close()
            detector.close()
        }
        executor.shutdown()
    }
}
