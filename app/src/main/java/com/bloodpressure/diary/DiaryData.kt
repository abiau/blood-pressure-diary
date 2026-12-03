package com.bloodpressure.diary

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.withTransaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class DiaryKind(val label: String, val cameraLabel: String) {
    Pressure("血壓", "拍攝血壓計"),
    Weight("體重", "拍攝體重計")
}

internal interface TimedReading {
    val id: Long
    val measuredAt: Long
    val offsetSeconds: Int
}

internal sealed interface DiaryDraft {
    val timeLabel: String
    val displayValues: String
    val isValid: Boolean
}

@Entity(tableName = "measurements", indices = [Index("backupId", unique = true)])
internal data class Measurement(
    @PrimaryKey(autoGenerate = true) override val id: Long = 0,
    val systolic: Int,
    val diastolic: Int,
    val pulse: Int,
    override val measuredAt: Long,
    override val offsetSeconds: Int,
    @ColumnInfo(defaultValue = "''") override val backupId: String = newBackupId()
) : BackupReading

@Dao
internal interface MeasurementDao {
    @Query("SELECT * FROM measurements ORDER BY measuredAt DESC, id DESC")
    fun observe(): kotlinx.coroutines.flow.Flow<List<Measurement>>

    @Query("SELECT measuredAt FROM measurements")
    suspend fun measurementTimes(): List<Long>

    @Query("SELECT * FROM measurements")
    suspend fun all(): List<Measurement>

    @Upsert
    suspend fun save(measurement: Measurement)

    @Insert
    suspend fun insert(measurements: List<Measurement>)

    @Delete
    suspend fun delete(measurement: Measurement)

    @Query("DELETE FROM measurements")
    suspend fun deleteAll()
}

@Database(entities = [Measurement::class, WeightMeasurement::class], version = 3)
internal abstract class DiaryDatabase : RoomDatabase() {
    abstract fun measurements(): MeasurementDao
    abstract fun weights(): WeightDao
}

internal val AddWeights = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS weights (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, tenthsKg INTEGER NOT NULL, " +
                "measuredAt INTEGER NOT NULL, offsetSeconds INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_weights_measuredAt ON weights (measuredAt)")
    }
}

internal val AddBackupIds = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for (table in listOf("measurements", "weights")) {
            db.execSQL("ALTER TABLE $table ADD COLUMN backupId TEXT NOT NULL DEFAULT ''")
            db.execSQL(
                """
                UPDATE $table SET backupId = lower(
                    hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-4' ||
                    substr(hex(randomblob(2)), 2) || '-' || substr('89ab', (random() & 3) + 1, 1) ||
                    substr(hex(randomblob(2)), 2) || '-' || hex(randomblob(6))
                )
                """.trimIndent()
            )
            db.execSQL("CREATE UNIQUE INDEX index_${table}_backupId ON $table (backupId)")
        }
    }
}

internal data class Draft(
    val id: Long,
    val systolic: String,
    val diastolic: String,
    val pulse: String,
    val measuredAt: Long,
    val offsetSeconds: Int,
    val fromPhoto: Boolean,
    val photoNote: String? = null,
    val backupId: String = newBackupId()
) : DiaryDraft {
    override val timeLabel get() = timestamp(measuredAt, offsetSeconds)
    override val displayValues get() =
        "${systolic.ifEmpty { "—" }}／${diastolic.ifEmpty { "—" }} mmHg　脈搏 ${pulse.ifEmpty { "—" }}"
    override val isValid get() = toMeasurement() != null

    fun toMeasurement(): Measurement? {
        val sys = systolic.toIntOrNull() ?: return null
        val dia = diastolic.toIntOrNull() ?: return null
        val heartRate = pulse.toIntOrNull() ?: return null
        if (sys !in 1..999 || dia !in 1..999 || heartRate !in 1..999 || sys <= dia) return null
        return Measurement(id, sys, dia, heartRate, measuredAt, offsetSeconds, backupId)
    }
}

