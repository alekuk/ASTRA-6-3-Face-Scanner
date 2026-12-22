package com.astra.facescanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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

class MainActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var details: TextView
    private var faceSignals: String? = null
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
        val voiceButton = Button(this).apply {
            text = "Голос"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, VoiceActivity::class.java)
                    .putExtra(ChatActivity.EXTRA_FACE_SIGNALS, faceSignals))
            }
        }
        val buttons = LinearLayout(this).apply {
            addView(switchButton, LinearLayout.LayoutParams(0, -2, 1f))
            addView(voiceButton, LinearLayout.LayoutParams(0, -2, 1f))
            addView(chatButton, LinearLayout.LayoutParams(0, -2, 1f))
        }
        top.addView(title)
        top.addView(status)
        bottom.addView(details)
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
        executor.shutdown()
        detector.close()
    }
}
