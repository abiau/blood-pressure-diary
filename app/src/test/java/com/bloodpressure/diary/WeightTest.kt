package com.bloodpressure.diary

import java.time.OffsetDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeightTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val measurementTime = OffsetDateTime.parse("2026-08-02T14:56:38+08:00")
    private val copiedTime = OffsetDateTime.parse("2026-09-05T19:32:38+08:00").toInstant().toEpochMilli()

    @Test
    fun usesOriginalPhotoTimeThenFilenameBeforeModifiedTime() {
        val filename = "20260802_145638.heic"
        assertEquals(
            WeightPhotoTime(measurementTime, WeightTimeSource.Filename),
            resolveWeightPhotoTime(filename, copiedTime, null, null, taipei)
        )
        assertEquals(
            WeightPhotoTime(OffsetDateTime.parse("2026-08-02T14:56:39+09:00"), WeightTimeSource.Exif),
            resolveWeightPhotoTime(filename, copiedTime, "2026:08:02 14:56:39", "+09:00", taipei)
        )
    }

    @Test
    fun marksModifiedTimeForReviewAndAllowsManualTimeWhenMissing() {
        val fromFile = resolveWeightPhotoTime("20260230_145638.jpg", copiedTime, null, null, taipei)
        assertEquals(WeightTimeSource.Modified, fromFile.source)
        assertEquals(copiedTime, fromFile.value?.toInstant()?.toEpochMilli())
        val missing = resolveWeightPhotoTime("other.heic", null, "2026:02:30 00:00:00", null, taipei)
        assertEquals(WeightPhotoTime(null, WeightTimeSource.Manual), missing)
    }

    @Test
    fun storesDecimalWeightExactlyAndValidatesEditableTimestamp() {
        assertEquals(638, parseWeight("63.8"))
        assertEquals(638, parseWeight("63,8"))
        assertEquals(630, parseWeight("63"))
        assertNull(parseWeight("63.80"))
        assertNull(parseWeight("0"))
        assertNull(parseWeight("-63"))
        assertEquals("63.0", formatWeight(630))
        val draft = WeightDraft.create(measurementTime, 638)
        val reading = requireNotNull(draft.toMeasurement())
        assertEquals(638, reading.tenthsKg)
        assertEquals(measurementTime.toInstant().toEpochMilli(), reading.measuredAt)
        assertEquals(28_800, reading.offsetSeconds)
        assertNull(draft.copy(time = "2026/08/33 14:56:38").toMeasurement())
        assertEquals(draft.copy(time = "2026/08/03 14:56:38").parsedTime, measurementTime.plusDays(1))
    }

    @Test
    fun flagsCloseCapturesWithoutDiscardingDifferentSecondsOrValues() {
        val weight = WeightMeasurement(tenthsKg = 651, measuredAt = 1_000, offsetSeconds = 28_800)
        val other = weight.copy(measuredAt = 2_000)
        assertTrue(needsWeightReview(weight, other))
        assertTrue(needsWeightReview(weight, weight.copy(tenthsKg = 650)))
        assertFalse(needsWeightReview(weight, other.copy(tenthsKg = 650)))
        assertFalse(needsWeightReview(weight, other.copy(measuredAt = 32_000)))
        assertFalse(weight.importKey == other.importKey)
        assertEquals(weight.importKey, weight.copy(measuredAt = 1_999).importKey)
    }

    @Test
    fun recognizesKgBesideTheDecimalAndKeepsAmbiguousReadsOutOfReadyResults() {
        val digits = OcrToken("63.8", 30, 15, 100, 57)
        val kg = OcrToken("kg", 104, 35, 118, 52)
        val weight = parseWeightOcr(listOf(digits, kg))
        assertEquals(WeightOcr(638, kilograms = true), weight)
        assertEquals(638, resolveWeightRecognition(WeightSegments(638, null), weight).tenthsKg)
        val missingUnit = resolveWeightRecognition(WeightSegments(638, null), parseWeightOcr(listOf(digits)))
        assertNull(missingUnit.tenthsKg)
        assertEquals(638, missingUnit.needsUnit)
        val pounds = parseWeightOcr(listOf(digits, kg.copy(text = "lb")))
        assertTrue(pounds.otherUnit)
        assertNull(resolveWeightRecognition(WeightSegments(638, null), pounds).needsUnit)
        assertNull(resolveWeightRecognition(WeightSegments(639, null), weight).tenthsKg)
        assertNull(resolveWeightRecognition(WeightSegments(null, null, conflicting = true), weight).tenthsKg)
        assertNull(parseWeightOcr(listOf(digits.copy(text = "638kg"))).reading)
    }
}
