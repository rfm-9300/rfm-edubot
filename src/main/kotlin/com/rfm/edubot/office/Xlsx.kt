package com.rfm.edubot.office

import kotlinx.datetime.LocalDate
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamReader

/** A workbook sheet read as text: every cell a string (dates as `yyyy-MM-dd`, whole numbers without a decimal point). */
class XlsxSheet(val name: String, val rows: List<List<String>>)

/** Why a file couldn't be read as a workbook. */
class XlsxException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Reads the sheets of an `.xlsx` file (a zip of XML parts) without a spreadsheet library: shared and inline strings,
 * numbers, booleans, and numbers formatted as dates. Formulas are read as the value Excel last stored. The file is
 * untrusted, so the zip is read to a size limit (a bomb stops at [MAX_BYTES]) and the XML is read with no DTD and no
 * external entities.
 */
object XlsxReader {
    const val MAX_BYTES = 64L * 1024 * 1024
    const val MAX_ROWS = 100_000
    const val MAX_COLUMNS = 200
    private const val MAX_PARTS = 2_000

    fun read(bytes: ByteArray): List<XlsxSheet> {
        val parts = unzip(bytes)
        val workbook = parts["xl/workbook.xml"] ?: throw XlsxException("not_a_workbook")
        val rels = parts["xl/_rels/workbook.xml.rels"]?.let(::relationships).orEmpty()
        val strings = parts["xl/sharedStrings.xml"]?.let(::sharedStrings).orEmpty()
        val styles = parts["xl/styles.xml"]?.let(::cellStyles) ?: CellStyles(emptySet(), emptySet())
        val sheets = sheetsOf(workbook)
        if (sheets.isEmpty()) throw XlsxException("no_sheets")
        return sheets.mapIndexed { index, (name, rid) ->
            val target = rels[rid]?.let { if (it.startsWith("/")) it.removePrefix("/") else "xl/$it" } ?: "xl/worksheets/sheet${index + 1}.xml"
            val xml = parts[target] ?: throw XlsxException("missing_sheet")
            XlsxSheet(name, rowsOf(xml, strings, styles))
        }
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val parts = HashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var entry: ZipEntry? = zip.nextEntry
                while (entry != null) {
                    if (parts.size >= MAX_PARTS) throw XlsxException("too_many_parts")
                    if (!entry.isDirectory) {
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) throw XlsxException("too_large")
                            out.write(buffer, 0, n)
                        }
                        parts[entry.name.replace('\\', '/')] = out.toByteArray()
                    }
                    entry = zip.nextEntry
                }
            }
        } catch (e: XlsxException) {
            throw e
        } catch (e: Exception) {
            throw XlsxException("not_a_workbook", e)
        }
        return parts
    }

    private fun reader(bytes: ByteArray): XMLStreamReader {
        val factory = XMLInputFactory.newFactory()
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false)
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        factory.setProperty(XMLInputFactory.IS_COALESCING, true)
        return factory.createXMLStreamReader(ByteArrayInputStream(bytes))
    }

    private inline fun <T> parse(bytes: ByteArray, block: (XMLStreamReader) -> T): T = try {
        val r = reader(bytes)
        try { block(r) } finally { r.close() }
    } catch (e: XlsxException) {
        throw e
    } catch (e: Exception) {
        throw XlsxException("not_a_workbook", e)
    }

    private fun sheetsOf(xml: ByteArray): List<Pair<String, String>> = parse(xml) { r ->
        val out = ArrayList<Pair<String, String>>()
        while (r.hasNext()) {
            if (r.next() == XMLStreamConstants.START_ELEMENT && r.localName == "sheet") {
                val rid = (0 until r.attributeCount).firstOrNull { r.getAttributeLocalName(it) == "id" }?.let { r.getAttributeValue(it) } ?: ""
                out.add((r.getAttributeValue(null, "name") ?: "") to rid)
            }
        }
        out
    }

    private fun relationships(xml: ByteArray): Map<String, String> = parse(xml) { r ->
        val out = HashMap<String, String>()
        while (r.hasNext()) {
            if (r.next() == XMLStreamConstants.START_ELEMENT && r.localName == "Relationship") {
                val id = r.getAttributeValue(null, "Id")
                val target = r.getAttributeValue(null, "Target")
                if (id != null && target != null) out[id] = target
            }
        }
        out
    }

    /** Text of the element the reader is on, including rich-text runs (`<r><t>`), up to its end tag. */
    private fun textOf(r: XMLStreamReader, end: String): String {
        val sb = StringBuilder()
        var inText = false
        while (r.hasNext()) {
            when (r.next()) {
                XMLStreamConstants.START_ELEMENT -> if (r.localName == "t") inText = true else if (r.localName == "rPh") skipTo(r, "rPh")
                XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> if (inText) sb.append(r.text)
                XMLStreamConstants.END_ELEMENT -> {
                    if (r.localName == "t") inText = false
                    if (r.localName == end) return sb.toString()
                }
            }
        }
        return sb.toString()
    }

    private fun skipTo(r: XMLStreamReader, end: String) {
        while (r.hasNext()) if (r.next() == XMLStreamConstants.END_ELEMENT && r.localName == end) return
    }

    private fun sharedStrings(xml: ByteArray): List<String> = parse(xml) { r ->
        val out = ArrayList<String>()
        while (r.hasNext()) if (r.next() == XMLStreamConstants.START_ELEMENT && r.localName == "si") out.add(textOf(r, "si"))
        out
    }

    private val BUILT_IN_DATES = (14..22).toSet() + (27..36).toSet() + (45..47).toSet() + (50..58).toSet()

    /** The cell styles (`s` attribute values) whose number format shows a date, and those that show a percentage. */
    private class CellStyles(val dates: Set<Int>, val percents: Set<Int>)

    private fun cellStyles(xml: ByteArray): CellStyles = parse(xml) { r ->
        val custom = HashMap<Int, String>()
        val styles = ArrayList<Int>()
        var inCellXfs = false
        while (r.hasNext()) {
            when (r.next()) {
                XMLStreamConstants.START_ELEMENT -> when (r.localName) {
                    "numFmt" -> custom[r.getAttributeValue(null, "numFmtId")?.toIntOrNull() ?: -1] = r.getAttributeValue(null, "formatCode") ?: ""
                    "cellXfs" -> inCellXfs = true
                    "xf" -> if (inCellXfs) styles.add(r.getAttributeValue(null, "numFmtId")?.toIntOrNull() ?: 0)
                }
                XMLStreamConstants.END_ELEMENT -> if (r.localName == "cellXfs") inCellXfs = false
            }
        }
        CellStyles(
            dates = styles.withIndex().filter { (_, fmt) -> fmt in BUILT_IN_DATES || custom[fmt]?.let(::looksLikeDate) == true }.map { it.index }.toSet(),
            percents = styles.withIndex().filter { (_, fmt) -> fmt == 9 || fmt == 10 || custom[fmt]?.contains('%') == true }.map { it.index }.toSet(),
        )
    }

    private fun looksLikeDate(format: String): Boolean {
        val bare = format.replace(Regex("\"[^\"]*\""), "").replace(Regex("\\[[^]]*]"), "").replace(Regex("\\\\."), "")
        return Regex("[dmyDMY]").containsMatchIn(bare) && !bare.contains("General", ignoreCase = true)
    }

    private fun columnIndex(ref: String): Int {
        var n = 0
        for (c in ref) {
            if (c !in 'A'..'Z' && c !in 'a'..'z') break
            n = n * 26 + (c.uppercaseChar() - 'A' + 1)
        }
        return n - 1
    }

    private fun rowsOf(xml: ByteArray, strings: List<String>, styles: CellStyles): List<List<String>> = parse(xml) { r ->
        val rows = ArrayList<List<String>>()
        var cells = ArrayList<String>()
        var rowIndex = -1
        while (r.hasNext()) {
            when (r.next()) {
                XMLStreamConstants.START_ELEMENT -> when (r.localName) {
                    "row" -> {
                        rowIndex = r.getAttributeValue(null, "r")?.toIntOrNull()?.minus(1) ?: (rowIndex + 1)
                        if (rowIndex >= MAX_ROWS) throw XlsxException("too_many_rows")
                        cells = ArrayList()
                    }
                    "c" -> {
                        val column = r.getAttributeValue(null, "r")?.let(::columnIndex) ?: cells.size
                        if (column >= MAX_COLUMNS) throw XlsxException("too_many_columns")
                        val type = r.getAttributeValue(null, "t")
                        val style = r.getAttributeValue(null, "s")?.toIntOrNull()
                        val value = cellValue(r, type, if (style in styles.dates) Kind.DATE else if (style in styles.percents) Kind.PERCENT else Kind.NUMBER, strings)
                        while (cells.size < column) cells.add("")
                        if (cells.size == column) cells.add(value) else cells[column] = value
                    }
                }
                XMLStreamConstants.END_ELEMENT -> if (r.localName == "row") {
                    while (rows.size < rowIndex) rows.add(emptyList())
                    rows.add(cells.toList())
                }
            }
        }
        rows
    }

    /** Reads the cell the reader is on, through its end tag. */
    private enum class Kind { NUMBER, DATE, PERCENT }

    private fun cellValue(r: XMLStreamReader, type: String?, kind: Kind, strings: List<String>): String {
        var raw = ""
        var inline = ""
        while (r.hasNext()) {
            when (r.next()) {
                XMLStreamConstants.START_ELEMENT -> when (r.localName) {
                    "v" -> raw = r.elementText
                    "is" -> inline = textOf(r, "is")
                }
                XMLStreamConstants.END_ELEMENT -> if (r.localName == "c") break
            }
        }
        return when (type) {
            "s" -> raw.trim().toIntOrNull()?.let { strings.getOrNull(it) }.orEmpty()
            "inlineStr" -> inline
            "str" -> raw
            "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
            "e" -> ""
            else -> number(raw.trim(), kind)
        }
    }

    private fun number(raw: String, kind: Kind): String {
        if (raw.isEmpty()) return ""
        val value = raw.toBigDecimalOrNull() ?: return raw
        if (kind == Kind.PERCENT) return plain(value.movePointRight(2)) + "%"
        if (kind == Kind.DATE && value.signum() > 0) {
            val days = value.toBigInteger().toLong() - EXCEL_EPOCH_OFFSET
            return runCatching { LocalDate.fromEpochDays(days.toInt()).toString() }.getOrDefault(raw)
        }
        return plain(value)
    }

    private fun plain(value: BigDecimal): String = value.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString()

    /** Excel's day 1 is 1900-01-01 counting its leap-year bug as 1899-12-30 day 0; 1970-01-01 is day 25569. */
    private const val EXCEL_EPOCH_OFFSET = 25569L
}

