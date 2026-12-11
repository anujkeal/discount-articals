package com.kealart.bfdiscount

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

data class DiscountPricing(
    val discountedPrice: String? = null,
    val savings: String? = null,
    val inferredDiscountBadge: String? = null
)

data class DiscountItem(
    val ean: String,
    val article: String,
    val codeIndex: Int,
    val name: String,
    val price: String = "",
    val discountText: String = "",
    val sourceLabel: String = "",
    val isFound: Boolean = true,
    val discountPrice: String = ""
) {
    val pricing: DiscountPricing
        get() = DiscountCalculator.compute(
            price = price,
            discountPrice = discountPrice,
            codeIndex = codeIndex,
            discountText = discountText
        )

    val discountedPrice: String?
        get() = pricing.discountedPrice

    val discount: String
        get() {
            if (discountText.isNotBlank()) return discountText
            return when (codeIndex) {
                0 -> "70%"
                1 -> "50%"
                2 -> "80%"
                3 -> "Flat ₹99"
                4 -> "90%"
                5 -> "Buy 3 Get 1"
                else -> pricing.inferredDiscountBadge
                    ?: pricing.discountedPrice
                    ?: if (price.isNotBlank()) price else "No discount"
            }
        }

    val hasDiscount: Boolean
        get() = codeIndex in 0..5 ||
            (discountText.isNotBlank() && !discountText.equals("no discount", ignoreCase = true)) ||
            (discountPrice.isNotBlank() && pricing.discountedPrice != null && pricing.discountedPrice != price)

    val effectiveDiscountLabel: String
        get() {
            val base = when {
                discountText.isNotBlank() -> discountText
                codeIndex in 0..5 -> discount
                else -> pricing.inferredDiscountBadge ?: ""
            }
            if (base.isBlank()) return ""
            return if (base.trimEnd().endsWith("%")) "${base.trim()} off" else base
        }

    val badgePercent: String?
        get() {
            val base = when {
                discountText.isNotBlank() -> discountText
                codeIndex in 0..5 -> discount
                else -> pricing.inferredDiscountBadge ?: ""
            }
            return PERCENT_REGEX.find(base)?.let { "${it.groupValues[1]}%" }
        }

    companion object {
        private val PERCENT_REGEX = Regex("""(\d+(?:\.\d+)?)\s*%""")
    }
}

private object DiscountCalculator {
    private data class MoneyValue(val symbol: String, val amount: BigDecimal)

    private val percentRegex = Regex("""(-?\d+(?:\.\d+)?)\s*%""")
    private val percentWordRegex = Regex("""(-?\d+(?:\.\d+)?)\s*(?:percent|pct)\b""", RegexOption.IGNORE_CASE)
    private val multiBuyCodeRegex = Regex("""\bb\d+g\d+\b""", RegexOption.IGNORE_CASE)
    private val plusDealRegex = Regex("""\b\d+\s*\+\s*\d+\b""")
    private val amountRegex = Regex("""(\d+(?:,\d{3})*(?:\.\d+)?)""")

