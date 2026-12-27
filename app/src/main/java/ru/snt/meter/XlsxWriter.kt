package ru.snt.meter

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Самодостаточный писатель xlsx без внешних библиотек.
 * В отличие от старой версии содержит ОБЯЗАТЕЛЬНУЮ часть xl/styles.xml
 * и регистрирует её в [Content_Types].xml и xl/_rels/workbook.xml.rels —
 * без них Excel на ПК «ремонтирует» файл молча, а мобильные просмотрщики
 * показывают пустой лист.
 *
 * v34e: вставка JPEG-картинок (кропов показаний) в лист через xl/media +
 * xl/drawings. Сигнатура write расширена необязательным параметром images —
 * старые вызовы write(file, rows, widths) работают как раньше.
 *
 * v35: картинки вставляются МИНИАТЮРОЙ фиксированного размера, а высота
 * строк с картинками подгоняется под миниатюру. Раньше кроп вставлялся в
 * натуральную величину (до 720 px) и перекрывал 4–5 соседних строк — было
 * непонятно, к какому участку относится фото, а сам снимок «уезжал» мимо
 * своей строки. Теперь каждое фото сидит ровно в своей строке.
 */
object XlsxWriter {

    /** Картинка для вставки: файл jpg, ячейка (col/row с нуля), размер на листе в пикселях. */
    data class Img(val jpg: File, val col: Int, val row: Int, val widthPx: Int, val heightPx: Int)

    private const val EMU_PER_PX = 9525

    // Миниатюра на листе: не крупнее этого размера (пропорции сохраняются)
    private const val MAX_IMG_W = 110
    private const val MAX_IMG_H = 80
    // Высота строки с картинкой: пиксели в пункты (1 px = 0.75 pt) + запас
    private const val IMG_ROW_PAD_PT = 6.0

    private val XML_DECL = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"

    /** Миниатюрный размер картинки с сохранением пропорций исходника. */
    private fun scaledSize(img: Img): Pair<Int, Int> {
        val k = minOf(
            1f,
            MAX_IMG_W.toFloat() / img.widthPx.coerceAtLeast(1),
            MAX_IMG_H.toFloat() / img.heightPx.coerceAtLeast(1)
        )
        val w = (img.widthPx * k).toInt().coerceAtLeast(1)
        val h = (img.heightPx * k).toInt().coerceAtLeast(1)
        return w to h
    }

    /** Высоты строк (в пунктах), подогнанные под самую крупную картинку в строке. */
    private fun rowHeightsFor(images: List<Img>): Map<Int, Double> {
        val out = mutableMapOf<Int, Double>()
        images.forEach { img ->
            val h = scaledSize(img).second * 0.75 + IMG_ROW_PAD_PT
            val cur = out[img.row] ?: 0.0
            if (h > cur) out[img.row] = h
        }
        return out
    }

    private fun contentTypeXml(withImages: Boolean): String {
        val sb = StringBuilder(XML_DECL)
        sb.append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
        sb.append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
        sb.append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
        if (withImages) sb.append("<Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>")
        sb.append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>")
        sb.append("<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>")
        sb.append("<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>")
        if (withImages) {
            sb.append("<Override PartName=\"/xl/drawings/drawing1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.drawing+xml\"/>")
        }
        sb.append("</Types>")
        return sb.toString()
    }

    private val RELS_ROOT = XML_DECL +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>" +
        "</Relationships>"

    private val RELS_WORKBOOK = XML_DECL +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
        "</Relationships>"

    private val RELS_SHEET = XML_DECL +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/drawing\" Target=\"../drawings/drawing1.xml\"/>" +
        "</Relationships>"

    private fun workbookXml(): String = XML_DECL +
        "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" " +
        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">" +
        "<sheets><sheet name=\"Показания\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>"

    // шапка: белый жирный текст на зелёной заливке, центрирование
    private val STYLES = XML_DECL +
        "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" +
        "<fonts count=\"2\">" +
        "<font><sz val=\"11\"/><name val=\"Calibri\"/></font>" +
        "<font><b/><sz val=\"11\"/><color rgb=\"FFFFFFFF\"/><name val=\"Calibri\"/></font>" +
        "</fonts>" +
        "<fills count=\"3\">" +
        "<fill><patternFill patternType=\"none\"/></fill>" +
        "<fill><patternFill patternType=\"gray125\"/></fill>" +
        "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF1F8A5B\"/><bgColor indexed=\"64\"/></patternFill></fill>" +
        "</fills>" +
        "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>" +
        "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
        "<cellXfs count=\"2\">" +
        "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>" +
        "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"2\" borderId=\"0\" xfId=\"0\" applyFont=\"1\" applyFill=\"1\" applyAlignment=\"1\">" +
        "<alignment horizontal=\"center\" vertical=\"center\"/></xf>" +
        "</cellXfs>" +
        "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>" +
        "</styleSheet>"

