package com.bloodpressure.diary

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@Composable
internal fun <T : TimedReading> HistoryScreen(
    kind: DiaryKind,
    onKindChange: (DiaryKind) -> Unit,
    history: List<T>,
    busy: Boolean,
    filter: String,
    onFilter: (String) -> Unit,
    onCamera: () -> Unit,
    onManual: () -> Unit,
    onImport: () -> Unit,
    onTrends: () -> Unit,
    onBackup: () -> Unit,
    onEdit: (T) -> Unit,
    onDelete: (T) -> Unit,
    onDeleteAll: () -> Unit,
    latestReading: @Composable (T) -> Unit,
    readingRow: @Composable (T, Boolean, (T) -> Unit, (T) -> Unit) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val days = remember(history, filter) {
        val query = filter.trim().replace('-', '/')
        history.groupBy { timestamp(it.measuredAt, it.offsetSeconds).substringBefore(' ') }
            .filterKeys { it.contains(query) }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 640.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 24.dp)
        ) {
            item("header") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("血壓日記", Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge)
                    TextButton(onClick = onTrends, enabled = !busy) {
                        DiaryIcon(DiaryGlyph.Trend, if (busy) colors.onSurfaceVariant else colors.primary)
                        Spacer(Modifier.width(6.dp))
                        Text("趨勢圖")
                    }
                }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    DiaryKind.entries.forEachIndexed { index, item ->
                        SegmentedButton(
                            selected = item == kind,
                            onClick = { onKindChange(item) },
                            enabled = !busy,
                            shape = SegmentedButtonDefaults.itemShape(index, DiaryKind.entries.size),
                            label = { Text(item.label) }
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            history.firstOrNull()?.let { latest ->
                item("latest") {
                    latestReading(latest)
                    Spacer(Modifier.height(14.dp))
                }
            }
            item("actions") {
                Button(
                    onClick = onCamera,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = MaterialTheme.shapes.medium
                ) {
                    DiaryIcon(DiaryGlyph.Camera, LocalContentColor.current)
                    Spacer(Modifier.width(10.dp))
                    Text(kind.cameraLabel)
                }
                Spacer(Modifier.height(9.dp))
                DiaryPanel(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onImport, enabled = !busy, modifier = Modifier.weight(1f)) {
                            DiaryIcon(DiaryGlyph.Photo, LocalContentColor.current)
                            Spacer(Modifier.width(6.dp))
                            Text("匯入照片")
                        }
                        VerticalDivider(Modifier.height(22.dp), color = colors.outlineVariant)
                        TextButton(onClick = onManual, enabled = !busy, modifier = Modifier.weight(1f)) {
                            DiaryIcon(DiaryGlyph.Add, LocalContentColor.current)
                            Spacer(Modifier.width(6.dp))
                            Text("手動新增")
                        }
                    }
                }
                Spacer(Modifier.height(17.dp))
            }
            item("search") {
                HistoryHeader(kind, history.size, busy, onBackup, onDeleteAll)
                TextField(
                    value = filter,
                    onValueChange = onFilter,
                    placeholder = { Text("依日期查詢（年月日）") },
                    leadingIcon = { DiaryIcon(DiaryGlyph.Search, colors.onSurfaceVariant) },
                    trailingIcon = if (filter.isNotEmpty()) {
                        { TextButton(onClick = { onFilter("") }) { Text("清除") } }
                    } else null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    colors = diaryFieldColors(),
                    shape = MaterialTheme.shapes.medium,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "依日期查詢" }
                )
            }
            if (days.isEmpty()) {
                item("empty") {
                    Spacer(Modifier.height(14.dp))
                    DiaryPanel(Modifier.fillMaxWidth()) {
                        Text(
                            if (history.isEmpty()) "尚無${kind.label}紀錄" else "查無符合日期的紀錄",
                            Modifier.padding(18.dp),
                            color = colors.onSurfaceVariant
                        )
                    }
                }
            }
            for ((date, entries) in days) {
                item("date-$date") {
                    Text(
                        date,
                        Modifier.padding(start = 10.dp, top = 17.dp, bottom = 7.dp).semantics { heading() },
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant
                    )
                }
                itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                    val top = if (index == 0) 18.dp else 0.dp
                    val bottom = if (index == entries.lastIndex) 18.dp else 0.dp
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
                    ) {
                        Column {
                            readingRow(entry, busy, onEdit, onDelete)
                            if (index != entries.lastIndex) {
                                HorizontalDivider(Modifier.padding(start = 16.dp), color = colors.outlineVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LatestReading(entry: Measurement) {
    val colors = MaterialTheme.colorScheme
    DiaryPanel(Modifier.fillMaxWidth(), color = colors.primaryContainer) {
        Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("最近一次量測", style = MaterialTheme.typography.titleMedium, color = colors.onPrimaryContainer)
            Text(
                timestamp(entry.measuredAt, entry.offsetSeconds),
                style = MaterialTheme.typography.bodySmall, color = colors.onPrimaryContainer
            )
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1.7f)) {
                    Text("收縮壓／舒張壓", style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer)
                    Text("${entry.systolic}／${entry.diastolic}", style = MaterialTheme.typography.headlineMedium)
                    Text("mmHg", style = MaterialTheme.typography.bodySmall, color = colors.onPrimaryContainer)
                }
                Column(Modifier.weight(1f)) {
                    Text("脈搏", style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer)
                    Text(entry.pulse.toString(), style = MaterialTheme.typography.headlineMedium)
                    Text("次／分", style = MaterialTheme.typography.bodySmall, color = colors.onPrimaryContainer)
                }
            }
        }
    }
}