/** One cell to write. */
sealed interface XlsxCell {
    data class Text(val value: String, val bold: Boolean = false) : XlsxCell
    data class Number(val value: Double) : XlsxCell
    data class Date(val value: LocalDate) : XlsxCell
    data object Blank : XlsxCell
}

/** A sheet to write: [widths] are in characters (a column with none is left at Excel's default), and the first row stays in view. */
class XlsxSheetData(val name: String, val rows: List<List<XlsxCell>>, val widths: List<Int> = emptyList(), val freezeHeader: Boolean = true)

/**
 * Writes a minimal workbook other tools open: text as inline strings (so a value starting with `=` is text, never a
 * formula), numbers, dates in a date format, bold headings, one sheet per [XlsxSheetData].
 */
object XlsxWriter {
    private const val EXCEL_EPOCH_OFFSET = 25569L

    fun write(sheets: List<XlsxSheetData>): ByteArray {
        require(sheets.isNotEmpty()) { "a workbook needs a sheet" }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun part(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            part("[Content_Types].xml", contentTypes(sheets.size))
            part("_rels/.rels", ROOT_RELS)
            part("xl/workbook.xml", workbook(sheets))
            part("xl/_rels/workbook.xml.rels", workbookRels(sheets.size))
            part("xl/styles.xml", STYLES)
            sheets.forEachIndexed { i, sheet -> part("xl/worksheets/sheet${i + 1}.xml", sheetXml(sheet)) }
        }
        return out.toByteArray()
    }

