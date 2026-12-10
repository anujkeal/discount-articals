package com.kealart.bfdiscount

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun DatasetManagerDialog(
    datasets: List<SavedDatasetMeta>,
    inbuiltEnabled: Boolean,
    inbuiltCount: Int,
    totalLoaded: Int,
    isBusy: Boolean,
    errorMessage: String?,
    onUploadClick: () -> Unit,
    onToggleInbuilt: (Boolean) -> Unit,
    onToggleDataset: (String, Boolean) -> Unit,
    onDeleteDataset: (SavedDatasetMeta) -> Unit,
    onDismiss: () -> Unit
) {
    var pendingDelete by remember { mutableStateOf<SavedDatasetMeta?>(null) }

    if (pendingDelete != null) {
        val target = pendingDelete!!
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete dataset?", fontWeight = FontWeight.Bold) },
            text = { Text("Remove \"${target.fileName}\" (${target.rowCount} items) from saved data?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onDeleteDataset(target)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFB3261E))
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("Data Sources", fontWeight = FontWeight.Bold)
                Text(
                    "$totalLoaded items active • Saved until deleted",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onUploadClick,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Reading file…")
                    } else {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Upload Excel / CSV (.xlsx, .xls, .csv)")
                    }
                }

                if (!errorMessage.isNullOrBlank()) {
                    Surface(
                        color = Color(0xFFB3261E).copy(alpha = 0.12f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            errorMessage,
                            color = Color(0xFFB3261E),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Inbuilt Black Friday Data", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Text(
                                        if (inbuiltEnabled) "$inbuiltCount items • Built-in" else "Disabled",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(checked = inbuiltEnabled, onCheckedChange = onToggleInbuilt)
                            }
                        }
                    }

                    if (datasets.isEmpty()) {
                        item {
                            Text(
                                "No uploaded Excel files yet. Uploaded files are saved on your device until you delete them.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                    } else {
                        items(datasets, key = { it.id }) { ds ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            ds.fileName,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "${ds.rowCount} items • ${ds.columnSummary}",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Switch(
                                        checked = ds.enabled,
                                        onCheckedChange = { onToggleDataset(ds.id, it) }
                                    )
                                    IconButton(onClick = { pendingDelete = ds }) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = "Delete ${ds.fileName}",
                                            tint = Color(0xFFB3261E)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
fun ImportPreviewDialog(
    parsed: ParsedSpreadsheet,
    onConfirm: (ColumnMapping) -> Unit,
    onCancel: () -> Unit
) {
    var mapping by remember(parsed) { mutableStateOf(parsed.mapping) }
    val preview = remember(parsed, mapping) { parsed.previewItems(limit = 3, customMapping = mapping) }
    val totalExtractable = remember(parsed, mapping) {
        parsed.extractItems(customMapping = mapping).size
    }

    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Column {
                Text("Detected Columns", fontWeight = FontWeight.Bold)
                Text(
                    "${parsed.fileName} (${parsed.sheetName}) • $totalExtractable rows",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 430.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Auto-matched columns (tap any row to adjust):",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                SemanticField.entries.forEach { field ->
                    ColumnMappingRow(
                        label = field.label,
                        selectedCol = mapping.colFor(field),
                        maxCols = parsed.maxColumns,
                        colLabel = { col -> parsed.columnDisplayName(col) },
                        onSelect = { newCol -> mapping = mapping.withCol(field, newCol) }
                    )
                }

                if (preview.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("Preview", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    preview.forEach { item ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(10.dp)) {
                                Text(item.name, fontWeight = FontWeight.Medium, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val meta = buildList {
                                    if (item.ean.isNotBlank()) add("EAN: ${item.ean}")
                                    if (item.article.isNotBlank()) add("Art: ${item.article}")
                                    if (item.price.isNotBlank()) add("Price: ${item.price}")
                                    if (item.discountText.isNotBlank()) add("Disc: ${item.discountText}")
                                }.joinToString("  •  ")
                                if (meta.isNotBlank()) {
                                    Text(meta, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(mapping) },
                enabled = totalExtractable > 0 && (mapping.eanCol != null || mapping.articleCol != null || mapping.nameCol != null)
            ) { Text("Save & Use") }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    )
}

@Composable
private fun ColumnMappingRow(
    label: String,
    selectedCol: Int?,
    maxCols: Int,
    colLabel: (Int) -> String,
    onSelect: (Int?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.fillMaxWidth().clickable { expanded = true }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(0.45f))
                Text(
                    selectedCol?.let(colLabel) ?: "Not present",
                    fontSize = 12.sp,
                    color = if (selectedCol != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(0.55f)
                )
                Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Not present") },
                onClick = { expanded = false; onSelect(null) }
            )
            for (c in 0 until maxCols) {
                DropdownMenuItem(
                    text = { Text(colLabel(c), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = { expanded = false; onSelect(c) }
                )
            }
        }
    }
}