@Composable
internal fun HistoryRow(
    entry: Measurement,
    busy: Boolean,
    onEdit: (Measurement) -> Unit,
    onDelete: (Measurement) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val time = timestamp(entry.measuredAt, entry.offsetSeconds).substringAfter(' ')
    var menuOpen by remember { mutableStateOf(false) }
    Row(Modifier.padding(start = 16.dp, end = 7.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(time, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text("${entry.systolic}／${entry.diastolic} mmHg", style = MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.padding(horizontal = 4.dp), horizontalAlignment = Alignment.End) {
            Text("脈搏", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text("${entry.pulse} 次／分", style = MaterialTheme.typography.bodyMedium)
        }
        Box {
            IconButton(
                onClick = { menuOpen = true },
                enabled = !busy,
                modifier = Modifier.semantics { contentDescription = "管理這筆紀錄" }
            ) { DiaryIcon(DiaryGlyph.More, colors.onSurfaceVariant) }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("修改") }, onClick = { menuOpen = false; onEdit(entry) })
                DropdownMenuItem(
                    text = { Text("刪除", color = colors.error) },
                    onClick = { menuOpen = false; onDelete(entry) }
                )
            }
        }
    }
}

@Composable
private fun HistoryHeader(kind: DiaryKind, total: Int, busy: Boolean, onBackup: () -> Unit, onDeleteAll: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("歷史紀錄", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        Box {
            TextButton(enabled = !busy, onClick = { menuOpen = true }) { Text("管理") }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("備份與還原") },
                    onClick = {
                        menuOpen = false
                        onBackup()
                    }
                )
                DropdownMenuItem(
                    text = { Text("刪除全部", color = MaterialTheme.colorScheme.error) },
                    enabled = total > 0,
                    onClick = {
                        menuOpen = false
                        confirm = true
                    }
                )
            }
        }
    }
    if (confirm && total > 0) {
        DiaryDialog(
            onDismissRequest = { confirm = false },
            title = { Text("刪除全部${kind.label}紀錄？") },
            text = { Text("將永久刪除全部 $total 筆${kind.label}紀錄，包含日期篩選未顯示的紀錄。此操作無法復原。") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    confirm = false
                    onDeleteAll()
                }) { Text("刪除全部", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
        )
    }
}
