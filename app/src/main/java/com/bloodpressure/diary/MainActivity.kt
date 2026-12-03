package com.bloodpressure.diary

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val diary by viewModels<DiaryModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) importSharedPhotos(intent)
        setContent {
            DiaryTheme {
                DiaryScreen(diary) { orientation ->
                    if (requestedOrientation != orientation) requestedOrientation = orientation
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        importSharedPhotos(intent)
    }

    private fun importSharedPhotos(intent: Intent) {
        if (intent.type?.startsWith("image/") != true) return
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        diary.receiveSharedPhotos((uris + intent.photoUris()).filter { it.scheme == "content" })
    }
}

private fun Intent.photoUris(): List<Uri> = buildList {
    data?.let(::add)
    val clip = clipData ?: return@buildList
    for (index in 0 until clip.itemCount) clip.getItemAt(index).uri?.let(::add)
}

private val dateFormat = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss", Locale.TAIWAN)

internal fun timestamp(epochMillis: Long, offsetSeconds: Int): String =
    Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.ofTotalSeconds(offsetSeconds)).format(dateFormat)

@Composable
private fun DiaryScreen(model: DiaryModel, setOrientation: (Int) -> Unit) {
    val context = LocalContext.current
    val history by model.history.collectAsStateWithLifecycle()
    val weightHistory by model.weightHistory.collectAsStateWithLifecycle()
    val sharedPhotos by model.sharedPhotos.collectAsStateWithLifecycle()
    val draft by model.draft.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val batch by model.batch.collectAsStateWithLifecycle()
    val importEdit by model.importEdit.collectAsStateWithLifecycle()
    val backupImport by model.backupImport.collectAsStateWithLifecycle()
    val backupNotice by model.backupNotice.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var camera by rememberSaveable { mutableStateOf(false) }
    var trends by rememberSaveable { mutableStateOf(false) }
    var trendLandscape by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var kind by rememberSaveable { mutableStateOf(DiaryKind.Pressure) }
    var pressureFilter by rememberSaveable { mutableStateOf("") }
    var weightFilter by rememberSaveable { mutableStateOf("") }
    var backupMenu by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<TimedReading?>(null) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        model.importPhotos(uris, kind)
    }
    val backupDestination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BackupMimeType)) {
        it?.let(model::exportBackup)
    }
    val backupSource = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(model::previewBackup)
    }
    val showTrends = trends && batch == null && backupImport == null && !camera
    LaunchedEffect(showTrends, trendLandscape) {
        val orientation = when (trendLandscape.takeIf { showTrends }) {
            true -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            false -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            null -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        setOrientation(orientation)
    }
    val closeTrends = {
        trends = false
        trendLandscape = null
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            camera = true
        } else {
            if (kind == DiaryKind.Weight) model.startWeight(OffsetDateTime.now()) else model.start(OffsetDateTime.now())
        }
    }
    val manual = {
        camera = false
        if (kind == DiaryKind.Weight) model.startWeight(OffsetDateTime.now()) else model.start(OffsetDateTime.now())
    }

    LaunchedEffect(error) {
        error?.let {
            snackbar.showSnackbar(it)
            model.clearError()
        }
    }

    LaunchedEffect(backupNotice) {
        backupNotice?.let {
            snackbar.showSnackbar(it)
            model.clearBackupNotice()
        }
    }

    LaunchedEffect(sharedPhotos) {
        if (sharedPhotos.isNotEmpty()) {
            backupMenu = false
            camera = false
            closeTrends()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) }
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets)) {
            val activeBatch = batch
            val activeBackup = backupImport
            if (activeBackup != null) {
                BackupPreviewScreen(activeBackup, busy, model::selectBackupReading, model::restoreBackup, model::closeBackupImport)
            } else if (activeBatch != null) {
                BatchScreen(activeBatch, busy, model)
            } else if (trends) {
                BackHandler(onBack = closeTrends)
                val readings = if (kind == DiaryKind.Weight) {
                    remember(weightHistory) { weightHistory.map { it.trendReading() } }
                } else {
                    remember(history) { history.map { it.trendReading() } }
                }
                TrendScreen(readings, kind, trendLandscape, onClose = closeTrends) { trendLandscape = it }
            } else if (camera) {
                if (kind == DiaryKind.Weight) {
                    CameraScreen(
                        kind, ::recognizeWeightPhoto, WeightRecognition(null),
                        onCancel = { camera = false },
                        onManual = manual,
                        onResult = { takenAt, result ->
                            camera = false
                            model.startWeight(takenAt, result)
                        }
                    )
                } else {
                    CameraScreen(
                        kind, ::recognizePhoto, Readings(null, null, null),
                        onCancel = { camera = false },
                        onManual = manual,
                        onResult = { takenAt, readings ->
                            camera = false
                            model.start(takenAt, readings)
                        }
                    )
                }
            } else {
                val openCamera = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
                        == PackageManager.PERMISSION_GRANTED
                    ) {
                        camera = true
                    } else {
                        permission.launch(Manifest.permission.CAMERA)
                    }
                }
                val openFiles = { files.launch(arrayOf("image/*")) }
                val openTrends = { trends = true }
                val openBackup = { backupMenu = true }
                if (kind == DiaryKind.Weight) {
                    HistoryScreen(
                        kind, { kind = it }, weightHistory, busy, weightFilter, { weightFilter = it },
                        openCamera, manual, openFiles, openTrends, openBackup, model::editWeight, { deleting = it },
                        model::deleteAllWeights,
                        latestReading = { LatestWeight(it) },
                        readingRow = { entry, locked, edit, delete -> WeightRow(entry, locked, edit, delete) }
                    )
                } else {
                    HistoryScreen(
                        kind, { kind = it }, history, busy, pressureFilter, { pressureFilter = it },
                        openCamera, manual, openFiles, openTrends, openBackup, model::edit, { deleting = it },
                        model::deleteAll,
                        latestReading = { LatestReading(it) },
                        readingRow = { entry, locked, edit, delete -> HistoryRow(entry, locked, edit, delete) }
                    )
                }
            }
        }
    }

    if (backupMenu) {
        DiaryDialog(
            onDismissRequest = { backupMenu = false },
            title = { Text("備份與還原") },
            text = {
                Text("備份包含所有血壓、脈搏和體重紀錄。JSON 檔含個人健康資料，可存至私人 Google Drive，或先下載再搬到新手機。")
            },
            confirmButton = {
                Button(onClick = {
                    backupMenu = false
                    backupDestination.launch(backupFileName())
                }) { Text("匯出備份") }
            },
            dismissButton = {
                TextButton(onClick = {
                    backupMenu = false
                    backupSource.launch(arrayOf("*/*"))
                }) { Text("匯入備份") }
            }
        )
    }
    when (val entry = draft) {
        is Draft -> DraftDialog(entry, busy, model::update, model::save, error, importEdit)
        is WeightDraft -> WeightDraftDialog(entry, busy, model::update, model::save, error, importEdit)
        null -> Unit
    }
    if (sharedPhotos.isNotEmpty()) {
        val importAs: (DiaryKind) -> Unit = { target ->
            camera = false
            closeTrends()
            kind = target
            model.dismissSharedPhotos()
            model.importPhotos(sharedPhotos, target)
        }
        DiaryDialog(
            onDismissRequest = model::dismissSharedPhotos,
            title = { Text("匯入哪一種紀錄？") },
            text = { Text("已選擇 ${sharedPhotos.size} 張照片。") },
            confirmButton = {
                TextButton(onClick = { importAs(DiaryKind.Pressure) }) { Text("血壓") }
                TextButton(onClick = { importAs(DiaryKind.Weight) }) { Text("體重") }
            },
            dismissButton = { TextButton(onClick = model::dismissSharedPhotos) { Text("取消") } }
        )
    }

    deleting?.let { entry ->
        DiaryDialog(
            onDismissRequest = { deleting = null },
            title = { Text("刪除這筆紀錄？") },
            text = {
                val time = timestamp(entry.measuredAt, entry.offsetSeconds)
                Text(if (entry is WeightMeasurement) "${formatWeight(entry.tenthsKg)} kg\n$time" else time)
            },
            confirmButton = {
                TextButton(onClick = {
                    when (entry) {
                        is WeightMeasurement -> model.deleteWeight(entry)
                        is Measurement -> model.delete(entry)
                    }
                    deleting = null
                }) {
                    Text("確認刪除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun DraftDialog(
    entry: Draft,
    busy: Boolean,
    onChange: (Draft?) -> Unit,
    onSave: () -> Unit,
    error: String?,
    photoUri: Uri?
) {
    DiaryDialog(
        onDismissRequest = { onChange(null) },
        title = {
            Text(when {
                entry.id != 0L -> "修改紀錄"
                entry.fromPhoto -> "確認辨識結果"
                else -> "新增紀錄"
            })
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (photoUri != null) {
                    PhotoPreview(
                        photoUri,
                        Modifier.fillMaxWidth().height(185.dp).clip(MaterialTheme.shapes.medium)
                            .background(MaterialTheme.colorScheme.surfaceContainer),
                        maxSide = 900
                    )
                }
                Text(timestamp(entry.measuredAt, entry.offsetSeconds), style = MaterialTheme.typography.labelLarge)
                entry.photoNote?.let { Text(it) }
                if (entry.fromPhoto) Text("請核對血壓計；辨識不明的欄位請手動填寫。")
                NumberField("收縮壓（mmHg）", entry.systolic, !busy) { onChange(entry.copy(systolic = it)) }
                NumberField("舒張壓（mmHg）", entry.diastolic, !busy) { onChange(entry.copy(diastolic = it)) }
                NumberField("脈搏（次／分）", entry.pulse, !busy) { onChange(entry.copy(pulse = it)) }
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
private fun NumberField(label: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    TextField(
        value = value,
        onValueChange = { if (it.length <= 3 && it.all { char -> char in '0'..'9' }) onChange(it) },
        label = { Text(label) },
        enabled = enabled,
        colors = diaryFieldColors(),
        shape = MaterialTheme.shapes.medium,
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
    )
}
