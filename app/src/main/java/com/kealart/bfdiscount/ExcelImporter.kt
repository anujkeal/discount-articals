package com.kealart.bfdiscount

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import jxl.Workbook
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.math.BigDecimal
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.min

enum class SemanticField(val label: String) {
    EAN("EAN / Barcode"),
    ARTICLE("Article No."),
    NAME("Product Name"),
    PRICE("Price / MRP"),
    DISCOUNT("Discount / Offer"),
    DISCOUNT_PRICE("Discount Price")
}

data class ColumnMapping(
    val headerRowIndex: Int?, // null if no header row detected
    val eanCol: Int?,
    val articleCol: Int?,
    val nameCol: Int?,
    val priceCol: Int?,
    val discountCol: Int?,
    val discountPriceCol: Int? = null
) {
    fun colFor(field: SemanticField): Int? = when (field) {
        SemanticField.EAN -> eanCol
        SemanticField.ARTICLE -> articleCol
        SemanticField.NAME -> nameCol
        SemanticField.PRICE -> priceCol
        SemanticField.DISCOUNT -> discountCol
        SemanticField.DISCOUNT_PRICE -> discountPriceCol
    }

    fun withCol(field: SemanticField, col: Int?): ColumnMapping = when (field) {
        SemanticField.EAN -> copy(eanCol = col)
        SemanticField.ARTICLE -> copy(articleCol = col)
        SemanticField.NAME -> copy(nameCol = col)
        SemanticField.PRICE -> copy(priceCol = col)
        SemanticField.DISCOUNT -> copy(discountCol = col)
        SemanticField.DISCOUNT_PRICE -> copy(discountPriceCol = col)
    }

    fun summary(): String {
        val parts = mutableListOf<String>()
        if (eanCol != null) parts.add("EAN")
        if (articleCol != null) parts.add("Article")
        if (nameCol != null) parts.add("Name")
        if (priceCol != null) parts.add("Price")
        if (discountCol != null) parts.add("Discount")
        if (discountPriceCol != null) parts.add("Disc. Price")
        return if (parts.isEmpty()) "No columns mapped" else parts.joinToString(" • ")
    }
}

data class ParsedSpreadsheet(
    val fileName: String,
    val sheetName: String,
    val rows: List<List<String>>,
    val maxColumns: Int,
    val mapping: ColumnMapping
) {
    val dataStartRow: Int get() = (mapping.headerRowIndex ?: -1) + 1
    val dataRowCount: Int get() = (rows.size - dataStartRow).coerceAtLeast(0)

    fun columnDisplayName(colIndex: Int): String {
        val letter = colIndexToLetter(colIndex)
        val header = mapping.headerRowIndex?.let { idx ->
            rows.getOrNull(idx)?.getOrNull(colIndex)?.trim()?.takeIf { it.isNotEmpty() }
        }
        return if (header != null) "Col $letter ($header)" else "Col $letter"
    }

    fun previewItems(limit: Int = 3, customMapping: ColumnMapping = mapping): List<DiscountItem> {
        return extractItems(customMapping, fileName, limit)
    }

    fun extractItems(
        customMapping: ColumnMapping = mapping,
        sourceLabel: String = fileName,
        limit: Int = Int.MAX_VALUE
    ): List<DiscountItem> {
        val start = (customMapping.headerRowIndex ?: -1) + 1
        if (start >= rows.size) return emptyList()
        val out = ArrayList<DiscountItem>(min(rows.size - start, limit))
        for (i in start until rows.size) {
            if (out.size >= limit) break
            val row = rows[i]
            val rawEan = customMapping.eanCol?.let { row.getOrNull(it) }.orEmpty().trim()
            val rawArticle = customMapping.articleCol?.let { row.getOrNull(it) }.orEmpty().trim()
            val rawName = customMapping.nameCol?.let { row.getOrNull(it) }.orEmpty().trim()
            val rawPrice = customMapping.priceCol?.let { row.getOrNull(it) }.orEmpty().trim()
            val rawDiscount = customMapping.discountCol?.let { row.getOrNull(it) }.orEmpty().trim()
            val rawDiscountPrice = customMapping.discountPriceCol?.let { row.getOrNull(it) }.orEmpty().trim()

            val ean = normalizeCode(rawEan)
            val article = normalizeCode(rawArticle)
            if (ean == "0" && article == "0" && rawName.isBlank()) continue

            val formattedPrice = formatPrice(rawPrice)
            val formattedDiscountPrice = formatPrice(rawDiscountPrice)
            val (codeIdx, discText) = parseDiscountValue(rawDiscount)

            out.add(
                DiscountItem(
                    ean = if (ean == "0") "" else ean,
                    article = if (article == "0") "" else article,
                    codeIndex = codeIdx,
                    name = rawName.ifBlank {
                        when {
                            article.isNotBlank() && article != "0" -> "Article $article"
                            ean.isNotBlank() && ean != "0" -> "EAN $ean"
                            else -> "Unnamed product"
                        }
                    },
                    price = formattedPrice,
                    discountText = discText,
                    sourceLabel = sourceLabel,
                    discountPrice = formattedDiscountPrice
                )
            )
        }
        return out
    }
}

