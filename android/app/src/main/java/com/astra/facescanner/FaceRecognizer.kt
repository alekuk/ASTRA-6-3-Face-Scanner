package com.astra.facescanner

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceLandmark
import java.nio.FloatBuffer

/** Считает отпечаток лица моделью SFace прямо на телефоне. Не потокобезопасен. */
class FaceRecognizer(context: Context) : AutoCloseable {
    private companion object {
        const val SIZE = 112
    }

    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession =
        environment.createSession(context.assets.open("sface.onnx").use { it.readBytes() })

    /** upright — кадр в той же ориентации, в которой ML Kit вернул координаты. null, если точки лица не видны. */
    fun embed(upright: Bitmap, face: Face): FloatArray? {
        fun point(type: Int) = face.getLandmark(type)?.position
        val eyes = listOf(point(FaceLandmark.LEFT_EYE) ?: return null, point(FaceLandmark.RIGHT_EYE) ?: return null)
            .sortedBy { it.x }
        val nose = point(FaceLandmark.NOSE_BASE) ?: return null
        val mouth = listOf(point(FaceLandmark.MOUTH_LEFT) ?: return null, point(FaceLandmark.MOUTH_RIGHT) ?: return null)
            .sortedBy { it.x }
        val points = (eyes + nose + mouth).flatMap { listOf(it.x, it.y) }.toFloatArray()

        val (a, b, tx, ty) = FaceMath.similarity(points, FaceMath.TEMPLATE)
        val matrix = Matrix().apply { setValues(floatArrayOf(a, -b, tx, b, a, ty, 0f, 0f, 1f)) }
        val aligned = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(aligned).drawBitmap(upright, matrix, Paint(Paint.FILTER_BITMAP_FLAG))

        val pixels = IntArray(SIZE * SIZE)
        aligned.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        aligned.recycle()
        // NCHW, порядок RGB, значения 0–255 — как в OpenCV FaceRecognizerSF.
        val input = FloatArray(3 * SIZE * SIZE)
        pixels.forEachIndexed { i, color ->
            input[i] = ((color shr 16) and 0xff).toFloat()
            input[SIZE * SIZE + i] = ((color shr 8) and 0xff).toFloat()
            input[2 * SIZE * SIZE + i] = (color and 0xff).toFloat()
        }
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                return (result[0].value as Array<FloatArray>)[0].copyOf()
            }
        }
    }

    override fun close() = session.close()
}
