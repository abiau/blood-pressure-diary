package com.bloodpressure.diary

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val backupFileTime = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss", Locale.ROOT)

internal fun backupFileName(): String = "blood-pressure-diary-${LocalDateTime.now().format(backupFileTime)}.json"

@Composable
internal fun BackupPreviewScreen(
    preview: BackupImport,
    busy: Boolean,
    onSelect: (String, Boolean) -> Unit,
    onRestore: () -> Unit,
    onClose: () -> Unit
) {
    val plan = preview.plan
    val additions = plan.additions.size + preview.selected.size
    val createdOffset = ZoneId.systemDefault().rules.getOffset(plan.createdAt).totalSeconds
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text("匯入備份預覽", style = MaterialTheme.typography.headlineSmall)
        Text("備份時間　${timestamp(plan.createdAt.toEpochMilli(), createdOffset)}")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                DiaryPanel(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("將新增 $additions 筆 · 重複 ${plan.duplicates} 筆")
                        Text("疑似重複 ${plan.suspected.size} 筆 · 衝突 ${plan.conflicts.size} 筆")
                        Text("匯入會合併到手機現有紀錄。較早的備份可能帶回已刪除的紀錄。")
                    }
                }
            }
            if (plan.suspected.isNotEmpty()) {
                item {
                    Column {
                        Text("疑似重複", style = MaterialTheme.typography.titleMedium)
                        Text("時間與數值相同。確認是不同的量測後，再勾選要匯入的資料。")
                    }
                }
                items(plan.suspected, key = { "suspected-${it.reading.backupId}" }) { candidate ->
                    val id = candidate.reading.backupId
                    val selected = id in preview.selected
                    DiaryPanel(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth()
                                .toggleable(selected, enabled = !busy, role = Role.Checkbox) { onSelect(id, it) }
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(selected, onCheckedChange = null, enabled = !busy)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("備份　${candidate.reading.summary()}")
                                Text("相符紀錄　${candidate.match.summary()}")
                            }
                        }
                    }
                }
            }
            if (plan.conflicts.isNotEmpty()) {
                item {
                    Text("已跳過的衝突", style = MaterialTheme.typography.titleMedium)
                }
                items(plan.conflicts) { conflict ->
                    DiaryPanel(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("備份　${conflict.incoming.summary()}")
                            val existing = conflict.existing
                            Text(
                                if (existing == null) "備份內有多個版本，請核對原始紀錄。"
                                else "保留手機紀錄　${existing.summary()}"
                            )
                        }
                    }
                }
            }
            if (plan.additions.isNotEmpty()) {
                item { Text("新增明細", style = MaterialTheme.typography.titleMedium) }
                items(plan.additions, key = { "new-${it.backupId}" }) { reading ->
                    Text(reading.summary(), Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (additions > 0) TextButton(onClick = onClose, enabled = !busy) { Text("取消") }
            Button(onClick = if (additions > 0) onRestore else onClose, enabled = !busy) {
                Text(if (additions > 0) "匯入 $additions 筆" else "完成")
            }
        }
    }
}

private fun BackupReading.summary(): String {
    val at = timestamp(measuredAt, offsetSeconds)
    val offset = ZoneOffset.ofTotalSeconds(offsetSeconds)
    val zone = if (offset == ZoneOffset.UTC) "UTC" else "UTC$offset"
    val value = when (this) {
        is Measurement -> "血壓 $systolic／$diastolic mmHg · 脈搏 $pulse"
        is WeightMeasurement -> "體重 ${formatWeight(tenthsKg)} kg"
    }
    return "$at $zone\n$value"
}