internal data class ImportEntry(
    val uri: Uri,
    val name: String,
    val draft: DiaryDraft? = null,
    val problem: String? = null,
    val selected: Boolean = false,
    val reviewed: Boolean = false,
    val similar: Boolean = false
) {
    val ready: Boolean get() {
        val value = draft ?: return false
        if (!value.isValid) return false
        return reviewed || (!similar && (value as? WeightDraft)?.source != WeightTimeSource.Modified)
    }
}

internal data class ImportBatch(
    val kind: DiaryKind,
    val total: Int,
    val entries: List<ImportEntry> = emptyList(),
    val processed: Int = 0,
    val saved: Int = 0,
    val duplicates: Int = 0
)

internal data class BackupImport(
    val file: DiaryBackup,
    val plan: BackupImportPlan,
    val selected: Set<String> = emptySet()
)

// 部分選檔來源提供毫秒，EXIF 一般只有秒；相同的 UTC 秒視為同一次量測。
internal fun measurementSecond(epochMillis: Long): Long = Math.floorDiv(epochMillis, 1000L)

internal class DiaryModel(application: Application) : AndroidViewModel(application) {
    private val database = Room.databaseBuilder(application, DiaryDatabase::class.java, "diary.db")
        .addMigrations(AddWeights, AddBackupIds)
        .build()
    private val dao = database.measurements()
    private val weights = database.weights()
    val weightHistory = weights.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val history = dao.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val currentDraft = MutableStateFlow<DiaryDraft?>(null)
    val draft = currentDraft.asStateFlow()
    private val writing = MutableStateFlow(false)
    val busy = writing.asStateFlow()
    private val currentBatch = MutableStateFlow<ImportBatch?>(null)
    val batch = currentBatch.asStateFlow()
    private val currentImportEdit = MutableStateFlow<Uri?>(null)
    val importEdit = currentImportEdit.asStateFlow()
    private val currentBackupImport = MutableStateFlow<BackupImport?>(null)
    val backupImport = currentBackupImport.asStateFlow()
    private var importJob: Job? = null
    private var weightImportHistory = emptyList<WeightMeasurement>()
    private val pendingShare = MutableStateFlow<List<Uri>>(emptyList())
    val sharedPhotos = pendingShare.asStateFlow()
    private val message = MutableStateFlow<String?>(null)
    val error = message.asStateFlow()
    private val currentBackupNotice = MutableStateFlow<String?>(null)
    val backupNotice = currentBackupNotice.asStateFlow()

    fun clearBackupNotice() {
        currentBackupNotice.value = null
    }

    fun start(whenMeasured: OffsetDateTime, readings: Readings? = null) {
        currentDraft.value = newDraft(whenMeasured, readings)
    }

    private fun newDraft(whenMeasured: OffsetDateTime, readings: Readings?, photoNote: String? = null) =
        Draft(
            0, readings?.systolic?.toString().orEmpty(), readings?.diastolic?.toString().orEmpty(),
            readings?.pulse?.toString().orEmpty(), whenMeasured.toInstant().toEpochMilli(),
            whenMeasured.offset.totalSeconds, readings != null, photoNote
        )

    fun startWeight(whenMeasured: OffsetDateTime, result: WeightRecognition? = null) {
        currentDraft.value = WeightDraft.create(
            whenMeasured, result?.tenthsKg, fromPhoto = result != null,
            problem = result?.problem, needsUnit = result?.needsUnit
        )
    }

    fun editWeight(entry: WeightMeasurement) {
        currentDraft.value = WeightDraft.edit(entry)
    }

