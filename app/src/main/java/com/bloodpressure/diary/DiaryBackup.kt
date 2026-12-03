package com.bloodpressure.diary

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.IOException
import java.io.Reader
import java.io.Writer
import java.time.Instant
import java.util.UUID

internal sealed interface BackupReading : TimedReading {
    val backupId: String
}

internal fun newBackupId(): String = UUID.randomUUID().toString()

internal data class DiaryBackup(val createdAt: Instant, val readings: List<BackupReading>)

internal data class BackupDuplicateCandidate(val reading: BackupReading, val match: BackupReading)

internal data class BackupConflict(val incoming: BackupReading, val existing: BackupReading?)

internal data class BackupImportPlan(
    val createdAt: Instant,
    val additions: List<BackupReading>,
    val duplicates: Int,
    val suspected: List<BackupDuplicateCandidate>,
    val conflicts: List<BackupConflict>
) {
    fun additionsWith(selected: Set<String>): List<BackupReading> =
        additions + suspected.mapNotNull { it.reading.takeIf { reading -> reading.backupId in selected } }
}

private data class ReadingFingerprint(val second: Long, val values: List<Int>)

private fun BackupReading.fingerprint() = ReadingFingerprint(
    measurementSecond(measuredAt),
    when (this) {
        is Measurement -> listOf(systolic, diastolic, pulse)
        is WeightMeasurement -> listOf(tenthsKg)
    }
)

private fun BackupReading.portable(): BackupReading = when (this) {
    is Measurement -> copy(id = 0)
    is WeightMeasurement -> copy(id = 0)
}

internal fun planBackupImport(backup: DiaryBackup, existing: List<BackupReading>): BackupImportPlan {
    val local = existing.map { it.portable() }
    val localById = local.associateBy { it.backupId }
    val matches = local.associateByTo(mutableMapOf()) { it.fingerprint() }
    val additions = mutableListOf<BackupReading>()
    val suspected = mutableListOf<BackupDuplicateCandidate>()
    val conflicts = mutableListOf<BackupConflict>()
    var duplicates = 0

    for ((id, entries) in backup.readings.groupBy { it.backupId }) {
        val versions = entries.map { it.portable() }.distinct()
        duplicates += entries.size - versions.size
        val current = localById[id]
        for (reading in versions) {
            when {
                current == reading -> duplicates++
                current != null || versions.size > 1 -> conflicts += BackupConflict(reading, current)
                else -> {
                    val fingerprint = reading.fingerprint()
                    val match = matches[fingerprint]
                    if (match == null) {
                        additions += reading
                        matches[fingerprint] = reading
                    } else {
                        suspected += BackupDuplicateCandidate(reading, match)
                    }
                }
            }
        }
    }
    return BackupImportPlan(backup.createdAt, additions, duplicates, suspected, conflicts)
}

private const val BackupFormat = "blood-pressure-diary"
private const val BackupVersion = 1
internal const val BackupMimeType = "application/json"

internal class UnsupportedBackupVersion : IOException()

internal fun writeDiaryBackup(backup: DiaryBackup, output: Writer) {
    val json = JsonWriter(output)
    json.setIndent("  ")
    json.beginObject()
    json.name("format").value(BackupFormat)
    json.name("version").value(BackupVersion.toLong())
    json.name("createdAt").value(backup.createdAt.toString())
    json.name("readings").beginArray()
    for (reading in backup.readings) {
        json.beginObject()
        json.name("type").value(if (reading is Measurement) "pressure" else "weight")
        json.name("id").value(reading.backupId)
        json.name("measuredAt").value(reading.measuredAt)
        json.name("offsetSeconds").value(reading.offsetSeconds.toLong())
        when (reading) {
            is Measurement -> {
                json.name("systolic").value(reading.systolic.toLong())
                json.name("diastolic").value(reading.diastolic.toLong())
                json.name("pulse").value(reading.pulse.toLong())
            }
            is WeightMeasurement -> json.name("tenthsKg").value(reading.tenthsKg.toLong())
        }
        json.endObject()
    }
    json.endArray()
    json.endObject()
    json.flush()
}

