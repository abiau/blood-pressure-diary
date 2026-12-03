package com.bloodpressure.diary

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun BatchScreen(batch: ImportBatch, busy: Boolean, model: DiaryModel) {
    val finished = batch.processed == batch.total
    val selected = batch.entries.count { it.selected }
    val ready = batch.entries.count { it.ready }
    var confirmClose by remember { mutableStateOf(false) }
    var confirmSave by remember { mutableStateOf(false) }
    var confirmUnits by remember { mutableStateOf(false) }
    val close = {
        if (!busy) {
            if (batch.entries.isNotEmpty() || !finished) confirmClose = true else model.closeBatch()
        }
    }
    BackHandler(onBack = close)

    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (batch.kind == DiaryKind.Weight) "匯入體重照片" else "批次匯入",
                Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium
            )
            TextButton(enabled = !busy, onClick = close) { Text("結束匯入") }
        }
        DiaryPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("已處理 ${batch.processed}／${batch.total} 張　已儲存 ${batch.saved} 筆",
                    style = MaterialTheme.typography.titleMedium)
                if (batch.duplicates > 0) {
                    Text(
                        if (batch.kind == DiaryKind.Weight) "已略過 ${batch.duplicates} 張時間及體重相同的照片"
                        else "已跳過 ${batch.duplicates} 張量測時間重複的照片",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (!finished) {
                    LinearProgressIndicator(
                        progress = { batch.processed.toFloat() / batch.total },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        if (batch.entries.isNotEmpty()) {
            Text("請對照照片核對。點「核對」可查看原圖與補填數值。", style = MaterialTheme.typography.bodySmall)
        }
        if (finished && batch.entries.any { (it.draft as? WeightDraft)?.needsUnit != null }) {
            TextButton(onClick = { confirmUnits = true }, enabled = !busy) { Text("確認這批照片使用 kg") }
        }
        LazyColumn(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(batch.entries, key = { it.uri.toString() }) { entry ->
                DiaryPanel(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (finished && entry.draft != null) {
                            PhotoPreview(
                                entry.uri,
                                Modifier.size(46.dp).clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.surfaceContainer),
                                maxSide = 144,
                                description = if (batch.kind == DiaryKind.Weight) "體重計照片" else "血壓計照片"
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium)
                            val draft = entry.draft
                            if (draft == null) {
                                Text(entry.problem.orEmpty(), color = MaterialTheme.colorScheme.error)
                            } else {
                                Text(draft.timeLabel, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(draft.displayValues, style = MaterialTheme.typography.bodyMedium)
                                val note = when {
                                    (draft as? WeightDraft)?.needsUnit != null -> null
                                    !draft.isValid -> "待補填或修正"
                                    entry.similar && !entry.reviewed -> "與其他紀錄的時間相近，請核對"
                                    !entry.ready -> "請確認量測時間"
                                    else -> null
                                }
                                if (note != null) {
                                    Text(note, color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        if (entry.draft != null) {
                            val canReview = !busy && (finished || batch.kind == DiaryKind.Pressure)
                            TextButton(enabled = canReview, onClick = { model.editImport(entry) }) { Text("核對") }
                            Checkbox(
                                checked = entry.selected,
                                enabled = canReview && entry.ready,
                                modifier = Modifier.semantics { contentDescription = "選取 ${entry.name}" },
                                onCheckedChange = { model.selectImport(entry.uri, it) }
                            )
                        }
                    }
                }
            }
        }
        if (finished && batch.entries.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(enabled = !busy && ready > 0, onClick = { model.selectCompleteImports(selected != ready) }) {
                    Text(if (ready > 0 && selected == ready) "取消全選" else "全選完整紀錄")
                }
                Button(enabled = !busy && selected > 0, onClick = { confirmSave = true },
                    shape = MaterialTheme.shapes.medium) {
                    Text("儲存 $selected 筆")
                }
            }
        }
    }

    if (confirmUnits) {
        DiaryDialog(
            onDismissRequest = { confirmUnits = false },
            title = { Text("確認照片以 kg 顯示？") },
            text = { Text("請確認照片中的體重計使用公斤。確認後會填入已辨識但單位不清楚的數值，供你核對與勾選。") },
            confirmButton = {
                TextButton(onClick = { confirmUnits = false; model.confirmWeightUnits() }) { Text("確認使用 kg") }
            },
            dismissButton = { TextButton(onClick = { confirmUnits = false }) { Text("取消") } }
        )
    }

    if (confirmSave) {
        DiaryDialog(
            onDismissRequest = { confirmSave = false },
            title = { Text("儲存 $selected 筆紀錄？") },
            text = { Text("請確認勾選的數值與原照片相符。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSave = false
                    model.saveImports()
                }) { Text("確認儲存") }
            },
            dismissButton = { TextButton(onClick = { confirmSave = false }) { Text("返回核對") } }
        )
    }
    if (confirmClose) {
        DiaryDialog(
            onDismissRequest = { confirmClose = false },
            title = { Text("結束這次匯入？") },
            text = { Text("尚未儲存的匯入結果將會清除。") },
            confirmButton = { TextButton(onClick = model::closeBatch) { Text("結束匯入") } },
            dismissButton = { TextButton(onClick = { confirmClose = false }) { Text("繼續") } }
        )
    }
}

@Composable
internal fun PhotoPreview(
    uri: Uri, modifier: Modifier, maxSide: Int, description: String = "血壓計照片"
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, uri, maxSide) {
        value = withContext(Dispatchers.IO) { decodePhoto(context, uri, maxSide) }
    }
    val decoded = bitmap
    if (decoded == null) {
        Spacer(modifier)
    } else {
        val picture = remember(decoded) { decoded.asImageBitmap() }
        Image(picture, description, modifier, contentScale = ContentScale.Fit)
    }
}
