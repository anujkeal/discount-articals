package com.kealart.bfdiscount

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.text.Normalizer
import java.math.BigDecimal
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

internal data class ImportedProduct(
    val ean: String,
    val article: String,
    val name: String,
    val price: String,
    val discount: String,
    val values: Map<String, String>
)

internal data class ImportedCatalog(
    val id: String,
    val fileName: String,
    val importedAt: Long,
    val headers: List<String>,
    val mappedHeaders: Map<String, String>,
    val products: List<ImportedProduct>
)

internal object CatalogStore {
    private const val FILE_NAME = "imported_catalogs.json"

    suspend fun load(context: Context): List<ImportedCatalog> = withContext(Dispatchers.IO) {
        val path = context.getFileStreamPath(FILE_NAME)
        val backup = java.io.File(path.absolutePath + ".bak")
        if (!path.exists() && !backup.exists()) return@withContext emptyList()
        val root = JSONObject(AtomicFile(path).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
        val items = root.optJSONArray("catalogs") ?: JSONArray()
        (0 until items.length()).map { catalogFromJson(items.getJSONObject(it)) }
    }

    suspend fun save(context: Context, catalogs: List<ImportedCatalog>) = withContext(Dispatchers.IO) {
        val catalogArray = JSONArray()
        catalogs.forEach { catalogArray.put(catalogToJson(it)) }
        val root = JSONObject().put("version", 1).put("catalogs", catalogArray)
        val atomic = AtomicFile(context.getFileStreamPath(FILE_NAME))
        val output = atomic.startWrite()
        try {
            output.write(root.toString().toByteArray(Charsets.UTF_8))
            output.flush()
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun catalogToJson(catalog: ImportedCatalog): JSONObject {
        val mapped = JSONObject()
        catalog.mappedHeaders.forEach { (field, header) -> mapped.put(field, header) }
        val headers = JSONArray()
        catalog.headers.forEach { headers.put(it) }
        val products = JSONArray()
        catalog.products.forEach { product ->
            val values = JSONObject()
            product.values.forEach { (header, value) -> values.put(header, value) }
            products.put(
                JSONObject()
                    .put("ean", product.ean)
                    .put("article", product.article)
                    .put("name", product.name)
                    .put("price", product.price)
                    .put("discount", product.discount)
                    .put("values", values)
            )
        }
        return JSONObject()
            .put("id", catalog.id)
            .put("fileName", catalog.fileName)
            .put("importedAt", catalog.importedAt)
            .put("headers", headers)
            .put("mappedHeaders", mapped)
            .put("products", products)
    }

    private fun catalogFromJson(json: JSONObject): ImportedCatalog {
        val headersArray = json.optJSONArray("headers") ?: JSONArray()
        val headers = (0 until headersArray.length()).map { headersArray.optString(it, "") }
        val mappedJson = json.optJSONObject("mappedHeaders") ?: JSONObject()
        val mapped = linkedMapOf<String, String>()
        val keys = mappedJson.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            mapped[key] = mappedJson.optString(key, "")
        }
        val productArray = json.optJSONArray("products") ?: JSONArray()
        val products = (0 until productArray.length()).map { index ->
            val item = productArray.getJSONObject(index)
            val valuesJson = item.optJSONObject("values") ?: JSONObject()
            val values = linkedMapOf<String, String>()
            val valueKeys = valuesJson.keys()
            while (valueKeys.hasNext()) {
                val key = valueKeys.next()
                values[key] = valuesJson.optString(key, "")
            }
            ImportedProduct(
                ean = item.optString("ean", ""),
                article = item.optString("article", ""),
                name = item.optString("name", ""),
                price = item.optString("price", ""),
                discount = item.optString("discount", ""),
                values = values
            )
        }
        return ImportedCatalog(
            id = json.optString("id", UUID.randomUUID().toString()),
            fileName = json.optString("fileName", "Imported spreadsheet"),
            importedAt = json.optLong("importedAt", 0L),
            headers = headers,
            mappedHeaders = mapped,
            products = products
        )
    }
}

internal object SpreadsheetImporter {
    private const val MAX_DOCUMENT_BYTES = 64L * 1024L * 1024L
    private const val MAX_ROWS = 250_000
    private const val MAX_COLUMNS = 512
    private const val RELATIONSHIP_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    suspend fun readCatalog(context: Context, uri: Uri, fileName: String): ImportedCatalog =
        withContext(Dispatchers.IO) {
            val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val rows = context.contentResolver.openInputStream(uri)?.use { input ->
                when (extension) {
                    "xlsx" -> parseXlsx(input)
                    "csv" -> parseCsv(String(readLimited(input, MAX_DOCUMENT_BYTES), Charsets.UTF_8))
                    "xls" -> throw IOException("This is an older .xls workbook. Save it as .xlsx or CSV and import it again.")
                    else -> throw IOException("Choose an .xlsx or .csv spreadsheet.")
                }
            } ?: throw IOException("Could not open the selected spreadsheet.")
            createCatalog(fileName, rows)
        }

    private fun createCatalog(fileName: String, rows: List<List<String>>): ImportedCatalog {
        if (rows.isEmpty()) throw IOException("The spreadsheet is empty.")
        val header = chooseHeader(rows)
            ?: throw IOException("I could not find an EAN or article column. Add a recognizable header such as EAN, barcode, article, SKU, or item number.")
        if (!header.columns.containsKey("ean") && !header.columns.containsKey("article")) {
            throw IOException("I could not identify an EAN or article column.")
        }
        val mappedHeaders = header.columns.mapValues { (_, index) -> header.headers.getOrElse(index) { "Column " + (index + 1) } }
        val products = ArrayList<ImportedProduct>()
        for (rowIndex in header.rowIndex + 1 until rows.size) {
            val row = rows[rowIndex]
            val values = linkedMapOf<String, String>()
            header.headers.forEachIndexed { column, name ->
                val value = row.getOrNull(column)?.trim().orEmpty()
                if (value.isNotEmpty()) values[name] = value
            }
            val ean = header.columns["ean"]?.let { cleanIdentifier(row.getOrNull(it).orEmpty()) }.orEmpty()
            val article = header.columns["article"]?.let { cleanIdentifier(row.getOrNull(it).orEmpty()) }.orEmpty()
            if (ean.isBlank() && article.isBlank()) continue
            products.add(
                ImportedProduct(
                    ean = ean,
                    article = article,
                    name = header.columns["name"]?.let { row.getOrNull(it)?.trim().orEmpty() }.orEmpty(),
                    price = header.columns["price"]?.let { row.getOrNull(it)?.trim().orEmpty() }.orEmpty(),
                    discount = header.columns["discount"]?.let { row.getOrNull(it)?.trim().orEmpty() }.orEmpty(),
                    values = values
                )
            )
            if (products.size > MAX_ROWS) throw IOException("The spreadsheet contains too many product rows.")
        }
        if (products.isEmpty()) throw IOException("No product rows with an EAN or article value were found.")
        return ImportedCatalog(
            id = UUID.randomUUID().toString(),
            fileName = fileName,
            importedAt = System.currentTimeMillis(),
            headers = header.headers,
            mappedHeaders = mappedHeaders,
            products = products
        )
    }

    private data class HeaderChoice(
        val rowIndex: Int,
        val headers: List<String>,
        val columns: Map<String, Int>,
        val score: Double
    )

    private fun chooseHeader(rows: List<List<String>>): HeaderChoice? {
        var best: HeaderChoice? = null
        val candidateCount = minOf(rows.size, 30)
        for (rowIndex in 0 until candidateCount) {
            val sourceHeaders = rows[rowIndex]
            if (sourceHeaders.none { it.isNotBlank() }) continue
            val sample = rows.drop(rowIndex + 1).take(30)
            val width = minOf(MAX_COLUMNS, maxOf(sourceHeaders.size, sample.maxOfOrNull { it.size } ?: 0))
            if (width == 0) continue
            val rawHeaders = (0 until width).map { sourceHeaders.getOrNull(it)?.trim().orEmpty() }
            val headers = uniqueHeaders(rawHeaders)
            val columns = linkedMapOf<String, Int>()
            headers.forEachIndexed { index, label ->
                val field = classifyHeader(rawHeaders[index])
                if (field != null && !columns.containsKey(field)) columns[field] = index
            }
            if (!columns.containsKey("ean")) {
                val inferred = inferEanColumn(sample, width, columns["article"])
                if (inferred != null) columns["ean"] = inferred
            }
            val weight = mapOf("ean" to 40.0, "article" to 30.0, "name" to 12.0, "price" to 8.0, "discount" to 6.0)
            val mappedScore = columns.keys.sumOf { weight[it] ?: 0.0 }
            val headerCount = rawHeaders.count { it.isNotBlank() }
            val score = mappedScore + headerCount * 0.35 - rowIndex * 0.001
            if (columns.containsKey("ean") || columns.containsKey("article")) {
                if (best == null || score > best.score) best = HeaderChoice(rowIndex, headers, columns, score)
            }
        }
        return best
    }

    private fun classifyHeader(value: String): String? {
        val token = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() && it.isLetterOrDigit() }
        if (token.isBlank()) return null
        if (token.contains("ean") || token.contains("barcode") || token.contains("gtin") || token.contains("upc")) return "ean"
        if (token.contains("article") || token.contains("artical") || token.contains("sku") ||
            token.contains("itemno") || token.contains("itemnumber") || token.contains("itemcode") ||
            token.contains("materialno") || token.contains("productid") || token.contains("productcode") ||
            token.contains("productnumber") || token.contains("stockcode") || token == "art" || token.startsWith("artno")) return "article"
        if (token.contains("discount") || token.contains("promotion") || token.contains("promo") ||
            token.contains("offer") || token.contains("saving")) return "discount"
        if (token.contains("price") || token.contains("mrp") || token.contains("amount") ||
            token.contains("cost") || token.contains("sellingprice") || token.contains("retailprice")) return "price"
        if (token.contains("name") || token.contains("description") || token.contains("title") ||
            token == "product" || token.contains("productname") || token.contains("itemdescription")) return "name"
        return null
    }

    private fun inferEanColumn(rows: List<List<String>>, width: Int, articleColumn: Int?): Int? {
        val sample = rows.filter { row -> row.any { it.isNotBlank() } }.take(30)
        if (sample.isEmpty()) return null
        var bestColumn: Int? = null
        var bestScore = 0.0
        for (column in 0 until width) {
            if (column == articleColumn) continue
            val values = sample.mapNotNull { row -> row.getOrNull(column)?.trim()?.takeIf { it.isNotEmpty() } }
            if (values.isEmpty()) continue
            val matches = values.count { cleanIdentifier(it).matches(Regex("(\\d{8}|\\d{12}|\\d{13}|\\d{14})")) }
            val ratio = matches.toDouble() / values.size
            if (matches > 0 && ratio >= 0.65) {
                val thirteenDigitCount = values.count { cleanIdentifier(it).length == 13 }
                val score = ratio * 100.0 + matches + thirteenDigitCount * 0.25
                if (score > bestScore) {
                    bestScore = score
                    bestColumn = column
                }
            }
        }
        return bestColumn
    }

    private fun uniqueHeaders(values: List<String>): List<String> {
        val counts = linkedMapOf<String, Int>()
        return values.mapIndexed { index, value ->
            val base = value.ifBlank { "Column " + (index + 1) }
            val count = (counts[base] ?: 0) + 1
            counts[base] = count
            if (count == 1) base else base + " (" + count + ")"
        }
    }

    private fun cleanIdentifier(value: String): String {
        val text = value.trim()
        if (text.isEmpty()) return ""
        if (text.matches(Regex("[+-]?\\d+(\\.0+)?"))) return text.substringBefore('.')
        if (text.matches(Regex("[0-9]+(\\.[0-9]+)?[Ee][+-]?[0-9]+"))) {
            return runCatching { BigDecimal(text).stripTrailingZeros().toPlainString() }.getOrDefault(text)
        }
        return text
    }

    private fun parseCsv(textWithBom: String): List<List<String>> {
        val text = textWithBom.removePrefix("\uFEFF")
        val delimiter = detectDelimiter(text)
        val rows = ArrayList<List<String>>()
        val row = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var index = 0
        fun finishCell() {
            if (row.size >= MAX_COLUMNS) throw IOException("The spreadsheet has more than 512 columns.")
            row.add(cell.toString())
            cell.setLength(0)
        }
        fun finishRow() {
            finishCell()
            if (row.any { it.isNotBlank() }) rows.add(row.toList())
            row.clear()
            if (rows.size > MAX_ROWS + 30) throw IOException("The spreadsheet contains too many rows.")
        }
        while (index < text.length) {
            val char = text[index]
            when {
                char == '"' && quoted && index + 1 < text.length && text[index + 1] == '"' -> {
                    cell.append('"')
                    index++
                }
                char == '"' -> quoted = !quoted
                char == delimiter && !quoted -> finishCell()
                (char == '\n' || char == '\r') && !quoted -> {
                    finishRow()
                    if (char == '\r' && index + 1 < text.length && text[index + 1] == '\n') index++
                }
                else -> cell.append(char)
            }
            index++
        }
        if (quoted) throw IOException("The CSV file has an unfinished quoted cell.")
        if (cell.isNotEmpty() || row.isNotEmpty()) finishRow()
        return rows
    }

    private fun detectDelimiter(text: String): Char {
        val sample = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return ','
        val candidates = listOf(',', ';', '\t')
        return candidates.maxByOrNull { delimiter ->
            var count = 0
            var quoted = false
            sample.forEach { char ->
                if (char == '"') quoted = !quoted
                else if (char == delimiter && !quoted) count++
            }
            count
        } ?: ','
    }

    private fun parseXlsx(input: InputStream): List<List<String>> {
        val entries = linkedMapOf<String, ByteArray>()
        var totalBytes = 0L
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory && entry.name.startsWith("xl/") &&
                    (entry.name.endsWith(".xml") || entry.name.endsWith(".rels"))) {
                    val bytes = readZipEntry(zip, MAX_DOCUMENT_BYTES - totalBytes)
                    totalBytes += bytes.size
                    entries[entry.name] = bytes
                }
                zip.closeEntry()
            }
        }
        val workbook = entries["xl/workbook.xml"] ?: throw IOException("This does not look like a valid .xlsx workbook.")
        val relationships = entries["xl/_rels/workbook.xml.rels"]
        val sheetPath = resolveFirstSheetPath(workbook, relationships)
        val sheet = entries[sheetPath] ?: throw IOException("The workbook's first worksheet could not be read.")
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let(::parseSharedStrings).orEmpty()
        return parseWorksheet(sheet, sharedStrings)
    }

    private fun readZipEntry(input: InputStream, remainingBytes: Long): ByteArray {
        if (remainingBytes <= 0L) throw IOException("The uncompressed workbook is larger than 64 MB.")
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > remainingBytes) throw IOException("The uncompressed workbook is larger than 64 MB.")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun xmlParser(bytes: ByteArray): XmlPullParser =
        Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(ByteArrayInputStream(bytes), "UTF-8")
        }

    private fun resolveFirstSheetPath(workbook: ByteArray, relationships: ByteArray?): String {
        var relationshipId: String? = null
        val workbookParser = xmlParser(workbook)
        var event = workbookParser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && workbookParser.name == "sheet") {
                relationshipId = workbookParser.getAttributeValue(RELATIONSHIP_NS, "id")
                    ?: workbookParser.getAttributeValue(null, "r:id")
                break
            }
            event = workbookParser.next()
        }
        var target: String? = null
        if (relationshipId != null && relationships != null) {
            val parser = xmlParser(relationships)
            event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "Relationship" &&
                    parser.getAttributeValue(null, "Id") == relationshipId) {
                    target = parser.getAttributeValue(null, "Target")
                    break
                }
                event = parser.next()
            }
        }
        val requested = target?.let(::normalizeZipPath) ?: "xl/worksheets/sheet1.xml"
        return requested
    }

    private fun normalizeZipPath(target: String): String {
        val initial = if (target.startsWith("/")) target.removePrefix("/") else "xl/" + target
        val parts = ArrayList<String>()
        initial.split('/').forEach { part ->
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(part)
            }
        }
        return parts.joinToString("/")
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val strings = ArrayList<String>()
        val parser = xmlParser(bytes)
        var inItem = false
        var current = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "si") {
                inItem = true
                current = StringBuilder()
            } else if (event == XmlPullParser.START_TAG && parser.name == "t" && inItem) {
                current.append(parser.nextText())
            } else if (event == XmlPullParser.END_TAG && parser.name == "si" && inItem) {
                strings.add(current.toString())
                inItem = false
            }
            event = parser.next()
        }
        return strings
    }

    private fun parseWorksheet(bytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val rows = ArrayList<List<String>>()
        val parser = xmlParser(bytes)
        var cells: MutableMap<Int, String>? = null
        var currentColumn = -1
        var currentType = ""
        var rawValue = StringBuilder()
        var inlineValue = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when {
                event == XmlPullParser.START_TAG && parser.name == "row" -> cells = linkedMapOf()
                event == XmlPullParser.START_TAG && parser.name == "c" -> {
                    val reference = parser.getAttributeValue(null, "r").orEmpty()
                    currentColumn = columnIndex(reference)
                    currentType = parser.getAttributeValue(null, "t").orEmpty()
                    rawValue = StringBuilder()
                    inlineValue = StringBuilder()
                }
                event == XmlPullParser.START_TAG && parser.name == "v" && currentColumn >= 0 ->
                    rawValue.append(parser.nextText())
                event == XmlPullParser.START_TAG && parser.name == "t" && currentColumn >= 0 && currentType == "inlineStr" ->
                    inlineValue.append(parser.nextText())
                event == XmlPullParser.END_TAG && parser.name == "c" && currentColumn >= 0 -> {
                    val raw = if (currentType == "inlineStr") inlineValue.toString() else rawValue.toString()
                    val value = if (currentType == "s") {
                        val sharedIndex = raw.toIntOrNull()
                        if (sharedIndex != null && sharedIndex in sharedStrings.indices) sharedStrings[sharedIndex] else raw
                    } else raw
                    if (currentColumn < MAX_COLUMNS) cells?.set(currentColumn, value)
                    currentColumn = -1
                }
                event == XmlPullParser.END_TAG && parser.name == "row" -> {
                    val rowCells = cells.orEmpty()
                    val maxColumn = rowCells.keys.maxOrNull() ?: -1
                    if (maxColumn >= 0) {
                        val row = MutableList(maxColumn + 1) { "" }
                        rowCells.forEach { (column, value) -> row[column] = value }
                        rows.add(row)
                        if (rows.size > MAX_ROWS + 30) throw IOException("The spreadsheet contains too many rows.")
                    }
                    cells = null
                }
            }
            event = parser.next()
        }
        return rows
    }

    private fun columnIndex(reference: String): Int {
        var value = 0
        for (char in reference.takeWhile { it.isLetter() }) {
            value = value * 26 + (char.uppercaseChar() - 'A' + 1)
        }
        return value - 1
    }

    private fun readLimited(input: InputStream, maximum: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > maximum) throw IOException("The spreadsheet is larger than 64 MB.")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