object ExcelImporter {

    fun parseUri(context: Context, uri: Uri): ParsedSpreadsheet {
        val fileName = resolveFileName(context, uri)
        val lower = fileName.lowercase(Locale.ROOT)
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Could not open selected file")
        if (bytes.isEmpty()) throw IllegalStateException("Selected file is empty")

        val (sheetName, rows) = when {
            lower.endsWith(".xlsx") || isZipHeader(bytes) -> parseXlsx(bytes.inputStream())
            lower.endsWith(".xls") || isOle2Header(bytes) -> parseXls(bytes.inputStream())
            else -> parseCsv(bytes.inputStream())
        }

        val cleanedRows = rows.filter { row -> row.any { it.isNotBlank() } }
        if (cleanedRows.isEmpty()) throw IllegalStateException("No data rows found in $fileName")

        val maxCols = cleanedRows.maxOfOrNull { it.size } ?: 0
        val mapping = ColumnMapper.infer(cleanedRows, maxCols)
        return ParsedSpreadsheet(fileName, sheetName, cleanedRows, maxCols, mapping)
    }

    private fun resolveFileName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "uploaded_data.xlsx"
    }

    private fun isZipHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

    private fun isOle2Header(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte() &&
            bytes[2] == 0x11.toByte() && bytes[3] == 0xE0.toByte()

    // --- XLSX streaming parser (ZipInputStream + XmlPullParser, minSdk 24 safe) ---
    private fun parseXlsx(input: InputStream): Pair<String, List<List<String>>> {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(BufferedInputStream(input)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = entry.name.trimStart('/')
                    if (name == "xl/sharedStrings.xml" ||
                        name == "xl/workbook.xml" ||
                        name == "xl/_rels/workbook.xml.rels" ||
                        (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml"))
                    ) {
                        entries[name] = zis.readBytes()
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val sharedStrings = entries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) } ?: emptyList()
        val sheetNames = parseWorkbookSheetNames(entries["xl/workbook.xml"], entries["xl/_rels/workbook.xml.rels"])

        val sheetEntries = entries.keys
            .filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
            .sortedWith(compareBy({ it.length }, { it }))

        if (sheetEntries.isEmpty()) throw IllegalStateException("No worksheets found in XLSX file")

        var bestName = "Sheet1"
        var bestRows: List<List<String>> = emptyList()
        for (path in sheetEntries) {
            val rows = parseWorksheetXml(entries.getValue(path), sharedStrings)
            if (rows.size > bestRows.size) {
                bestRows = rows
                bestName = sheetNames[path] ?: path.substringAfterLast('/').removeSuffix(".xml")
            }
        }
        return bestName to bestRows
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val list = ArrayList<String>()
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(bytes.inputStream(), "UTF-8")
        var inSi = false
        var inT = false
        val sb = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "si" -> { inSi = true; sb.setLength(0) }
                    "t" -> if (inSi) inT = true
                }
                XmlPullParser.TEXT -> if (inSi && inT) sb.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> inT = false
                    "si" -> { inSi = false; list.add(sb.toString()) }
                }
            }
            event = parser.next()
        }
        return list
    }

    private fun parseWorkbookSheetNames(workbookBytes: ByteArray?, relsBytes: ByteArray?): Map<String, String> {
        if (workbookBytes == null || relsBytes == null) return emptyMap()
        val relMap = HashMap<String, String>()
        runCatching {
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setInput(relsBytes.inputStream(), "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                    val id = parser.getAttributeValue(null, "Id")
                    val target = parser.getAttributeValue(null, "Target")?.trimStart('/')
                    if (id != null && target != null) {
                        val full = if (target.startsWith("xl/")) target else "xl/$target"
                        relMap[id] = full
                    }
                }
                event = parser.next()
            }
        }
        val names = HashMap<String, String>()
        runCatching {
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setInput(workbookBytes.inputStream(), "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                    val name = parser.getAttributeValue(null, "name")
                    val rId = parser.getAttributeValue(null, "r:id")
                        ?: (0 until parser.attributeCount).firstNotNullOfOrNull { idx ->
                            if (parser.getAttributeName(idx).endsWith(":id") || parser.getAttributeName(idx) == "id")
                                parser.getAttributeValue(idx) else null
                        }
                    val target = rId?.let { relMap[it] }
                    if (name != null && target != null) names[target] = name
                }
                event = parser.next()
            }
        }
        return names
    }

    private fun parseWorksheetXml(bytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val rows = ArrayList<List<String>>()
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(bytes.inputStream(), "UTF-8")

        var currentRow: MutableList<String>? = null
        var cellType: String? = null
        var cellColIndex = 0
        var inValue = false
        var inInlineT = false
        val textBuf = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> currentRow = ArrayList()
                    "c" -> {
                        val ref = parser.getAttributeValue(null, "r")
                        cellColIndex = if (ref != null) cellRefToColIndex(ref) else (currentRow?.size ?: 0)
                        cellType = parser.getAttributeValue(null, "t")
                        textBuf.setLength(0)
                    }
                    "v" -> { inValue = true; textBuf.setLength(0) }
                    "t" -> if (cellType == "inlineStr") { inInlineT = true }
                }
                XmlPullParser.TEXT -> if (inValue || inInlineT) textBuf.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v" -> inValue = false
                    "t" -> inInlineT = false
                    "c" -> {
                        val row = currentRow
                        if (row != null) {
                            while (row.size <= cellColIndex) row.add("")
                            val raw = textBuf.toString()
                            val resolved = when (cellType) {
                                "s" -> raw.toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: raw
                                "inlineStr", "str", "e" -> raw
                                "b" -> if (raw == "1") "TRUE" else "FALSE"
                                else -> cleanNumericCell(raw)
                            }
                            row[cellColIndex] = resolved.trim()
                        }
                        cellType = null
                    }
                    "row" -> {
                        currentRow?.let { if (it.any { c -> c.isNotBlank() }) rows.add(it) }
                        currentRow = null
                    }
                }
            }
            event = parser.next()
        }
        return rows
    }

    private fun cellRefToColIndex(ref: String): Int {
        var col = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') col = col * 26 + (ch - 'A' + 1)
            else if (ch in 'a'..'z') col = col * 26 + (ch - 'a' + 1)
            else break
        }
        return (col - 1).coerceAtLeast(0)
    }

    // --- Legacy XLS parser (JExcelApi) ---
    private fun parseXls(input: InputStream): Pair<String, List<List<String>>> {
        val workbook = Workbook.getWorkbook(BufferedInputStream(input))
        try {
            if (workbook.numberOfSheets == 0) throw IllegalStateException("No worksheets found in XLS file")
            var bestSheet = workbook.getSheet(0)
            for (s in 1 until workbook.numberOfSheets) {
                val candidate = workbook.getSheet(s)
                if (candidate.rows > bestSheet.rows) bestSheet = candidate
            }
            val rows = ArrayList<List<String>>(bestSheet.rows)
            for (r in 0 until bestSheet.rows) {
                val rowCells = bestSheet.getRow(r)
                val rowList = ArrayList<String>(rowCells.size)
                for (cell in rowCells) {
                    rowList.add(cleanNumericCell(cell.contents.orEmpty().trim()))
                }
                if (rowList.any { it.isNotBlank() }) rows.add(rowList)
            }
            return bestSheet.name to rows
        } finally {
            workbook.close()
        }
    }

    // --- CSV / TSV parser ---
    private fun parseCsv(input: InputStream): Pair<String, List<List<String>>> {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        val lines = reader.readLines()
        if (lines.isEmpty()) return "CSV" to emptyList()
        val firstLine = lines.first().removePrefix("\uFEFF")
        val delimiter = listOf(',', ';', '\t').maxByOrNull { d -> firstLine.count { it == d } } ?: ','
        val rows = ArrayList<List<String>>(lines.size)
        for ((idx, rawLine) in lines.withIndex()) {
            val line = if (idx == 0) rawLine.removePrefix("\uFEFF") else rawLine
            if (line.isBlank()) continue
            rows.add(splitCsvLine(line, delimiter))
        }
        return "CSV" to rows
    }

    private fun splitCsvLine(line: String, delimiter: Char): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                    sb.append('"')
                    i++
                } else {
                    inQuotes = !inQuotes
                }
            } else if (ch == delimiter && !inQuotes) {
                out.add(cleanNumericCell(sb.toString().trim()))
                sb.setLength(0)
            } else {
                sb.append(ch)
            }
            i++
        }
        out.add(cleanNumericCell(sb.toString().trim()))
        return out
    }

    /** Convert Excel scientific notation like 8.90123456789E+12 or trailing .0 on integer codes into clean string. */
    private fun cleanNumericCell(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.contains('E', ignoreCase = true) || s.endsWith(".0")) {
            val bd = runCatching { BigDecimal(s) }.getOrNull()
            if (bd != null) {
                val stripped = bd.stripTrailingZeros()
                if (stripped.scale() <= 0) return stripped.toPlainString()
                return stripped.toPlainString()
            }
        }
        return s
    }
}

