package com.astra.facescanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.Button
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
    private val executor = Executors.newSingleThreadExecutor()

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status.text = "Доступ к камере не предоставлен"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(8, 12, 24)
        window.navigationBarColor = Color.rgb(8, 12, 24)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.rgb(8, 12, 24))
            setPadding(24, 28, 24, 20)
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
        root.addView(title)
        root.addView(status)
        root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(details)
        root.addView(Button(this).apply {
            text = "Чат с ASTRA AI"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, ChatActivity::class.java)
                    .putExtra(ChatActivity.EXTRA_FACE_SIGNALS, faceSignals))
            }
        })
        setContentView(root)
        // Android 15 рисует под системными панелями — добавляем отступы.
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(24 + bars.left, 28 + bars.top, 24 + bars.right, 20 + bars.bottom)
            insets
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else permission.launch(Manifest.permission.CAMERA)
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
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, previewUseCase, analysis)
            } catch (e: Exception) {
                status.text = "Не удалось запустить камеру"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }
}