    fun receiveSharedPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (importUnavailable()) return
        pendingShare.value = uris.distinct()
    }

    fun dismissSharedPhotos() {
        pendingShare.value = emptyList()
    }

    private fun importUnavailable(): Boolean {
        if (currentBatch.value == null && !writing.value && currentDraft.value == null &&
            currentBackupImport.value == null
        ) return false
        message.value = "請先完成目前的編輯或匯入，再選擇其他照片。"
        return true
    }

    fun exportBackup(uri: Uri) = write("無法儲存備份檔，請檢查儲存位置後重試。") {
        val backup = database.withTransaction {
            val readings = allBackupReadings().sortedByDescending { it.measuredAt }
            DiaryBackup(Instant.now(), readings)
        }
        withContext(Dispatchers.IO) {
            val resolver = getApplication<Application>().contentResolver
            checkNotNull(resolver.openOutputStream(uri)).bufferedWriter().use {
                writeDiaryBackup(backup, it)
            }
        }
        currentBackupNotice.value = "已匯出 ${backup.readings.size} 筆量測紀錄。"
    }

    fun previewBackup(uri: Uri) = write("無法讀取備份檔，請確認檔案完整，並重新選擇血壓日記的 JSON 備份。") {
        try {
            currentBackupImport.value = withContext(Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                val file = checkNotNull(resolver.openInputStream(uri)).bufferedReader().use(::readDiaryBackup)
                val existing = database.withTransaction { allBackupReadings() }
                BackupImport(file, planBackupImport(file, existing))
            }
        } catch (_: UnsupportedBackupVersion) {
            message.value = "這份備份的格式版本目前無法讀取，請確認 App 版本。"
        }
    }

    fun closeBackupImport() {
        if (!writing.value) currentBackupImport.value = null
    }

    fun selectBackupReading(backupId: String, selected: Boolean) {
        val preview = currentBackupImport.value ?: return
        if (writing.value) return
        val updated = if (selected) preview.selected + backupId else preview.selected - backupId
        currentBackupImport.value = preview.copy(selected = updated)
    }

    fun restoreBackup() {
        val preview = currentBackupImport.value ?: return
        val selected = preview.selected
        write("匯入備份失敗，請再試一次。") {
            val latest = database.withTransaction {
                val plan = planBackupImport(preview.file, allBackupReadings())
                if (plan == preview.plan) {
                    val additions = plan.additionsWith(selected)
                    val pressureReadings = additions.filterIsInstance<Measurement>()
                    val weightReadings = additions.filterIsInstance<WeightMeasurement>()
                    if (pressureReadings.isNotEmpty()) dao.insert(pressureReadings)
                    if (weightReadings.isNotEmpty()) weights.insert(weightReadings)
                }
                plan
            }
            if (latest != preview.plan) {
                currentBackupImport.value = BackupImport(preview.file, latest)
                currentBackupNotice.value = "手機上的資料已有變更，請重新核對匯入預覽。"
            } else {
                val added = latest.additionsWith(selected).size
                val skipped = latest.suspected.size + latest.additions.size - added
                currentBackupImport.value = null
                currentBackupNotice.value =
                    "已新增 $added 筆，跳過重複 ${latest.duplicates} 筆、疑似重複 $skipped 筆、衝突 ${latest.conflicts.size} 筆。"
            }
        }
    }

    private suspend fun allBackupReadings(): List<BackupReading> = dao.all() + weights.all()

    fun importPhotos(uris: List<Uri>, kind: DiaryKind) {
        if (uris.isEmpty() || importUnavailable()) return
        val selected = uris.distinct()
        currentBatch.value = ImportBatch(kind, selected.size)
        importJob = viewModelScope.launch {
            val knownTimes = try {
                if (kind == DiaryKind.Weight) {
                    weightImportHistory = weights.all()
                    hashSetOf<Long>()
                } else {
                    dao.measurementTimes().mapTo(hashSetOf(), ::measurementSecond)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentBatch.value = null
                message.value = "無法檢查歷史紀錄，請重新選擇照片。"
                return@launch
            }
            // 每次解碼一張，批次中只保留辨識結果與原檔 URI。
            for ((index, uri) in selected.withIndex()) {
                val entry = importEntry(uri, index + 1, kind, knownTimes)
                ensureActive()
                val active = currentBatch.value ?: return@launch
                currentBatch.value = if (entry == null) {
                    active.copy(processed = index + 1, duplicates = active.duplicates + 1)
                } else {
                    active.copy(entries = active.entries + entry, processed = index + 1)
                }
            }
            if (kind == DiaryKind.Weight) {
                val active = currentBatch.value ?: return@launch
                currentBatch.value = active.copy(entries = flagSimilarWeights(active.entries))
            }
        }
    }

    private suspend fun importEntry(
        uri: Uri, number: Int, kind: DiaryKind, knownTimes: MutableSet<Long>
    ): ImportEntry? {
        val app = getApplication<Application>()
        val name = withContext(Dispatchers.IO) { photoName(app, uri) } ?: "照片 $number"
        return try {
            if (kind == DiaryKind.Weight) {
                val time = withContext(Dispatchers.IO) { readWeightPhotoTime(app, uri, name) }
                val image = withContext(Dispatchers.IO) { readPhotoImage(app, uri, maxSide = WeightPhotoMaxSide) }
                val result = try {
                    image?.let { recognizeWeightPhoto(it) }
                } finally {
                    image?.bitmapInternal?.recycle()
                }
                val draft = WeightDraft.create(
                    time.value, result?.tenthsKg, fromPhoto = true, source = time.source,
                    problem = if (image == null) "無法讀取影像，請手動填寫。" else result?.problem,
                    region = result?.region, needsUnit = result?.needsUnit
                )
                ImportEntry(uri, name, draft)
            } else {
                val time = withContext(Dispatchers.IO) { readPhotoTime(app, uri, name) }
                val second = measurementSecond(time.value.toInstant().toEpochMilli())
                if (second in knownTimes) return null
                val source = if (time.fromFile) "依檔案修改時間" else "依照片原始拍攝時間"
                val image = withContext(Dispatchers.IO) { readPhotoImage(app, uri) }
                val draft = if (image != null) {
                    val readings = try {
                        recognizePhoto(image)
                    } finally {
                        image.bitmapInternal?.recycle()
                    }
                    newDraft(time.value, readings, source)
                } else {
                    newDraft(time.value, Readings(null, null, null), "$source。無法讀取影像，請手動填寫。")
                }
                knownTimes.add(second)
                ImportEntry(uri, name, draft)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ImportEntry(uri, name, problem = if (error is PhotoImportException) error.message else "無法讀取圖檔。")
        }
    }

    fun editImport(entry: ImportEntry) {
        currentImportEdit.value = entry.uri
        currentDraft.value = entry.draft
    }

    fun selectImport(uri: Uri, selected: Boolean) = changeImport(uri) {
        it.copy(selected = selected && it.ready)
    }

    fun selectCompleteImports(selected: Boolean) {
        val active = currentBatch.value ?: return
        if (writing.value) return
        currentBatch.value = active.copy(entries = active.entries.map {
            it.copy(selected = selected && it.ready)
        })
    }

    fun confirmWeightUnits() {
        val active = currentBatch.value ?: return
        if (writing.value || active.kind != DiaryKind.Weight || active.processed != active.total) return
        val entries = active.entries.map { entry ->
            val draft = entry.draft as? WeightDraft
            val candidate = draft?.needsUnit
            if (draft != null && candidate != null && draft.value.isBlank()) {
                entry.copy(draft = draft.copy(value = formatWeight(candidate), needsUnit = null))
            } else entry
        }
        currentBatch.value = active.copy(entries = flagSimilarWeights(entries))
    }

    private fun flagSimilarWeights(entries: List<ImportEntry>): List<ImportEntry> {
        val weightEntries = entries.mapNotNull { entry ->
            (entry.draft as? WeightDraft)?.toMeasurement()?.let { entry.uri to it }
        }.toMap()
        return entries.sortedByDescending {
            (it.draft as? WeightDraft)?.parsedTime?.toEpochSecond()
        }.map { entry ->
            val weight = weightEntries[entry.uri]
            val similar = weight != null && (
                weightImportHistory.any { needsWeightReview(weight, it) } ||
                    weightEntries.any { (uri, other) -> uri != entry.uri && needsWeightReview(weight, other) }
                )
            val updated = entry.copy(similar = similar)
            updated.copy(selected = updated.selected && updated.ready)
        }
    }

    fun saveImports() {
        val active = currentBatch.value ?: return
        if (active.processed != active.total) return
        val selected = active.entries.filter { it.selected && it.ready }
        if (selected.isEmpty()) return
        write("批次儲存失敗，請再試一次。") {
            val added = if (active.kind == DiaryKind.Weight) {
                val readings = selected.mapNotNull { (it.draft as? WeightDraft)?.toMeasurement() }
                val (new, history) = database.withTransaction {
                    val history = weights.all()
                    val keys = history.mapTo(hashSetOf()) { it.importKey }
                    val new = readings.filter { keys.add(it.importKey) }
                    if (new.isNotEmpty()) weights.insert(new)
                    new to history
                }
                weightImportHistory = history + new
                new.size
            } else {
                val readings = selected.mapNotNull { (it.draft as? Draft)?.toMeasurement() }
                database.withTransaction {
                    val knownTimes = dao.measurementTimes().mapTo(hashSetOf(), ::measurementSecond)
                    val new = readings.filter { knownTimes.add(measurementSecond(it.measuredAt)) }
                    if (new.isNotEmpty()) dao.insert(new)
                    new.size
                }
            }
            val remaining = active.entries.filterNot { it in selected }
            currentBatch.value = active.copy(
                entries = if (active.kind == DiaryKind.Weight) flagSimilarWeights(remaining) else remaining,
                saved = active.saved + added,
                duplicates = active.duplicates + selected.size - added
            )
        }
    }

    fun closeBatch() {
        if (writing.value) return
        importJob?.cancel()
        currentBatch.value = null
        weightImportHistory = emptyList()
        currentImportEdit.value = null
        currentDraft.value = null
    }

    private fun changeImport(uri: Uri, change: (ImportEntry) -> ImportEntry) {
        val active = currentBatch.value ?: return
        if (!writing.value) currentBatch.value = active.copy(
            entries = active.entries.map { if (it.uri == uri) change(it) else it }
        )
    }

    fun edit(measurement: Measurement) {
        currentDraft.value = with(measurement) {
            Draft(
                id, systolic.toString(), diastolic.toString(), pulse.toString(),
                measuredAt, offsetSeconds, false, backupId = backupId
            )
        }
    }

    fun update(draft: DiaryDraft?) {
        if (!writing.value) {
            currentDraft.value = draft
            if (draft == null) currentImportEdit.value = null
        }
    }

    fun save() {
        val draft = currentDraft.value ?: return
        if (!draft.isValid) {
            message.value = when (draft) {
                is Draft -> "請填寫三個有效整數（1–999），且收縮壓須大於舒張壓。"
                is WeightDraft -> "請填寫有效體重（小數最多一位）和日期時間。"
            }
            return
        }
        val uri = currentImportEdit.value
        if (uri != null) {
            val reviewedDraft = if (draft is WeightDraft) draft.copy(needsUnit = null) else draft
            changeImport(uri) { it.copy(draft = reviewedDraft, selected = true, reviewed = true) }
            if (draft is WeightDraft) {
                currentBatch.value?.let { currentBatch.value = it.copy(entries = flagSimilarWeights(it.entries)) }
            }
            update(null)
            return
        }
        write("儲存失敗，請再試一次。") {
            when (draft) {
                is Draft -> dao.save(checkNotNull(draft.toMeasurement()))
                is WeightDraft -> weights.save(checkNotNull(draft.toMeasurement()))
            }
            currentDraft.value = null
        }
    }

    fun deleteWeight(entry: WeightMeasurement) = write("刪除失敗，請再試一次。") {
        weights.delete(entry)
    }

    fun deleteAllWeights() = write("無法刪除全部體重紀錄，請再試一次。") {
        weights.deleteAll()
    }

    fun delete(measurement: Measurement) = write("刪除失敗，請再試一次。") {
        dao.delete(measurement)
    }

    fun deleteAll() = write("無法刪除全部紀錄，請再試一次。") {
        dao.deleteAll()
    }

    fun clearError() {
        message.value = null
    }

    private fun write(failureMessage: String, operation: suspend () -> Unit) {
        if (writing.value) return
        writing.value = true
        viewModelScope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message.value = failureMessage
            } finally {
                writing.value = false
            }
        }
    }

    override fun onCleared() {
        database.close()
    }
}
