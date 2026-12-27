package ru.snt.meter

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val MONTHS_RU = listOf(
    "январь", "февраль", "март", "апрель", "май", "июнь",
    "июль", "август", "сентябрь", "октябрь", "ноябрь", "декабрь"
)

object Months {
    private val fmt = SimpleDateFormat("yyyy-MM", Locale.US)

    fun current(): String = fmt.format(Date())

    fun minus(offset: Int): String {
        val c = Calendar.getInstance()
        c.add(Calendar.MONTH, -offset)
        return fmt.format(c.time)
    }

    fun offsetOf(month: String): Int {
        val cur = current()
        if (month >= cur) return 0
        // считаем по годам и месяцам
        val y1 = month.substring(0, 4).toInt()
        val m1 = month.substring(5, 7).toInt()
        val y2 = cur.substring(0, 4).toInt()
        val m2 = cur.substring(5, 7).toInt()
        return (y2 - y1) * 12 + (m2 - m1)
    }

    /** "Декабрь 2026" */
    fun title(month: String): String {
        val y = month.substring(0, 4)
        val m = month.substring(5, 7).toInt()
        val name = MONTHS_RU.getOrNull(m - 1) ?: ""
        return name.replaceFirstChar { it.uppercase() } + " " + y
    }

    /** имя месяца для альбома: "Декабрь 2026" */
    fun albumName(month: String): String = title(month)

    /** имя файла экспорта: "показания счетчиков_декабрь_2026" */
    fun exportName(month: String): String =
        "показания счетчиков_" + (MONTHS_RU.getOrNull(month.substring(5, 7).toInt() - 1) ?: "") + "_" + month.substring(0, 4)
}