    fun write(file: File, rows: List<List<Any?>>, widths: List<Double>, images: List<Img> = emptyList()) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(file))).use { zip ->
            fun part(name: String, data: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
            fun xmlPart(name: String, xml: String) = part(name, xml.toByteArray(Charsets.UTF_8))

            xmlPart("[Content_Types].xml", contentTypeXml(images.isNotEmpty()))
            xmlPart("_rels/.rels", RELS_ROOT)
            xmlPart("xl/workbook.xml", workbookXml())
            xmlPart("xl/_rels/workbook.xml.rels", RELS_WORKBOOK)
            xmlPart("xl/styles.xml", STYLES)
            images.forEachIndexed { i, img ->
                part("xl/media/image" + (i + 1) + ".jpg", img.jpg.readBytes())
            }
            if (images.isNotEmpty()) {
                xmlPart("xl/drawings/drawing1.xml", drawingXml(images))
                xmlPart("xl/drawings/_rels/drawing1.xml.rels", drawingRelsXml(images))
                xmlPart("xl/worksheets/_rels/sheet1.xml.rels", RELS_SHEET)
            }
            xmlPart("xl/worksheets/sheet1.xml", sheetXml(rows, widths, images.isNotEmpty(), rowHeightsFor(images)))
        }
    }

    private fun drawingXml(images: List<Img>): String {
        val sb = StringBuilder(XML_DECL)
        sb.append("<xdr:wsDr xmlns:xdr=\"http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing\" ")
        sb.append("xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" ")
        sb.append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">")
        images.forEachIndexed { i, img ->
            val (w, h) = scaledSize(img)
            val cx = (w * EMU_PER_PX).toString()
            val cy = (h * EMU_PER_PX).toString()
            sb.append("<xdr:oneCellAnchor>")
            sb.append("<xdr:from><xdr:col>").append(img.col).append("</xdr:col><xdr:colOff>19050</xdr:colOff>")
            sb.append("<xdr:row>").append(img.row).append("</xdr:row><xdr:rowOff>19050</xdr:rowOff></xdr:from>")
            sb.append("<xdr:ext cx=\"").append(cx).append("\" cy=\"").append(cy).append("\"/>")
            sb.append("<xdr:pic>")
            sb.append("<xdr:nvPicPr><xdr:cNvPr id=\"").append(i + 2)
            sb.append("\" name=\"Фото ").append(i + 1).append("\"/>")
            sb.append("<xdr:cNvPicPr><a:picLocks noChangeAspect=\"1\"/></xdr:cNvPicPr></xdr:nvPicPr>")
            sb.append("<xdr:blipFill><a:blip r:embed=\"rId").append(i + 1)
            sb.append("\"/><a:stretch><a:fillRect/></a:stretch></xdr:blipFill>")
            sb.append("<xdr:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"").append(cx)
            sb.append("\" cy=\"").append(cy).append("\"/></a:xfrm>")
            sb.append("<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></xdr:spPr>")
            sb.append("</xdr:pic><xdr:clientData/></xdr:oneCellAnchor>")
        }
        sb.append("</xdr:wsDr>")
        return sb.toString()
    }

    private fun drawingRelsXml(images: List<Img>): String {
        val sb = StringBuilder(XML_DECL)
        sb.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        images.forEachIndexed { i, _ ->
            sb.append("<Relationship Id=\"rId").append(i + 1)
            sb.append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\"")
            sb.append(" Target=\"../media/image").append(i + 1).append(".jpg\"/>")
        }
        sb.append("</Relationships>")
        return sb.toString()
    }

    private fun esc(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun colName(i: Int): String {
        var n = i
        val sb = StringBuilder()
        while (true) {
            sb.insert(0, ('A' + n % 26))
            n = n / 26 - 1
            if (n < 0) break
        }
        return sb.toString()
    }

    private fun sheetXml(
        rows: List<List<Any?>>,
        widths: List<Double>,
        withDrawing: Boolean,
        rowHeights: Map<Int, Double> = emptyMap()
    ): String {
        val sb = StringBuilder(XML_DECL)
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" ")
        sb.append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">")
        if (widths.isNotEmpty()) {
            sb.append("<cols>")
            widths.forEachIndexed { i, w ->
                sb.append("<col min=\"").append(i + 1).append("\" max=\"").append(i + 1)
                   .append("\" width=\"").append(w).append("\" customWidth=\"1\"/>")
            }
            sb.append("</cols>")
        }
        sb.append("<sheetData>")
        rows.forEachIndexed { r, row ->
            sb.append("<row r=\"").append(r + 1).append("\"")
            rowHeights[r]?.let { h ->
                // ht в пунктах; картинка в строке видна целиком, без наезда на соседние
                sb.append(" ht=\"").append(h).append("\" customHeight=\"1\"")
            }
            sb.append(">")
            row.forEachIndexed { c, v ->
                if (v == null) return@forEachIndexed
                val ref = colName(c) + (r + 1)
                val style = if (r == 0) " s=\"1\"" else ""
                when (v) {
                    is Boolean ->
                        sb.append("<c r=\"").append(ref).append("\"").append(style)
                          .append(" t=\"b\"><v>").append(if (v) 1 else 0).append("</v></c>")
                    is Number ->
                        sb.append("<c r=\"").append(ref).append("\"").append(style)
                          .append("><v>").append(v).append("</v></c>")
                    else ->
                        sb.append("<c r=\"").append(ref).append("\"").append(style)
                          .append(" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                          .append(esc(v.toString())).append("</t></is></c>")
                }
            }
            sb.append("</row>")
        }
        sb.append("</sheetData>")
        if (withDrawing) sb.append("<drawing r:id=\"rId1\"/>")
        sb.append("</worksheet>")
        return sb.toString()
    }
}
