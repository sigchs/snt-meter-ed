package ru.snt.meter

import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Писатель .xlsx без внешних библиотек: текстовые и числовые ячейки. */
object XlsxWriter {

    /**
     * rows: значения строк. String -> текст, Number -> число, null -> пустая ячейка.
     * widths: ширина каждого столбца (в символах).
     */
    fun write(target: File, rows: List<List<Any?>>, widths: List<Double>) {
        val nCols = maxOf(widths.size, rows.maxOfOrNull { it.size } ?: 0)
        val colsXml = StringBuilder()
        for (i in 1..nCols) {
            val w = widths.getOrNull(i - 1) ?: 10.0
            colsXml.append("<col min=\"").append(i).append("\" max=\"").append(i)
                .append("\" width=\"").append(fmt(w)).append("\" customWidth=\"1\"/>")
        }

        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
            .append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">")
            .append("<dimension ref=\"A1:").append(colName(nCols - 1))
            .append(rows.size.coerceAtLeast(1)).append("\"/>")
            .append("<cols>").append(colsXml).append("</cols><sheetData>")
        rows.forEachIndexed { rIdx, row ->
            sb.append("<row r=\"").append(rIdx + 1).append("\">")
            row.forEachIndexed { cIdx, v ->
                when (v) {
                    null -> {}
                    is Number -> {
                        sb.append("<c r=\"").append(colName(cIdx)).append(rIdx + 1)
                            .append("\"><v>").append(v.toLong().toString()).append("</v></c>")
                    }
                    else -> {
                        val esc = v.toString()
                            .replace("&", "&amp;").replace("<", "&lt;")
                            .replace(">", "&gt;").replace("\"", "&quot;")
                        sb.append("<c r=\"").append(colName(cIdx)).append(rIdx + 1)
                            .append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                            .append(esc).append("</t></is></c>")
                    }
                }
            }
            sb.append("</row>")
        }
        sb.append("</sheetData></worksheet>")
        val sheet1 = sb.toString()

        val now = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        val workbook = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"" +
            " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">" +
            "<sheets><sheet name=\"Показания\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>"

        val workbookRels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
            "</Relationships>"

        val rootRels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>" +
            "</Relationships>"

        val contentTypes = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
            "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" +
            "<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/>" +
            "<Override PartName=\"/docProps/app.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.extended-properties+xml\"/>" +
            "</Types>"

        val coreProps = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\"" +
            " xmlns:dc=\"http://purl.org/dc/elements/1.1/\"" +
            " xmlns:dcterms=\"http://purl.org/dc/terms/\"" +
            " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">" +
            "<dc:creator>SNT Meter</dc:creator>" +
            "<dcterms:created xsi:type=\"dcterms:W3CDTF\">" + now + "</dcterms:created>" +
            "</cp:coreProperties>"

        val appProps = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\">" +
            "<Application>SNT Meter</Application></Properties>"

        target.parentFile?.mkdirs()
        // запись во временный файл с подменой: пустым файл остаться не может
        val tmp = File(target.parentFile, target.name + ".tmp")
        ZipOutputStream(FileOutputStream(tmp)).use { z ->
            fun put(name: String, data: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(data.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            put("[Content_Types].xml", contentTypes)
            put("_rels/.rels", rootRels)
            put("docProps/app.xml", appProps)
            put("docProps/core.xml", coreProps)
            put("xl/workbook.xml", workbook)
            put("xl/_rels/workbook.xml.rels", workbookRels)
            put("xl/worksheets/sheet1.xml", sheet1)
        }
        tmp.renameTo(target) || run { tmp.copyTo(target, overwrite = true); tmp.delete() }
    }

    private fun colName(idx: Int): String {
        var i = idx
        val sb = StringBuilder()
        while (true) {
            sb.insert(0, ('A' + i % 26))
            i = i / 26 - 1
            if (i < 0) break
        }
        return sb.toString()
    }

    private fun fmt(w: Double) = String.format(Locale.US, "%.2f", w)
}
