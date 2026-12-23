package com.astra.facescanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Matrix
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Настоящий путь «ML Kit → выравнивание → SFace» на устройстве.
 * Нужны фото face.jpg и other.jpg в androidTest/assets (CI берёт их из примеров OpenCV).
 */
@RunWith(AndroidJUnit4::class)
class FaceRecognizerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun photo(name: String) = instrumentation.context.assets.open(name).use { BitmapFactory.decodeStream(it) }

    private fun embed(recognizer: FaceRecognizer, image: Bitmap, label: String): FloatArray {
        val detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder().setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL).setMinFaceSize(0.05f).build()
        )
        val faces = Tasks.await(detector.process(InputImage.fromBitmap(image, 0)))
        detector.close()
        val face = faces.maxByOrNull { it.boundingBox.width() }
        assertNotNull("лицо не найдено: $label ${image.width}x${image.height}", face)
        val embedding = recognizer.embed(image, face!!)
        assertNotNull("нет точек лица: $label", embedding)
        return embedding!!
    }

    @Test
    fun recognisesSamePersonOnly() {
        FaceRecognizer(instrumentation.targetContext).use { recognizer ->
            val original = photo("face.jpg")
            // Тот же снимок, повёрнутый и уменьшенный, на непрозрачном фоне с чётными сторонами, как кадр камеры.
            val changed = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
            val matrix = Matrix().apply { postRotate(8f); postScale(0.7f, 0.7f); postTranslate(160f, 40f) }
            Canvas(changed).apply { drawColor(Color.GRAY); drawBitmap(original, matrix, Paint(Paint.FILTER_BITMAP_FLAG)) }
            val first = embed(recognizer, original, "original")
            val same = FaceMath.cosine(first, embed(recognizer, changed, "changed"))
            val other = photo("other.jpg")
            val enlarged = Bitmap.createScaledBitmap(other, other.width * 2, other.height * 2, true)
            val different = FaceMath.cosine(first, embed(recognizer, enlarged, "other"))
            Log.i("FaceTest", "same=$same different=$different")
            println("same=$same different=$different")
            assertTrue("тот же человек: $same", same >= FaceMath.THRESHOLD)
            assertTrue("другой человек: $different", different < FaceMath.THRESHOLD)
        }
    }
}
