package com.astra.facescanner

import kotlin.math.sqrt

/** Геометрия выравнивания лица и сравнение отпечатков. Без Android-зависимостей. */
object FaceMath {
    /** Где должны оказаться глаза, нос и углы рта на картинке 112×112 (шаблон ArcFace/SFace). */
    val TEMPLATE = floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f)

    // Порог OpenCV для SFace — 0.363; берём строже, чтобы реже путать людей.
    const val THRESHOLD = 0.42f
    private const val MARGIN = 0.05f

    /**
     * Поворот, масштаб и сдвиг (без искажений), лучше всего переводящие точки from в to.
     * Возвращает [a, b, tx, ty]: x' = a·x − b·y + tx, y' = b·x + a·y + ty.
     */
    fun similarity(from: FloatArray, to: FloatArray): FloatArray {
        val n = from.size / 2
        var fx = 0f; var fy = 0f; var tx = 0f; var ty = 0f
        for (i in 0 until n) {
            fx += from[2 * i] / n; fy += from[2 * i + 1] / n
            tx += to[2 * i] / n; ty += to[2 * i + 1] / n
        }
        var dot = 0f; var cross = 0f; var norm = 0f
        for (i in 0 until n) {
            val sx = from[2 * i] - fx; val sy = from[2 * i + 1] - fy
            val dx = to[2 * i] - tx; val dy = to[2 * i + 1] - ty
            dot += sx * dx + sy * dy
            cross += sx * dy - sy * dx
            norm += sx * sx + sy * sy
        }
        val a = dot / norm
        val b = cross / norm
        return floatArrayOf(a, b, tx - (a * fx - b * fy), ty - (b * fx + a * fy))
    }

    /** Косинусная близость двух отпечатков: 1 — одинаковые. */
    fun cosine(x: FloatArray, y: FloatArray): Float {
        if (x.size != y.size) return 0f
        var dot = 0f; var xx = 0f; var yy = 0f
        for (i in x.indices) { dot += x[i] * y[i]; xx += x[i] * x[i]; yy += y[i] * y[i] }
        return if (xx == 0f || yy == 0f) 0f else dot / sqrt(xx * yy)
    }

    /** Имя из добавленных людей или null, если сходство слабое или двое похожи одинаково. */
    fun match(face: FloatArray, people: Map<String, List<FloatArray>>): String? {
        val scores = people.mapValues { (_, samples) -> samples.maxOfOrNull { cosine(face, it) } ?: 0f }
            .entries.sortedByDescending { it.value }
        val best = scores.firstOrNull() ?: return null
        val second = scores.getOrNull(1)?.value ?: -1f
        return best.key.takeIf { best.value >= THRESHOLD && best.value - second >= MARGIN }
    }
}
