package com.bloodpressure.diary

import android.content.Context
import android.net.Uri
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.abs

@Entity(tableName = "weights", indices = [Index("measuredAt"), Index("backupId", unique = true)])
internal data class WeightMeasurement(
    @PrimaryKey(autoGenerate = true) override val id: Long = 0,
    val tenthsKg: Int,
    override val measuredAt: Long,
    override val offsetSeconds: Int,
    @ColumnInfo(defaultValue = "''") override val backupId: String = newBackupId()
) : BackupReading {
    val importKey get() = measurementSecond(measuredAt) to tenthsKg
}

@Dao
internal interface WeightDao {
    @Query("SELECT * FROM weights ORDER BY measuredAt DESC, id DESC")
    fun observe(): kotlinx.coroutines.flow.Flow<List<WeightMeasurement>>

    @Query("SELECT * FROM weights")
    suspend fun all(): List<WeightMeasurement>

    @Upsert
    suspend fun save(weight: WeightMeasurement)

    @Insert
    suspend fun insert(weights: List<WeightMeasurement>)

    @Delete
    suspend fun delete(weight: WeightMeasurement)

    @Query("DELETE FROM weights")
    suspend fun deleteAll()
}

private val weightDisplayTime = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val weightFileTime = DateTimeFormatter.ofPattern("uuuuMMdd_HHmmss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val weightFilename = Regex("""\d{8}_\d{6}""")
private val weightValue = Regex("""([0-9]{1,3})(?:[.,]([0-9]))?""")

internal fun parseWeight(text: String): Int? {
    val match = weightValue.matchEntire(text.trim()) ?: return null
    val whole = match.groupValues[1].toInt()
    val fraction = match.groupValues[2].toIntOrNull() ?: 0
    return (whole * 10 + fraction).takeIf { it in 1..9_999 }
}

internal fun formatWeight(tenthsKg: Int): String = "${tenthsKg / 10}.${tenthsKg % 10}"

internal enum class WeightTimeSource(val label: String) {
    Exif("依照片原始拍攝時間"),
    Filename("依檔名"),
    Modified("依檔案修改時間，請確認"),
    Manual("請填寫量測時間")
}

internal data class WeightPhotoTime(val value: OffsetDateTime?, val source: WeightTimeSource)

internal fun resolveWeightPhotoTime(
    name: String,
    modifiedMillis: Long?,
    original: String?,
    originalOffset: String?,
    zone: ZoneId
): WeightPhotoTime {
    val exif = resolvePhotoTime(null, original, originalOffset, zone)
        ?: resolvePhotoTime(null, original, null, zone)
    exif?.let {
        return WeightPhotoTime(it.value, WeightTimeSource.Exif)
    }
    val base = name.substringBeforeLast('.')
    if (weightFilename.matches(base)) {
        val named = runCatching { LocalDateTime.parse(base, weightFileTime) }.getOrNull()
        if (named != null) return WeightPhotoTime(named.atZone(zone).toOffsetDateTime(), WeightTimeSource.Filename)
    }
    val modified = resolvePhotoTime(modifiedMillis, null, null, zone)
    if (modified != null) return WeightPhotoTime(modified.value, WeightTimeSource.Modified)
    return WeightPhotoTime(null, WeightTimeSource.Manual)
}

internal fun readWeightPhotoTime(context: Context, uri: Uri, name: String): WeightPhotoTime {
    requireSupportedPhoto(context, uri, name)
    val exif = readPhotoExif(context, uri)
    return resolveWeightPhotoTime(name, photoModifiedTime(context, uri), exif?.first, exif?.second, ZoneId.systemDefault())
}

internal data class WeightDraft(
    val id: Long,
    val value: String,
    val time: String,
    val zone: ZoneId,
    val fromPhoto: Boolean,
    val source: WeightTimeSource? = null,
    val photoProblem: String? = null,
    val region: WeightRegion? = null,
    val needsUnit: Int? = null,
    val backupId: String = newBackupId(),
    val originalTime: OffsetDateTime? = null
) : DiaryDraft {
    override val timeLabel get() = time.ifBlank { "待補填量測時間" }
    override val displayValues get() = parseWeight(value)?.let { "${formatWeight(it)} kg" }
        ?: needsUnit?.let { "${formatWeight(it)}（待確認單位）" } ?: "待補填體重"
    override val isValid get() = toMeasurement() != null

    val parsedTime: OffsetDateTime? = runCatching {
        val local = LocalDateTime.parse(time.trim(), weightDisplayTime)
        require(local.year in 1..9999)
        val offset = zone.rules.getValidOffsets(local).firstOrNull() ?: error("Invalid local time")
        originalTime?.takeIf { it.withNano(0) == local.atOffset(offset) } ?: local.atOffset(offset)
    }.getOrNull()

    fun toMeasurement(): WeightMeasurement? {
        val weight = parseWeight(value) ?: return null
        val instant = parsedTime ?: return null
        return WeightMeasurement(id, weight, instant.toInstant().toEpochMilli(), instant.offset.totalSeconds, backupId)
    }

    companion object {
        fun create(
            at: OffsetDateTime?,
            weight: Int? = null,
            fromPhoto: Boolean = false,
            source: WeightTimeSource? = null,
            problem: String? = null,
            id: Long = 0,
            region: WeightRegion? = null,
            needsUnit: Int? = null
        ) = WeightDraft(
            id, weight?.let(::formatWeight).orEmpty(),
            at?.format(weightDisplayTime).orEmpty(),
            at?.offset ?: ZoneId.systemDefault(), fromPhoto, source, problem, region, needsUnit
        )

        fun edit(entry: WeightMeasurement): WeightDraft = with(entry) {
            val at = OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(measuredAt),
                ZoneOffset.ofTotalSeconds(offsetSeconds))
            create(at, tenthsKg, id = id).copy(backupId = backupId, originalTime = at)
        }
    }
}

internal fun needsWeightReview(first: WeightMeasurement, second: WeightMeasurement): Boolean {
    val seconds = abs(measurementSecond(first.measuredAt) - measurementSecond(second.measuredAt))
    return seconds == 0L || (seconds <= 30 && first.tenthsKg == second.tenthsKg)
}