    fun compute(
        price: String,
        discountPrice: String,
        codeIndex: Int,
        discountText: String
    ): DiscountPricing {
        val mrp = parseMoney(price)

        if (discountPrice.isNotBlank()) {
            val explicit = parseMoney(discountPrice)
            if (explicit != null) {
                val formattedExplicit = formatMoney(explicit.symbol, explicit.amount)
                if (mrp != null && mrp.amount > explicit.amount) {
                    val savingsAmount = mrp.amount.subtract(explicit.amount)
                    val savingsStr = formatMoney(mrp.symbol, savingsAmount)
                    val inferredBadge = if (mrp.amount > BigDecimal.ZERO) {
                        val pct = savingsAmount.multiply(BigDecimal(100))
                            .divide(mrp.amount, 0, RoundingMode.HALF_UP)
                            .toInt()
                        if (pct in 1..99) "$pct%" else "Save $savingsStr"
                    } else null
                    return DiscountPricing(
                        discountedPrice = formattedExplicit,
                        savings = savingsStr,
                        inferredDiscountBadge = inferredBadge
                    )
                }
                if (mrp != null && mrp.amount.compareTo(explicit.amount) == 0) {
                    return DiscountPricing()
                }
                return DiscountPricing(discountedPrice = formattedExplicit)
            }
            return DiscountPricing(discountedPrice = discountPrice.trim())
        }

        val rawDiscount = discountText.trim()
        if (rawDiscount.isEmpty()) {
            return when (codeIndex) {
                0 -> applyPercent(mrp, BigDecimal(70))
                1 -> applyPercent(mrp, BigDecimal(50))
                2 -> applyPercent(mrp, BigDecimal(80))
                3 -> applyFlatPrice(mrp, "₹", BigDecimal(99))
                4 -> applyPercent(mrp, BigDecimal(90))
                else -> DiscountPricing()
            }
        }

        val lower = rawDiscount.lowercase(Locale.ROOT)
        if (lower == "no discount" || lower == "none" || lower == "0" || lower == "0%" || lower == "-") {
            return DiscountPricing()
        }

        if (lower.contains("buy ") || lower.contains("bogo") ||
            multiBuyCodeRegex.containsMatchIn(lower) || plusDealRegex.containsMatchIn(lower)
        ) {
            return DiscountPricing()
        }

        val pctMatch = percentRegex.find(rawDiscount) ?: percentWordRegex.find(rawDiscount)
        if (pctMatch != null) {
            val pct = pctMatch.groupValues[1].toBigDecimalOrNull()?.abs()
            if (pct != null && pct > BigDecimal.ZERO && pct <= BigDecimal(100)) {
                return applyPercent(mrp, pct)
            }
        }

        val isAmountOff = lower.contains("off") || lower.contains("save") ||
            lower.contains("discount") || lower.contains("disc") ||
            lower.contains("less") || lower.contains("deduct") ||
            rawDiscount.startsWith("-")
        if (isAmountOff) {
            val amount = extractNumber(rawDiscount)
            if (amount != null && amount > BigDecimal.ZERO && mrp != null) {
                val actualOff = amount.min(mrp.amount)
                val finalAmount = mrp.amount.subtract(actualOff).max(BigDecimal.ZERO)
                return DiscountPricing(
                    discountedPrice = formatMoney(mrp.symbol, finalAmount),
                    savings = formatMoney(mrp.symbol, actualOff)
                )
            }
            return DiscountPricing()
        }

        val isFlatPrice = lower.contains("flat") || lower.contains("only") ||
            lower.contains("fixed") || lower.contains("fix") || lower.contains("@")
        if (isFlatPrice) {
            val flatAmount = extractNumber(rawDiscount)
            if (flatAmount != null && flatAmount >= BigDecimal.ZERO) {
                val symbol = detectSymbol(rawDiscount) ?: mrp?.symbol ?: "₹"
                return applyFlatPrice(mrp, symbol, flatAmount)
            }
        }

        return when (codeIndex) {
            0 -> applyPercent(mrp, BigDecimal(70))
            1 -> applyPercent(mrp, BigDecimal(50))
            2 -> applyPercent(mrp, BigDecimal(80))
            3 -> applyFlatPrice(mrp, "₹", BigDecimal(99))
            4 -> applyPercent(mrp, BigDecimal(90))
            else -> DiscountPricing()
        }
    }

    private fun applyPercent(mrp: MoneyValue?, pct: BigDecimal): DiscountPricing {
        if (mrp == null) return DiscountPricing()
        val savingsAmount = mrp.amount.multiply(pct)
            .divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
            .min(mrp.amount)
        val finalAmount = mrp.amount.subtract(savingsAmount).max(BigDecimal.ZERO)
        return DiscountPricing(
            discountedPrice = formatMoney(mrp.symbol, finalAmount),
            savings = formatMoney(mrp.symbol, savingsAmount)
        )
    }

    private fun applyFlatPrice(mrp: MoneyValue?, symbol: String, flatAmount: BigDecimal): DiscountPricing {
        val finalPriceStr = formatMoney(symbol, flatAmount)
        val savingsStr = if (mrp != null && mrp.amount > flatAmount) {
            formatMoney(mrp.symbol, mrp.amount.subtract(flatAmount))
        } else null
        return DiscountPricing(discountedPrice = finalPriceStr, savings = savingsStr)
    }

    private fun detectSymbol(raw: String): String? = when {
        raw.contains('₹') -> "₹"
        raw.contains('$') -> "$"
        raw.contains('€') -> "€"
        raw.contains('£') -> "£"
        else -> null
    }

    private fun extractNumber(raw: String): BigDecimal? {
        val match = amountRegex.find(raw) ?: return null
        return match.groupValues[1].replace(",", "").toBigDecimalOrNull()
    }

