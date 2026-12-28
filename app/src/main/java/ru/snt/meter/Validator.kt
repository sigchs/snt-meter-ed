package ru.snt.meter

import android.content.Context

/**
 * Валидация и выбор кандидата:
 * 1) история участка (монотонность по прошлому месяцу);
 * 2) тариф: Т1/Т2 одной разрядности;
 * 3) сумма = Т1+Т2 (проверка ±10, не кандидат);
 * 4) confidence: если мало — не автоподставлять.
 */
object Validator {

    fun isMonotonic(c: Context, plot: Int, label: String, value: String): Boolean {
        val v = value.toLongOrNull() ?: return false
        val prev = lastReading(c, plot, label) ?: return true
        return v >= prev || (prev - v) > 100_000
    }

    private fun lastReading(c: Context, plot: Int, label: String): Long? {
        val month = Months.minus(1)
        val r = Repo.readingsForMonth(c, month).firstOrNull { it.plot == plot } ?: return null
        return when (label) {
            "Т1", "Показание" -> r.t1?.toLongOrNull()
            "Т2" -> r.t2?.toLongOrNull()
            "Сумма" -> r.sum?.toLongOrNull()
            else -> null
        }
    }

    fun sameLength(sibling: String?, candidate: String): Boolean =
        sibling == null || sibling.isEmpty() || candidate.length == sibling.length

    fun matchesSum(t1: String?, t2: String?, sum: String, tol: Long = 10L): Boolean {
        val a = t1?.toLongOrNull() ?: return false
        val b = t2?.toLongOrNull() ?: 0L
        val s = sum.toLongOrNull() ?: return false
        return kotlin.math.abs(a + b - s) <= tol
    }

    fun isConfident(best: String?, score: Double?): Boolean {
        if (best == null) return false
        if (OcrEngine.isPhantomValue(best)) return false
        return (score ?: 0.0) >= 30.0
    }

    fun rank(
        c: Context,
        plot: Int,
        label: String,
        candidates: List<String>,
        scores: List<Double>,
        expected: String?,
        sibling: String?
    ): List<String> {
        if (candidates.isEmpty()) return candidates
        var list = candidates.filter { !OcrEngine.isPhantomValue(it) }
        if (list.isEmpty()) list = candidates

        val mono = list.filter { isMonotonic(c, plot, label, it) }
        if (mono.isNotEmpty()) list = mono

        if (sibling != null) list = list.sortedByDescending { sameLength(sibling, it) }

        val exp = expected?.toLongOrNull()
        if (exp != null) {
            val near = list.firstOrNull { v ->
                v.toLongOrNull()?.let { kotlin.math.abs(it - exp) <= 10 } == true
            }
            if (near != null) list = listOf(near) + list.filterNot { it == near }
        }
        return list
    }
}
