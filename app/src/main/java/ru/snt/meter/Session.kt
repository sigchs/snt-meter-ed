package ru.snt.meter

import java.io.File

/** Состояние текущего сеанса снятия показаний. */
object Session {
    var plot: Int = 0
    var tariff: Int = 1
    var manual: Boolean = false

    /** Флаг: открыть выбор участка при возврате на главный экран (ввод следующих данных). */
    var autoPick: Boolean = false

    /** Снимок целиком (копия в кэше): то, что попало в кадр или из галереи. */
    var pendingSourceFile: File? = null
    /** Обрезанный фрагмент для подтверждения. */
    var pendingCropBitmap: android.graphics.Bitmap? = null
    /** Варианты распознавания. */
    var pendingCandidates: List<String> = emptyList()
    /** ПАТЧ 4 (этап 1): веса вариантов, параллельно pendingCandidates —
     *  идут в лог этапа 0 и в будущий единый скоринг. */
    var pendingScores: List<Double> = emptyList()
    /** Лучший вариант. */
    var pendingBest: String? = null

    /** ПАТЧ H: контекст шага на момент распознавания — идёт в OcrLog. */
    var pendingExpected: String? = null
    var pendingSibling: String? = null
    var pendingDisplayType: String? = null
    var pendingBlurScore: Float? = null
    var pendingBrightness: Float? = null

    data class Step(
        val label: String,
        var value: String? = null,
        var photoFile: File? = null,
        var fromGallery: Boolean = false,
        /** Обрезанный фрагмент шага: попадает в запись (журнал и Excel). */
        var crop: android.graphics.Bitmap? = null
    )

    val results = androidx.compose.runtime.mutableStateListOf<Step>()

    /** Последняя сохранённая запись — для экрана результата. */
    var lastSaved: Reading? = null

    val labels: List<String>
        get() = if (tariff == 2) listOf("Т1", "Т2", "Сумма") else listOf("Показание")

    fun reset() {
        pendingSourceFile = null
        pendingCropBitmap = null
        pendingCandidates = emptyList()
        pendingScores = emptyList()
        pendingBest = null
        pendingExpected = null
        pendingSibling = null
        pendingDisplayType = null
        pendingBlurScore = null
        pendingBrightness = null
        results.clear()
        manual = false
    }

    fun initSteps(values: List<String?>? = null) {
        results.clear()
        labels.forEachIndexed { i, label ->
            results.add(Step(label, values?.getOrNull(i)))
        }
    }
}
