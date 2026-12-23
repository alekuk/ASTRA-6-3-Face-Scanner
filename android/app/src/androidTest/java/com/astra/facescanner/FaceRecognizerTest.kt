package com.astra.facescanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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

    private fun embed(recognizer: FaceRecognizer, image: Bitmap): FloatArray {
        val detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder().setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL).build()
        )
        val faces = Tasks.await(detector.process(InputImage.fromBitmap(image, 0)))
        detector.close()
        val face = faces.maxByOrNull { it.boundingBox.width() }
        assertNotNull("лицо не найдено", face)
        val embedding = recognizer.embed(image, face!!)
        assertNotNull("нет точек лица", embedding)
        return embedding!!
    }

    @Test
    fun recognisesSamePersonOnly() {
        FaceRecognizer(instrumentation.targetContext).use { recognizer ->
            val original = photo("face.jpg")
            val matrix = Matrix().apply { postRotate(8f); postScale(0.7f, 0.7f) }
            val changed = Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
            val first = embed(recognizer, original)
            val same = FaceMath.cosine(first, embed(recognizer, changed))
            val different = FaceMath.cosine(first, embed(recognizer, photo("other.jpg")))
            Log.i("FaceTest", "same=$same different=$different")
            println("same=$same different=$different")
            assertTrue("тот же человек: $same", same >= FaceMath.THRESHOLD)
            assertTrue("другой человек: $different", different < FaceMath.THRESHOLD)
        }
    }
}
