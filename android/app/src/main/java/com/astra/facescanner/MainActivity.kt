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
import android.view.View
import android.widget.CheckBox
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
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.Executors

class MainActivity : ComponentActivity(), LiveSession.Listener {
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
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .build()
        )
    }
    private var visible = false
    private var overlayAsked = false
    private var screenAsked = false
    @Volatile private var live: LiveSession? = null
    private var lastFrameAt = 0L
    private var lastAnalysisAt = 0L
    private var lastSpeaker = ""
    private val heard = StringBuilder()
    private val said = StringBuilder()
    private val dialogMemory by lazy { Memory(File(filesDir, "memory.json")) }
    private lateinit var aiStatus: TextView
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
        top.addView(title)
        top.addView(status)
        bottom.addView(aiStatus)
        bottom.addView(caption, LinearLayout.LayoutParams(-1, -2))
        bottom.addView(details)
        bottom.addView(commentBox)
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
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(executor) { proxy ->
            val media = proxy.image
            if (media == null) { proxy.close(); return@setAnalyzer }
            // Экономия батареи: около трёх кадров в секунду вместо всех тридцати.
            val time = SystemClock.elapsedRealtime()
            if (time - lastAnalysisAt < 330) { proxy.close(); return@setAnalyzer }
            lastAnalysisAt = time
            // Пока ИИ включён, раз в две секунды отправляем ему кадр.
            val now = SystemClock.elapsedRealtime()
            val session = live
            if (session != null && now - lastFrameAt >= 2_000) {
                lastFrameAt = now
                runCatching { encodeFrame(proxy) }.onSuccess { frame -> runOnUiThread { session.sendFrame(frame) } }
            }
            val input = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
            detector.process(input)
                .addOnSuccessListener { faces ->
                    runOnUiThread {
                        if (faces.isEmpty()) {
                            faceSignals = null
                            status.text = "ЛИЦО НЕ ОБНАРУЖЕНО"
                            details.text = "Расположитесь перед камерой при хорошем освещении."
                        } else {
                            val face = faces.first()
                            status.text = "ЛИЦО ОБНАРУЖЕНО • ${faces.size}"
                            val smile = face.smilingProbability?.let { "${(it * 100).toInt()}%" } ?: "нет данных"
                            val left = face.leftEyeOpenProbability?.let { "${(it * 100).toInt()}%" } ?: "нет данных"
                            val right = face.rightEyeOpenProbability?.let { "${(it * 100).toInt()}%" } ?: "нет данных"
                            faceSignals = JSONObject().apply {
                                put("faces", faces.size)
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
                .addOnFailureListener { runOnUiThread { status.text = "АНАЛИЗ НЕДОСТУПЕН" } }
                .addOnCompleteListener { proxy.close() }
        }
        try {
            provider.unbindAll()
            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            provider.bindToLifecycle(this, selector, previewUseCase, analysis)
        } catch (e: Exception) {
            status.text = "Не удалось запустить камеру"
        }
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
        live = LiveSession(this, apiKey, this).also {
            it.commentary = commentBox.isChecked
            it.connect()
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
        executor.shutdown()
        detector.close()
    }
}