object ColumnMapper {

    private val eanExact = setOf("ean", "ean13", "ean8", "barcode", "gtin", "upc", "upca", "upce", "scancode")
    private val eanPartial = listOf("ean", "barcod", "gtin", "upc", "scancod", "itemcod", "productcod")

    private val articleExact = setOf("article", "artical", "artno", "articleno", "articlenumber", "art", "material", "matnr", "style", "stylecode", "sku", "ref", "reference", "model")
    private val articlePartial = listOf("articl", "artical", "artno", "material", "style", "sku", "model", "ref")

    private val nameExact = setOf("name", "productname", "prodectname", "itemname", "description", "desc", "productdescription", "materialdescription", "title", "product", "item", "particulars")
    private val namePartial = listOf("productnam", "prodectnam", "itemnam", "descript", "title", "name", "particular")

    private val priceExact = setOf("price", "mrp", "rate", "amount", "unitprice", "sellingprice", "saleprice", "retailprice", "cost", "sp", "rsp", "value", "netprice", "grossprice")
    private val pricePartial = listOf("price", "mrp", "rate", "amount", "cost", "rsp", "value")

    private val discountExact = setOf("discount", "disc", "offer", "promo", "promotion", "scheme", "markdown", "off", "deal", "discountcode", "discountpercent")
    private val discountPartial = listOf("discount", "disc", "offer", "promo", "scheme", "markdown", "off", "deal")