internal fun readDiaryBackup(input: Reader): DiaryBackup {
    val json = JsonReader(input).apply { strictness = Strictness.STRICT }
    var format: String? = null
    var version: Int? = null
    var createdAt: Instant? = null
    var readings: List<BackupReading>? = null
    json.readFields { field ->
        when (field) {
            "format" -> {
                format = json.readText()
                if (format == BackupFormat && version != null && version != BackupVersion) {
                    throw UnsupportedBackupVersion()
                }
            }
            "version" -> {
                version = json.readInteger()
                if (format == BackupFormat && version != BackupVersion) throw UnsupportedBackupVersion()
            }
            "createdAt" -> createdAt = Instant.parse(json.readText()).also { it.toEpochMilli() }
            "readings" -> {
                json.beginArray()
                readings = buildList { while (json.hasNext()) add(json.readReading()) }
                json.endArray()
            }
            else -> json.skipValue()
        }
    }
    require(json.peek() == JsonToken.END_DOCUMENT)
    require(format == BackupFormat && version != null)
    if (version != BackupVersion) throw UnsupportedBackupVersion()
    return DiaryBackup(requireNotNull(createdAt), requireNotNull(readings))
}

private fun JsonReader.readReading(): BackupReading {
    var type: String? = null
    var id: String? = null
    var time: Long? = null
    var offset: Int? = null
    var systolic: Int? = null
    var diastolic: Int? = null
    var pulse: Int? = null
    var tenthsKg: Int? = null
    readFields { field ->
        when (field) {
            "type" -> type = readText()
            "id" -> {
                val raw = readText()
                val canonical = UUID.fromString(raw).toString()
                require(canonical.equals(raw, ignoreCase = true))
                id = canonical
            }
            "measuredAt" -> {
                require(peek() == JsonToken.NUMBER)
                time = nextString().toLong()
            }
            "offsetSeconds" -> offset = readInteger().also { require(it in -64_800..64_800) }
            "systolic" -> systolic = readInteger().also { require(it in 1..999) }
            "diastolic" -> diastolic = readInteger().also { require(it in 1..999) }
            "pulse" -> pulse = readInteger().also { require(it in 1..999) }
            "tenthsKg" -> tenthsKg = readInteger().also { require(it in 1..9_999) }
            else -> skipValue()
        }
    }
    val backupId = requireNotNull(id)
    val measuredAt = requireNotNull(time)
    val offsetSeconds = requireNotNull(offset)
    return when (type) {
        "pressure" -> {
            val high = requireNotNull(systolic)
            val low = requireNotNull(diastolic)
            require(high > low && tenthsKg == null)
            Measurement(
                systolic = high, diastolic = low, pulse = requireNotNull(pulse),
                measuredAt = measuredAt, offsetSeconds = offsetSeconds, backupId = backupId
            )
        }
        "weight" -> {
            require(systolic == null && diastolic == null && pulse == null)
            WeightMeasurement(
                tenthsKg = requireNotNull(tenthsKg), measuredAt = measuredAt,
                offsetSeconds = offsetSeconds, backupId = backupId
            )
        }
        else -> throw IllegalArgumentException("未知的量測類型")
    }
}

private inline fun JsonReader.readFields(readField: (String) -> Unit) {
    val seen = hashSetOf<String>()
    beginObject()
    while (hasNext()) {
        val name = nextName()
        require(seen.add(name))
        readField(name)
    }
    endObject()
}

private fun JsonReader.readText(): String {
    require(peek() == JsonToken.STRING)
    return nextString()
}

private fun JsonReader.readInteger(): Int {
    require(peek() == JsonToken.NUMBER)
    return nextString().toInt()
}