    private fun parseMoney(raw: String): MoneyValue? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val symbol = detectSymbol(trimmed) ?: "₹"
        val cleaned = trimmed
            .replace(Regex("[₹$€£,\\s]"), "")
            .replace(Regex("(?i)(?:rs\\.?|inr)"), "")
        if (cleaned.isEmpty()) return null
        val bd = runCatching { BigDecimal(cleaned) }.getOrNull() ?: return null
        if (bd < BigDecimal.ZERO) return null
        return MoneyValue(symbol, bd)
    }

    private fun formatMoney(symbol: String, amount: BigDecimal): String {
        if (amount.compareTo(BigDecimal.ZERO) == 0) return "${symbol}0"
        val rounded = amount.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (rounded.scale() <= 0) {
            "$symbol${rounded.toPlainString()}"
        } else {
            "$symbol${rounded.setScale(2, RoundingMode.HALF_UP).toPlainString()}"
        }
    }
}

data class PrefixResult(val items: List<DiscountItem>, val total: Int)

class DataRepository private constructor(
    private val byEan: HashMap<String, DiscountItem>,
    private val byArticle: HashMap<String, DiscountItem>,
    private val eanSorted: List<Pair<String, DiscountItem>>,
    private val articleSorted: List<Pair<String, DiscountItem>>,
    private val allItems: List<DiscountItem>
) {
    val totalCount: Int get() = allItems.size

    fun exact(number: String): DiscountItem? {
        val key = normalize(number)
        if (key == "0") return null
        return byEan[key] ?: byArticle[key]
    }

    fun prefix(query: String, byArticleNumber: Boolean): PrefixResult {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return PrefixResult(emptyList(), 0)

        // If the user typed letters, search by product name across all loaded items
        if (trimmed.any(Char::isLetter)) {
            if (trimmed.length < 2) return PrefixResult(emptyList(), 0)
            val needle = trimmed.lowercase(Locale.ROOT)
            val found = ArrayList<DiscountItem>(40)
            var total = 0
            for (item in allItems) {
                if (item.name.lowercase(Locale.ROOT).contains(needle) ||
                    item.article.lowercase(Locale.ROOT).contains(needle)
                ) {
                    if (found.size < 40) found.add(item)
                    total++
                }
            }
            return PrefixResult(found, total)
        }

        val q = normalize(trimmed)
        if (q.length < 3 || q == "0") return PrefixResult(emptyList(), 0)
        val source = if (byArticleNumber) articleSorted else eanSorted
        var low = 0
        var high = source.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (source[mid].first < q) low = mid + 1 else high = mid
        }
        val found = ArrayList<DiscountItem>(40)
        var total = 0
        var i = low
        while (i < source.size && source[i].first.startsWith(q)) {
            if (found.size < 40) found.add(source[i].second)
            total++
            i++
        }
        return PrefixResult(found, total)
    }

    companion object {
        fun normalize(value: String): String =
            value.filter(Char::isDigit).trimStart('0').ifEmpty { "0" }

        suspend fun load(context: Context): DataRepository = withContext(Dispatchers.IO) {
            val uploadedItems = DatasetStorage.loadEnabledItems(context)
            val capacity = (uploadedItems.size * 2).coerceAtLeast(16)
            val eanMap = HashMap<String, DiscountItem>(capacity)
            val articleMap = HashMap<String, DiscountItem>(capacity)
            val allList = ArrayList<DiscountItem>(uploadedItems.size)

            for (item in uploadedItems) {
                val ean = normalize(item.ean)
                val article = normalize(item.article)
                val normalizedItem = item.copy(
                    ean = if (ean == "0") "" else ean,
                    article = if (article == "0") "" else article
                )
                allList.add(normalizedItem)
                if (ean != "0") eanMap.putIfAbsent(ean, normalizedItem)
                if (article != "0") articleMap.putIfAbsent(article, normalizedItem)
            }

            val eanSorted = eanMap.entries.map { it.key to it.value }.sortedBy { it.first }
            val articleSorted = articleMap.entries.map { it.key to it.value }.sortedBy { it.first }
            DataRepository(
                byEan = eanMap,
                byArticle = articleMap,
                eanSorted = eanSorted,
                articleSorted = articleSorted,
                allItems = allList
            )
        }
    }
}
