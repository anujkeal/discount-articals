package com.kealart.bfdiscount

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class SavedDatasetMeta(
    val id: String,
    val fileName: String,
    val sheetName: String,
    val rowCount: Int,
    val columnSummary: String,
    val createdAt: Long,
    val enabled: Boolean = true
)

object DatasetStorage {
    private const val PREFS_NAME = "bf_dataset_prefs"
    private const val KEY_INBUILT_ENABLED = "inbuilt_enabled"
    private const val DIR_NAME = "datasets"
    private const val INDEX_FILE = "index.json"

    private fun dir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun indexFile(context: Context): File = File(dir(context), INDEX_FILE)
    private fun dataFile(context: Context, id: String): File = File(dir(context), "$id.json")

    fun isInbuiltEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_INBUILT_ENABLED, true)

    fun setInbuiltEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_INBUILT_ENABLED, enabled).apply()
    }

    fun listDatasets(context: Context): List<SavedDatasetMeta> {
        val file = indexFile(context)
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val out = ArrayList<SavedDatasetMeta>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.getString("id")
                if (dataFile(context, id).exists()) {
                    out.add(
                        SavedDatasetMeta(
                            id = id,
                            fileName = o.getString("fileName"),
                            sheetName = o.optString("sheetName", ""),
                            rowCount = o.optInt("rowCount", 0),
                            columnSummary = o.optString("columnSummary", ""),
                            createdAt = o.optLong("createdAt", 0L),
                            enabled = o.optBoolean("enabled", true)
                        )
                    )
                }
            }
            out.sortedByDescending { it.createdAt }
        }.getOrDefault(emptyList())
    }

    fun saveDataset(
        context: Context,
        fileName: String,
        sheetName: String,
        columnSummary: String,
        items: List<DiscountItem>
    ): SavedDatasetMeta {
        val id = UUID.randomUUID().toString()
        val rows = JSONArray()
        for (item in items) {
            rows.put(
                JSONArray().apply {
                    put(item.ean)
                    put(item.article)
                    put(item.codeIndex)
                    put(item.name)
                    put(item.price)
                    put(item.discountText)
                }
            )
        }
        dataFile(context, id).writeText(rows.toString(), Charsets.UTF_8)

        val meta = SavedDatasetMeta(
            id = id,
            fileName = fileName,
            sheetName = sheetName,
            rowCount = items.size,
            columnSummary = columnSummary,
            createdAt = System.currentTimeMillis(),
            enabled = true
        )
        val updated = listDatasets(context) + meta
        writeIndex(context, updated)
        return meta
    }

    fun setDatasetEnabled(context: Context, id: String, enabled: Boolean) {
        val updated = listDatasets(context).map { if (it.id == id) it.copy(enabled = enabled) else it }
        writeIndex(context, updated)
    }

    fun deleteDataset(context: Context, id: String) {
        dataFile(context, id).delete()
        val updated = listDatasets(context).filterNot { it.id == id }
        writeIndex(context, updated)
    }

    fun loadEnabledItems(context: Context): List<DiscountItem> {
        val datasets = listDatasets(context).filter { it.enabled }
        if (datasets.isEmpty()) return emptyList()
        val out = ArrayList<DiscountItem>()
        for (meta in datasets) {
            val file = dataFile(context, meta.id)
            if (!file.exists()) continue
            runCatching {
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val row = arr.getJSONArray(i)
                    out.add(
                        DiscountItem(
                            ean = row.optString(0),
                            article = row.optString(1),
                            codeIndex = row.optInt(2, -1),
                            name = row.optString(3),
                            price = row.optString(4),
                            discountText = row.optString(5),
                            sourceLabel = meta.fileName
                        )
                    )
                }
            }
        }
        return out
    }

    private fun writeIndex(context: Context, list: List<SavedDatasetMeta>) {
        val arr = JSONArray()
        for (meta in list) {
            arr.put(
                JSONObject().apply {
                    put("id", meta.id)
                    put("fileName", meta.fileName)
                    put("sheetName", meta.sheetName)
                    put("rowCount", meta.rowCount)
                    put("columnSummary", meta.columnSummary)
                    put("createdAt", meta.createdAt)
                    put("enabled", meta.enabled)
                }
            )
        }
        indexFile(context).writeText(arr.toString(), Charsets.UTF_8)
    }
}
