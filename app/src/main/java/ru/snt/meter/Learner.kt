package ru.snt.meter

import android.content.Context
import org.json.JSONObject

/**
 * Память обучения распознавания.
 * Хранит подтверждённые значения по паре «участок + поле» и последнее
 * подтверждённое показание. На экране подтверждения ранее подтверждённые
 * значения поднимаются в списке вариантов, значения меньше последнего
 * показания уходят в конец — счётчик не отматывается назад.
 */
object Learner {

    private const val PREFS = "snt_learner"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun norm(label: String): String =
        if (label.equals("Показание", ignoreCase = true)) "Т1" else label

    private fun key(plot: Int, label: String): String = plot.toString() + "|" + norm(label)

    private fun freqOf(c: Context, k: String): Map<String, Int> {
        val out = HashMap<String, Int>()
        runCatching {
            val o = JSONObject(prefs(c).getString("freq", "{}") ?: "{}")
            if (o.has(k)) {
                val io = o.getJSONObject(k)
                val it = io.keys()
                while (it.hasNext()) {
                    val kk = it.next()
                    out[kk] = io.optInt(kk, 0)
                }
            }
        }
        return out
    }

    private fun saveFreq(c: Context, k: String, inner: Map<String, Int>) {
        val o = runCatching {
            JSONObject(prefs(c).getString("freq", "{}") ?: "{}")
        }.getOrDefault(JSONObject())
        val io = JSONObject()
        inner.forEach { (kk, v) -> io.put(kk, v) }
        o.put(k, io)
        prefs(c).edit().putString("freq", o.toString()).apply()
    }

    /**
     * Подтверждённое значение: выбор варианта на экране OCR или ручной ввод.
     * origin: "TYPED" — пользователь напечатал значение руками,
     * "SELECTED" — выбрал карточку кандидата. Ручной ввод надёжнее:
     * вес 2 против 1. Порог last_ сдвигается только ручным вводом —
     * клик по карточке кандидата не должен двигать порог.
     */
    fun record(c: Context, plot: Int, label: String, value: String, origin: String = "TYPED") {
        if (value.isEmpty()) return
        val k = key(plot, label)
        val inner = freqOf(c, k).toMutableMap()
        // ручной ввод надёжнее OCR-выбора: вес 2 против 1
        val w = if (origin == "TYPED") 2 else 1
        inner[value] = (inner[value] ?: 0) + w
        // предел: держим не более 8 запомненных значений на поле,
        // вытесняется самое редкое
        if (inner.size > 8) {
            val rarest = inner.entries.minByOrNull { it.value }?.key
            if (rarest != null && rarest != value) inner.remove(rarest)
        }
        saveFreq(c, k, inner)
        // last_ сдвигается только ручным вводом
        if (origin == "TYPED") bumpLast(c, k, value)
    }

    /**
     * Правка в журнале: закрепляем правильное значение. Если исправление
     * снизило уровень (раньше сохранили завышенное), последний уровень
     * корректируется, чтобы не блокировать будущие показания.
     */
    fun correct(c: Context, plot: Int, label: String, old: String?, new: String) {
        if (new.isEmpty()) return
        record(c, plot, label, new)
        val o = old?.toLongOrNull()
        val n = new.toLongOrNull()
        if (o != null && n != null && n < o) {
            val sk = "last_" + key(plot, label)
            val cur = prefs(c).getString(sk, null)?.toLongOrNull()
            if (cur != null && cur > n) prefs(c).edit().putString(sk, n.toString()).apply()
        }
    }

    private fun bumpLast(c: Context, k: String, value: String) {
        val v = value.toLongOrNull() ?: return
        val sk = "last_" + k
        val cur = prefs(c).getString(sk, null)?.toLongOrNull()
        if (cur == null || v >= cur) prefs(c).edit().putString(sk, v.toString()).apply()
    }

    /**
     * Переранжирование поверх контекстного (OcrEngine.rankedFor):
     * 1) подтверждённые значения поднимаются по числу подтверждений;
     * 2) значения меньше последнего показания — в конец списка.
     * expected и sibling оставлены в сигнатуре для совместимости вызова
     * из экрана подтверждения.
     */
    fun rankFor(
        c: Context,
        plot: Int,
        label: String,
        candidates: List<String>,
        expected: String? = null,
        sibling: String? = null
    ): List<String> {
        if (candidates.isEmpty()) return candidates
        val freq = freqOf(c, key(plot, label))
        val last = prefs(c).getString("last_" + key(plot, label), null)?.toLongOrNull()
        val scored = candidates.sortedByDescending { (freq[it] ?: 0).coerceAtMost(4) }
        if (last != null) {
            val ok = scored.filter { (it.toLongOrNull() ?: Long.MIN_VALUE) >= last }
            val bad = scored.filterNot { ok.contains(it) }
            if (ok.isNotEmpty()) return ok + bad
        }
        return scored
    }
}