    private val discountPriceExact = setOf(
        "discountprice", "discountedprice", "discprice", "offerprice", "finalprice",
        "dealprice", "specialprice", "markdownprice", "afterdiscount", "priceafterdiscount",
        "netpayable", "payableprice"
    )
    private val discountPricePartial = listOf(
        "discountpric", "discountedpric", "discpric", "offerpric", "finalpric",
        "dealpric", "specialpric", "markdownpric", "afterdiscount", "netpayable"
    )

    private val allHeaderKeywords = eanPartial + articlePartial + namePartial + pricePartial + discountPartial + discountPricePartial

    fun infer(rows: List<List<String>>, maxCols: Int): ColumnMapping {
        if (rows.isEmpty() || maxCols == 0) return ColumnMapping(null, null, null, null, null, null, null)

        val headerIdx = detectHeaderRow(rows)
        val dataStart = (headerIdx ?: -1) + 1
        val sampleRows = rows.drop(dataStart).take(120)

        val scores = HashMap<SemanticField, MutableMap<Int, Double>>()
        SemanticField.entries.forEach { scores[it] = HashMap() }

        for (col in 0 until maxCols) {
            val headerNorm = headerIdx?.let { normalizeHeader(rows[it].getOrNull(col).orEmpty()) } ?: ""
            val values = sampleRows.mapNotNull { r -> r.getOrNull(col)?.trim()?.takeIf { it.isNotEmpty() } }
            val isDiscountPriceHeader = headerNorm in discountPriceExact || discountPricePartial.any { headerNorm.contains(it) }

            scores[SemanticField.EAN]!![col] = scoreHeader(headerNorm, eanExact, eanPartial) + scoreEanContent(values)
            scores[SemanticField.ARTICLE]!![col] = scoreHeader(headerNorm, articleExact, articlePartial) + scoreArticleContent(values)
            scores[SemanticField.NAME]!![col] = scoreHeader(headerNorm, nameExact, namePartial) + scoreNameContent(values)
            scores[SemanticField.PRICE]!![col] =
                (if (isDiscountPriceHeader) 0.0 else scoreHeader(headerNorm, priceExact, pricePartial)) + scorePriceContent(values)
            scores[SemanticField.DISCOUNT]!![col] =
                (if (isDiscountPriceHeader) 0.0 else scoreHeader(headerNorm, discountExact, discountPartial)) + scoreDiscountContent(values)
            scores[SemanticField.DISCOUNT_PRICE]!![col] =
                scoreHeader(headerNorm, discountPriceExact, discountPricePartial) +
                if (isDiscountPriceHeader) scorePriceContent(values) else 0.0
        }

        // Greedy assignment in priority order of confidence
        val assignedCols = HashSet<Int>()
        val result = HashMap<SemanticField, Int?>()

        val candidates = mutableListOf<Triple<SemanticField, Int, Double>>()
        for (field in SemanticField.entries) {
            for ((col, sc) in scores[field]!!) {
                if (sc >= 1.5) candidates.add(Triple(field, col, sc))
            }
        }
        candidates.sortByDescending { it.third }

        for ((field, col, _) in candidates) {
            if (result.containsKey(field) || assignedCols.contains(col)) continue
            result[field] = col
            assignedCols.add(col)
        }

        return ColumnMapping(
            headerRowIndex = headerIdx,
            eanCol = result[SemanticField.EAN],
            articleCol = result[SemanticField.ARTICLE],
            nameCol = result[SemanticField.NAME],
            priceCol = result[SemanticField.PRICE],
            discountCol = result[SemanticField.DISCOUNT],
            discountPriceCol = result[SemanticField.DISCOUNT_PRICE]
        )
    }

