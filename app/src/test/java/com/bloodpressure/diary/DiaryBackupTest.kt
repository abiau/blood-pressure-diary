package com.bloodpressure.diary

import java.io.StringReader
import java.io.StringWriter
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DiaryBackupTest {
    private val createdAt = Instant.parse("2026-08-03T01:02:03Z")
    private val pressure = Measurement(
        id = 3, systolic = 120, diastolic = 75, pulse = 62,
        measuredAt = 1_956L, offsetSeconds = 28_800
    )
    private val weight = WeightMeasurement(
        id = 5, tenthsKg = 638, measuredAt = 1_956L, offsetSeconds = -14_400
    )

    @Test
    fun exportedBackupRestoresBothTypesAndReimportAddsNothing() {
        val decoded = readDiaryBackup(StringReader(encode(pressure, weight)))
        assertEquals(DiaryBackup(createdAt, listOf(pressure.copy(id = 0), weight.copy(id = 0))), decoded)
        val first = planBackupImport(decoded, emptyList())
        assertEquals(2, first.additions.size)
        assertTrue(first.suspected.isEmpty())

        val second = planBackupImport(decoded, listOf(pressure.copy(id = 10), weight.copy(id = 11)))
        assertTrue(second.additions.isEmpty())
        assertEquals(2, second.duplicates)
        assertTrue(second.conflicts.isEmpty())
    }

    @Test
    fun conflictingVersionsNeverOverwriteAnExistingRecord() {
        val changed = pressure.copy(pulse = 75, measuredAt = 3_000L)
        val backup = DiaryBackup(createdAt, listOf(pressure, changed, changed))
        val populated = planBackupImport(backup, listOf(pressure))
        assertEquals(2, populated.duplicates)
        assertEquals(listOf(BackupConflict(changed.copy(id = 0), pressure.copy(id = 0))), populated.conflicts)
        assertTrue(populated.additions.isEmpty())

        val empty = planBackupImport(backup, emptyList())
        assertEquals(2, empty.conflicts.size)
        assertEquals(1, empty.duplicates)
        assertTrue(empty.additions.isEmpty())
    }

    @Test
    fun similarReadingsNeedExplicitSelectionEvenWithinOneFile() {
        val sameSecond = weight.copy(backupId = newBackupId(), measuredAt = 1_999L)
        val otherValue = weight.copy(backupId = newBackupId(), tenthsKg = 640)
        val backup = DiaryBackup(createdAt, listOf(weight, sameSecond, otherValue, pressure))

        val plan = planBackupImport(backup, emptyList())
        assertEquals(listOf(weight.copy(id = 0), otherValue.copy(id = 0), pressure.copy(id = 0)), plan.additions)
        assertEquals(
            listOf(BackupDuplicateCandidate(sameSecond.copy(id = 0), weight.copy(id = 0))), plan.suspected
        )
        assertEquals(3, plan.additionsWith(emptySet()).size)
        assertEquals(4, plan.additionsWith(setOf(sameSecond.backupId)).size)

        val second = planBackupImport(backup, listOf(weight, sameSecond, otherValue, pressure))
        assertTrue(second.additions.isEmpty())
        assertEquals(4, second.duplicates)
    }

    @Test
    fun editingWeightPreservesBackupIdentityAndOriginalTimePrecision() {
        val changedValue = requireNotNull(WeightDraft.edit(weight).copy(value = "62.9").toMeasurement())
        assertEquals(weight.copy(tenthsKg = 629), changedValue)
        val changedTime = requireNotNull(WeightDraft.edit(weight).copy(time = "2026/08/03 01:02:03").toMeasurement())
        assertEquals(weight.backupId, changedTime.backupId)
        assertEquals(weight.offsetSeconds, changedTime.offsetSeconds)
    }

    @Test
    fun invalidBackupCannotBeParsedAsAValidBackup() {
        val json = encode(pressure, weight)
        for (invalid in listOf(
            json.dropLast(1),
            json + "{}",
            json.replace("\"tenthsKg\": 638", "\"tenthsKg\": \"638\""),
            json.replace("\"offsetSeconds\": 28800", "\"offsetSeconds\": 90000"),
            json.replace("\"pulse\": 62", "\"pulse\": 62, \"pulse\": 63"),
            json.replace(pressure.backupId, "1-1-1-1-1")
        )) {
            assertThrows(Exception::class.java) { readDiaryBackup(StringReader(invalid)) }
        }
        assertThrows(UnsupportedBackupVersion::class.java) {
            readDiaryBackup(StringReader(json.replace("\"version\": 1", "\"version\": 2")))
        }
    }

    private fun encode(vararg readings: BackupReading): String =
        StringWriter().apply { writeDiaryBackup(DiaryBackup(createdAt, readings.toList()), this) }.toString()
}
