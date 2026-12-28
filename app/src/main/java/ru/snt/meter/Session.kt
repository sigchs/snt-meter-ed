package ru.snt.meter

import java.io.File

object Session {
    var plot: Int = 0
    var tariff: Int = 1
    var manual: Boolean = false
    var autoPick: Boolean = false
    var branch: Int = 1 // 1 = камера, 2 = галерея

    var pendingSourceFile: File? = null
    var pendingCropBitmap: android.graphics.Bitmap? = null
    var pendingCandidates: List<String> = emptyList()
    var pendingScores: List<Double> = emptyList()
    var pendingBest: String? = null
    var pendingExpected: String? = null
    var pendingSibling: String? = null
    var pendingDisplayType: String? = null
    var pendingBlurScore: Float? = null
    var pendingBrightness: Float? = null
    var pendingSegDebug: String? = null

    data class Step(
        val label: String,
        var value: String? = null,
        var photoFile: File? = null,
        var fromGallery: Boolean = false,
        var crop: android.graphics.Bitmap? = null
    )

    val results = androidx.compose.runtime.mutableStateListOf<Step>()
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
        pendingSegDebug = null
        results.clear()
        manual = false
        branch = 1
    }

    fun initSteps(values: List<String?>? = null) {
        results.clear()
        labels.forEachIndexed { i, label -> results.add(Step(label, values?.getOrNull(i))) }
    }
}
