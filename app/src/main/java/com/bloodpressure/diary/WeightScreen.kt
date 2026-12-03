package com.bloodpressure.diary

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun LatestWeight(entry: WeightMeasurement) {
    val colors = MaterialTheme.colorScheme
    DiaryPanel(Modifier.fillMaxWidth(), color = colors.primaryContainer) {
        Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("最新體重", style = MaterialTheme.typography.titleMedium, color = colors.onPrimaryContainer)
            Text("${formatWeight(entry.tenthsKg)} kg", style = MaterialTheme.typography.headlineLarge,
                color = colors.onPrimaryContainer)
            Text(timestamp(entry.measuredAt, entry.offsetSeconds), style = MaterialTheme.typography.bodySmall,
                color = colors.onPrimaryContainer)
        }
    }
}

@Composable
internal fun WeightRow(
    entry: WeightMeasurement,
    busy: Boolean,
    onEdit: (WeightMeasurement) -> Unit,
    onDelete: (WeightMeasurement) -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(timestamp(entry.measuredAt, entry.offsetSeconds).substringAfter(' '),
            modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { onEdit(entry) }, enabled = !busy) {
            Text("${formatWeight(entry.tenthsKg)} kg", style = MaterialTheme.typography.titleMedium)
        }
        Box {
            IconButton(
                onClick = { menuOpen = true },
                enabled = !busy,
                modifier = Modifier.semantics { contentDescription = "管理這筆體重紀錄" }
            ) { DiaryIcon(DiaryGlyph.More, MaterialTheme.colorScheme.onSurfaceVariant) }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("修改") }, onClick = { menuOpen = false; onEdit(entry) })
                DropdownMenuItem(
                    text = { Text("刪除", color = MaterialTheme.colorScheme.error) },
                    onClick = { menuOpen = false; onDelete(entry) }
                )
            }
        }
    }
}

@Composable
internal fun WeightDraftDialog(
    entry: WeightDraft,
    busy: Boolean,
    onChange: (WeightDraft?) -> Unit,
    onSave: () -> Unit,
    error: String?,
    photoUri: Uri?
) {
    DiaryDialog(
        onDismissRequest = { if (!busy) onChange(null) },
        title = {
            Text(when {
                entry.id != 0L -> "修改體重"
                entry.fromPhoto -> "核對體重"
                else -> "新增體重"
            })
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (photoUri != null) WeightPhotoPreview(photoUri, entry.region)
                if (entry.fromPhoto) Text("請核對小數點和量測時間。辨識不清楚時可手動填寫。")
                entry.photoProblem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val unitCandidate = entry.needsUnit
                if (unitCandidate != null && entry.value.isBlank()) {
                    TextButton(onClick = {
                        onChange(entry.copy(value = formatWeight(unitCandidate), needsUnit = null))
                    }, enabled = !busy) { Text("確認為 ${formatWeight(unitCandidate)} kg") }
                }
                TextField(
                    value = entry.value,
                    onValueChange = { if (it.length <= 6) onChange(entry.copy(value = it)) },
                    label = { Text("體重（kg）") },
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    colors = diaryFieldColors(),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                TextField(
                    value = entry.time,
                    onValueChange = { if (it.length <= 21) onChange(entry.copy(time = it)) },
                    label = { Text("量測日期時間") },
                    supportingText = { Text("年/月/日 時:分:秒") },
                    enabled = !busy,
                    singleLine = true,
                    colors = diaryFieldColors(),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                entry.source?.let { Text(it.label, style = MaterialTheme.typography.bodySmall) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = onSave, enabled = !busy, shape = MaterialTheme.shapes.medium) {
                Text(if (photoUri == null) "儲存" else "確認這筆")
            }
        },
        dismissButton = { TextButton(onClick = { onChange(null) }, enabled = !busy) { Text("取消") } }
    )
}

@Composable
private fun WeightPhotoPreview(uri: Uri, region: WeightRegion?) {
    val context = LocalContext.current
    var original by rememberSaveable(uri) { mutableStateOf(false) }
    val preview by produceState<Bitmap?>(null, uri, original, region) {
        value = withContext(Dispatchers.IO) {
            val photo = decodePhoto(context, uri, 1100) ?: return@withContext null
            if (original) photo else {
                val crop = (region ?: WeightRegion.Center).crop(photo)
                if (crop !== photo) photo.recycle()
                crop
            }
        }
    }
    preview?.let { bitmap ->
        val picture = remember(bitmap) { bitmap.asImageBitmap() }
        Image(
            picture, if (original) "體重計原圖" else "體重計局部放大",
            Modifier.fillMaxWidth().height(if (original) 185.dp else 112.dp)
                .clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer),
            contentScale = ContentScale.Fit
        )
    }
    TextButton(onClick = { original = !original }, modifier = Modifier.fillMaxWidth()) {
        Text(if (original) "放大螢幕" else "查看原圖")
    }
}
