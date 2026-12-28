package ru.snt.meter

import android.content.Context
import org.json.JSONObject

/**
 * Память обучения распознавания.
 * ПАТЧ G: фантомы не пишутся в частоты и не поднимаются в ранжировании;
 * ожидание (Сумма = Т1+Т2) с допуском ±10 применяется последним шагом.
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

    fun record(c: Context, plot: Int, label: String, value: String, origin: String = "TYPED") {
        if (value.isEmpty()) return
        // ПАТЧ G: фантомы не запоминаем
        if (OcrEngine.isPhantomValue(value)) return
        val k = key(plot, label)
        val inner = freqOf(c, k).toMutableMap()
        val w = if (origin == "TYPED") 2 else 1
        inner[value] = (inner[value] ?: 0) + w
        if (inner.size > 8) {
            val rarest = inner.entries.minByOrNull { it.value }?.key
            if (rarest != null && rarest != value) inner.remove(rarest)
        }
        saveFreq(c, k, inner)
        if (origin == "TYPED") bumpLast(c, k, value)
    }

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
     * ПАТЧ G: фантомы отфильтровываются; значения меньше последнего показания — в конец;
     * ожидание (Сумма = Т1+Т2) с допуском ±10 поднимается последним шагом.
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

        // ПАТЧ G: фантомы уходят вниз (если есть не-фантомы)
        val nonPhantom = candidates.filter { !OcrEngine.isPhantomValue(it) }
        val pool = nonPhantom.ifEmpty { candidates }

        val scored = pool.sortedByDescending { (freq[it] ?: 0).coerceAtMost(4) }
        val withMonotonic = if (last != null) {
            val ok = scored.filter { (it.toLongOrNull() ?: Long.MIN_VALUE) >= last }
            val bad = scored.filterNot { ok.contains(it) }
            if (ok.isNotEmpty()) ok + bad else scored
        } else scored

        // ПАТЧ G: ожидание с допуском ±10 — в начало
        val exp = expected?.toLongOrNull()
        if (exp != null && withMonotonic.isNotEmpty()) {
            val near = withMonotonic.firstOrNull { v ->
                v.toLongOrNull()?.let { kotlin.math.abs(it - exp) <= 10 } == true
            }
            if (near != null) return listOf(near) + withMonotonic.filterNot { it == near }
        }
        return withMonotonic
    }
}
