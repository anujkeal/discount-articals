package com.kealart.bfdiscount

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class DiscountItem(
    val ean: String,
    val article: String,
    val codeIndex: Int,
    val name: String,
    val price: String = "",
    val discountText: String = "",
    val sourceLabel: String = "",
    val isFound: Boolean = true
) {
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
                else -> if (price.isNotBlank()) price else "No discount"
            }
        }

    val hasDiscount: Boolean
        get() = codeIndex in 0..5 ||
            (discountText.isNotBlank() && !discountText.equals("no discount", ignoreCase = true))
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
