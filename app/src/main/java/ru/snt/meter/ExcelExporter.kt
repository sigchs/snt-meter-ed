package ru.snt.meter

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Экспорт показаний в xlsx без внешних библиотек.
 * Пишет все обязательные части OOXML (включая xl/styles.xml),
 * поэтому файл корректно открывается в мобильных просмотрщиках и Google Таблицах.
 */
object ExcelExporter {

    /** Одна строка экспорта. Для однотарифного счётчика передайте t2 = null. */
    data class ReadingRow(
        val plot: String,      // «Участок 7»
        val tariff: String,    // «Двухтарифный» / «Однотарифный»
        val t1: Int?,
        val t2: Int? = null,
        val total: Int? = null // если null — считается как t1 + t2 (или t1 для однотарифного)
    )

    private const val MIME =
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    /**
     * Записывает файл в «Загрузки» через MediaStore и возвращает имя файла.
     * Вызов из UI-потока допустим для сотен строк; при больших объёмах — вынести в фоновый поток.
     */
    fun export(context: Context, rows: List<ReadingRow>): String {
        val stamp = SimpleDateFormat("MMMM_yyyy", Locale("ru"))
            .format(Date()).lowercase(Locale.ROOT)
        val name = "показания счетчиков_$stamp.xlsx"

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, MIME)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = context.contentResolver
            .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Не удалось создать файл в «Загрузках»")
        context.contentResolver.openOutputStream(uri)?.use { os -> writeWorkbook(os, rows) }
            ?: throw IllegalStateException("Не удалось открыть поток записи")
        return name
    }

    /** Записывает валидный xlsx в произвольный поток (удобно для тестов и шаринга). */
    fun writeWorkbook(os: OutputStream, rows: List<ReadingRow>, sheetName: String = "Показания") {
        ZipOutputStream(os.buffered()).use { zip ->
            put(zip, "[Content_Types].xml", CONTENT_TYPES)
            put(zip, "_rels/.rels", ROOT_RELS)
            put(zip, "xl/workbook.xml", workbookXml(sheetName))
            put(zip, "xl/_rels/workbook.xml.rels", WORKBOOK_RELS)
            put(zip, "xl/styles.xml", STYLES)
            put(zip, "xl/worksheets/sheet1.xml", sheetXml(rows, sheetName))
        }
    }

    // ---------------------------------------------------------------- частные

    private fun put(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun sheetXml(rows: List<ReadingRow>, sheetName: String): String {
        val sb = StringBuilder()
        sb.append(XML_DECL)
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">")
        sb.append("<cols>")
        sb.append("<col min=\"1\" max=\"1\" width=\"16\" customWidth=\"1\"/>")
        sb.append("<col min=\"2\" max=\"2\" width=\"20\" customWidth=\"1\"/>")
        sb.append("<col min=\"3\" max=\"5\" width=\"12\" customWidth=\"1\"/>")
        sb.append("</cols>")
        sb.append("<sheetData>")
        // шапка
        sb.append("<row r=\"1\" ht=\"24\" customHeight=\"1\">")
        listOf("Участок", "Тарифность", "Т1", "Т2", "Сумма").forEachIndexed { i, h ->
            sb.append(cell("${'A' + i}1", 1, text = h))
        }
        sb.append("</row>")
        // данные
        rows.forEachIndexed { idx, row ->
            val r = idx + 2
            sb.append("<row r=\"$r\">")
            sb.append(cell("A$r", 2, text = row.plot))
            sb.append(cell("B$r", 2, text = row.tariff))
            sb.append(cell("C$r", 3, num = row.t1))
            sb.append(cell("D$r", 3, num = row.t2))
            val total = row.total
                ?: (row.t2?.let { t2 -> row.t1?.plus(t2) } ?: row.t1)
            sb.append(cell("E$r", 3, num = total))
            sb.append("</row>")
        }
        sb.append("</sheetData></worksheet>")
        return sb.toString()
    }

    private fun cell(ref: String, style: Int, text: String? = null, num: Int? = null): String =
        when {
            text != null -> "<c r=\"$ref\" s=\"$style\" t=\"inlineStr\"><is><t>${esc(text)}</t></is></c>"
            num != null  -> "<c r=\"$ref\" s=\"$style\"><v>$num</v></c>"
            else         -> "<c r=\"$ref\" s=\"$style\"/>"
        }

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    // ---------------------------------------------------------------- константы OOXML

    private const val XML_DECL = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"

    private val CONTENT_TYPES = XML_DECL +
        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
        "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" +
        "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>" +
        "</Types>"

    private val ROOT_RELS = XML_DECL +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>" +
        "</Relationships>"

    private val WORKBOOK_RELS = XML_DECL +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
        "</Relationships>"

    private val STYLES = XML_DECL +
        "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" +
        "<fonts count=\"2\">" +
        "<font><sz val=\"11\"/><color rgb=\"FF1A1A1A\"/><name val=\"Calibri\"/></font>" +
        "<font><b/><sz val=\"11\"/><color rgb=\"FFFFFFFF\"/><name val=\"Calibri\"/></font>" +
        "</fonts>" +
        "<fills count=\"3\">" +
        "<fill><patternFill patternType=\"none\"/></fill>" +
        "<fill><patternFill patternType=\"gray125\"/></fill>" +
        "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF17997B\"/><bgColor indexed=\"64\"/></patternFill></fill>" +
        "</fills>" +
        "<borders count=\"2\">" +
        "<border><left/><right/><top/><bottom/><diagonal/></border>" +
        "<border><left style=\"thin\"><color rgb=\"FFCCCCCC\"/></left><right style=\"thin\"><color rgb=\"FFCCCCCC\"/></right><top style=\"thin\"><color rgb=\"FFCCCCCC\"/></top><bottom style=\"thin\"><color rgb=\"FFCCCCCC\"/></bottom></border>" +
        "</borders>" +
        "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
        "<cellXfs count=\"4\">" +
        "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>" +
        "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"2\" borderId=\"1\" xfId=\"0\" applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\"><alignment horizontal=\"center\" vertical=\"center\"/></xf>" +
        "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyBorder=\"1\"/>" +
        "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyBorder=\"1\" applyAlignment=\"1\"><alignment horizontal=\"right\"/></xf>" +
        "</cellXfs>" +
        "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>" +
        "</styleSheet>"
}