    private fun contentTypes(sheets: Int) = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        append("""<Default Extension="xml" ContentType="application/xml"/>""")
        append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
        append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
        for (i in 1..sheets) append("""<Override PartName="/xl/worksheets/sheet$i.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
        append("</Types>")
    }

    private const val ROOT_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>"""

    private fun workbook(sheets: List<XlsxSheetData>) = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>""")
        sheets.forEachIndexed { i, s -> append("""<sheet name="${xmlEscape(sheetName(s.name, i))}" sheetId="${i + 1}" r:id="rId${i + 1}"/>""") }
        append("</sheets></workbook>")
    }

    private fun workbookRels(sheets: Int) = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        for (i in 1..sheets) append("""<Relationship Id="rId$i" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$i.xml"/>""")
        append("""<Relationship Id="rId${sheets + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        append("</Relationships>")
    }

    /** Style 0 plain, 1 bold, 2 date (built-in 14, which Excel shows in the reader's own date format). */
    private const val STYLES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="3"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/><xf numFmtId="14" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/></cellXfs></styleSheet>"""

    private fun sheetXml(sheet: XlsxSheetData) = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
        if (sheet.freezeHeader) append("""<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>""")
        if (sheet.widths.isNotEmpty()) {
            append("<cols>")
            sheet.widths.forEachIndexed { i, w -> append("""<col min="${i + 1}" max="${i + 1}" width="$w" customWidth="1"/>""") }
            append("</cols>")
        }
        append("<sheetData>")
        sheet.rows.forEachIndexed { r, row ->
            append("""<row r="${r + 1}">""")
            row.forEachIndexed { c, cell ->
                val ref = "${columnName(c)}${r + 1}"
                when (cell) {
                    is XlsxCell.Text -> append("""<c r="$ref" t="inlineStr"${if (cell.bold) """ s="1"""" else ""}><is><t xml:space="preserve">${xmlEscape(cell.value)}</t></is></c>""")
                    is XlsxCell.Number -> if (cell.value.isFinite()) append("""<c r="$ref"><v>${BigDecimal.valueOf(cell.value).stripTrailingZeros().toPlainString()}</v></c>""")
                    is XlsxCell.Date -> append("""<c r="$ref" s="2"><v>${cell.value.toEpochDays() + EXCEL_EPOCH_OFFSET}</v></c>""")
                    XlsxCell.Blank -> Unit
                }
            }
            append("</row>")
        }
        append("</sheetData></worksheet>")
    }

    private fun columnName(index: Int): String {
        var n = index + 1
        val sb = StringBuilder()
        while (n > 0) {
            sb.append('A' + (n - 1) % 26)
            n = (n - 1) / 26
        }
        return sb.reverse().toString()
    }

    /** Excel allows 31 characters and none of `[]:*?/\`. */
    private fun sheetName(name: String, index: Int): String = name.replace(Regex("[\\[\\]:*?/\\\\]"), " ").trim().take(31).ifEmpty { "Sheet${index + 1}" }
}