    private fun detectHeaderRow(rows: List<List<String>>): Int? {
        val scanLimit = min(rows.size, 15)
        var bestIdx: Int? = null
        var bestScore = 0.0
        for (i in 0 until scanLimit) {
            val row = rows[i]
            val nonEmpty = row.map { it.trim() }.filter { it.isNotEmpty() }
            if (nonEmpty.size < 2) continue
            var keywordHits = 0
            var textOnlyCells = 0
            for (cell in nonEmpty) {
                val norm = normalizeHeader(cell)
                if (norm.isEmpty()) continue
                if (allHeaderKeywords.any { norm.contains(it) }) keywordHits++
                if (cell.any(Char::isLetter) && cell.count(Char::isDigit) <= 2) textOnlyCells++
            }
            val score = keywordHits * 4.0 + textOnlyCells * 0.6 - i * 0.05
            if (keywordHits >= 1 && score > bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        if (bestIdx != null) return bestIdx

        // Fallback: if row 0 is all non-numeric text and row 1 has numbers, row 0 is likely a header
        if (rows.size >= 2) {
            val r0 = rows[0].filter { it.isNotBlank() }
            val r1 = rows[1].filter { it.isNotBlank() }
            val r0HasDigits = r0.any { it.all { ch -> ch.isDigit() || ch == '.' || ch == ',' } }
            val r1HasDigits = r1.any { it.any(Char::isDigit) }
            if (r0.size >= 2 && !r0HasDigits && r1HasDigits) return 0
        }
        return null
    }

    private fun normalizeHeader(raw: String): String =
        raw.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun scoreHeader(norm: String, exact: Set<String>, partial: List<String>): Double {
        if (norm.isEmpty()) return 0.0
        if (norm in exact) return 10.0
        if (partial.any { norm.contains(it) }) return 6.5
        return 0.0
    }

    private fun scoreEanContent(values: List<String>): Double {
        if (values.isEmpty()) return 0.0
        var eanLike = 0
        var numericLong = 0
        for (v in values) {
            val digits = v.filter(Char::isDigit)
            val mostlyDigits = digits.length >= (v.length * 0.85)
            if (mostlyDigits && digits.length in 10..14) eanLike++
            else if (mostlyDigits && digits.length in 8..9) numericLong++
        }
        val ratio = (eanLike + numericLong * 0.6) / values.size
        return ratio * 5.5
    }

    private fun scoreArticleContent(values: List<String>): Double {
        if (values.isEmpty()) return 0.0
        var artLike = 0
        for (v in values) {
            val noSpace = !v.contains(' ')
            val len = v.length
            val digits = v.count(Char::isDigit)
            if (noSpace && len in 4..12 && digits >= 3 && !v.contains('.')) artLike++
        }
        return (artLike.toDouble() / values.size) * 3.8
    }

    private fun scoreNameContent(values: List<String>): Double {
        if (values.isEmpty()) return 0.0
        var nameLike = 0
        for (v in values) {
            val letters = v.count(Char::isLetter)
            if (letters >= 4 && v.length >= 6 && (v.contains(' ') || letters > v.count(Char::isDigit))) {
                nameLike++
            }
        }
        return (nameLike.toDouble() / values.size) * 4.5
    }

    private fun scorePriceContent(values: List<String>): Double {
        if (values.isEmpty()) return 0.0
        var priceLike = 0
        for (v in values) {
            if (v.contains('%')) continue
            val cleaned = v.replace(Regex("[₹$€£,\\s]|(?i)rs\\.?|inr"), "")
            val num = cleaned.toDoubleOrNull()
            if (num != null && num > 0.0 && num < 500_000.0) {
                val digitsOnly = v.filter(Char::isDigit)
                // Avoid confusing 8-13 digit barcodes with prices
                if (digitsOnly.length <= 6 || v.contains('.')) priceLike++
            }
        }
        return (priceLike.toDouble() / values.size) * 4.8
    }

    private fun scoreDiscountContent(values: List<String>): Double {
        if (values.isEmpty()) return 0.0
        var discLike = 0
        for (v in values) {
            val lower = v.lowercase(Locale.ROOT)
            when {
                lower.contains('%') || lower.contains("off") || lower.contains("flat") ||
                    lower.contains("b3g1") || lower.contains("b2g1") || lower.contains("buy") -> discLike++
                v.toDoubleOrNull()?.let { it in 0.05..0.95 } == true -> discLike++
            }
        }
        return (discLike.toDouble() / values.size) * 5.0
    }
}

fun colIndexToLetter(index: Int): String {
    var i = index
    val sb = StringBuilder()
    while (i >= 0) {
        sb.append(('A' + (i % 26)))
        i = (i / 26) - 1
    }
    return sb.reverse().toString()
}

fun normalizeCode(value: String): String =
    value.filter(Char::isDigit).trimStart('0').ifEmpty { "0" }

fun formatPrice(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.any { it == '₹' || it == '$' || it == '€' || it == '£' }) return trimmed
    val cleaned = trimmed.replace(",", "").replace(Regex("(?i)^rs\\.?\\s*"), "")
    val num = cleaned.toDoubleOrNull() ?: return trimmed
    return if (num % 1.0 == 0.0) "₹${num.toLong()}" else "₹${"%.2f".format(Locale.US, num)}"
}

fun parseDiscountValue(raw: String): Pair<Int, String> {
    val s = raw.trim()
    if (s.isEmpty()) return -1 to ""
    val lower = s.lowercase(Locale.ROOT)
    if (lower == "no discount" || lower == "none" || lower == "0" || lower == "0%" || lower == "-") {
        return -1 to ""
    }
    // Check decimal fraction like 0.7 -> 70%
    val asDouble = s.toDoubleOrNull()
    if (asDouble != null) {
        return when {
            asDouble in 0.01..0.99 -> {
                val pct = Math.round(asDouble * 100).toInt()
                val idx = when (pct) {
                    70 -> 0; 50 -> 1; 80 -> 2; 90 -> 4; else -> -1
                }
                idx to "$pct%"
            }
            asDouble in 1.0..99.0 -> {
                val pct = Math.round(asDouble).toInt()
                val idx = when (pct) {
                    70 -> 0; 50 -> 1; 80 -> 2; 90 -> 4; else -> -1
                }
                idx to "$pct%"
            }
            else -> -1 to s
        }
    }
    return -1 to s
}
