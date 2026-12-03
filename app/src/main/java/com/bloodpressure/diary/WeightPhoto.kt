package com.bloodpressure.diary

import android.graphics.Bitmap
import android.graphics.Matrix
import com.google.mlkit.vision.common.InputImage
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import kotlin.math.roundToInt

internal const val WeightPhotoMaxSide = 2200

internal data class WeightRegion(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    fun crop(bitmap: Bitmap): Bitmap {
        val x = (left * bitmap.width).roundToInt().coerceIn(0, bitmap.width - 1)
        val y = (top * bitmap.height).roundToInt().coerceIn(0, bitmap.height - 1)
        val rightPixel = (right * bitmap.width).roundToInt().coerceIn(x + 1, bitmap.width)
        val bottomPixel = (bottom * bitmap.height).roundToInt().coerceIn(y + 1, bitmap.height)
        return Bitmap.createBitmap(bitmap, x, y, rightPixel - x, bottomPixel - y)
    }

    companion object {
        val Center = WeightRegion(0.24, 0.24, 0.76, 0.80)
    }
}

internal data class WeightRecognition(
    val tenthsKg: Int?,
    val region: WeightRegion? = null,
    val needsUnit: Int? = null,
    val problem: String? = null
)

internal suspend fun recognizeWeightPhoto(image: InputImage): WeightRecognition {
    val source = image.bitmapInternal ?: return WeightRecognition(null)
    val scale = minOf(1f, WeightPhotoMaxSide.toFloat() / maxOf(source.width, source.height))
    val upright = if (image.rotationDegrees == 0 && scale == 1f) source else Bitmap.createBitmap(
        source, 0, 0, source.width, source.height,
        Matrix().apply {
            setScale(scale, scale)
            postRotate(image.rotationDegrees.toFloat())
        }, true
    )
    try {
        val segments = withContext(Dispatchers.Default) {
            if (openCvAvailable) readWeightBitmap(upright) else WeightSegments(null, null)
        }
        val crop = (segments.region ?: WeightRegion.Center).crop(upright)
        val textScale = (480f / crop.width).coerceIn(0.35f, 4f)
        val resized = Bitmap.createScaledBitmap(crop, (crop.width * textScale).roundToInt().coerceAtLeast(1),
            (crop.height * textScale).roundToInt().coerceAtLeast(1), true)
        val ocr = try {
            parseWeightOcr(recognizeText(InputImage.fromBitmap(resized, 0)))
        } finally {
            if (resized !== crop) resized.recycle()
            if (crop !== upright) crop.recycle()
        }
        return resolveWeightRecognition(segments, ocr)
    } finally {
        if (upright !== source) upright.recycle()
    }
}

private fun readWeightBitmap(bitmap: Bitmap): WeightSegments {
    val rgba = Mat()
    val rgb = Mat()
    return try {
        Utils.bitmapToMat(bitmap, rgba)
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        readWeightSegments(rgb)
    } catch (_: Exception) {
        WeightSegments(null, null)
    } finally {
        rgba.release()
        rgb.release()
    }
}

internal data class WeightOcr(
    val reading: Int? = null,
    val kilograms: Boolean = false,
    val otherUnit: Boolean = false,
    val conflicting: Boolean = false
)

private val weightOcrText = Regex("""([1-9][0-9]{0,2}[.,][0-9])(kg|kgs|公斤|lb|lbs|st)?""")
private val foreignUnit = Regex("""(?:^|[0-9.])(?:lbs?|st|磅)$""")

internal fun parseWeightOcr(tokens: List<OcrToken>): WeightOcr {
    val normalized = tokens.map {
        it.copy(text = it.text.lowercase(Locale.ROOT).replace(" ", "").replace('．', '.').replace("㎏", "kg"))
    }
    val options = mutableSetOf<Pair<Int, String>>()
    for ((index, token) in normalized.withIndex()) {
        val text = token.text
        val height = token.bottom - token.top
        fun add(value: String, neighborUnit: String = "") {
            val match = weightOcrText.matchEntire(value) ?: return
            val number = parseWeight(match.groupValues[1]) ?: return
            options += number to match.groupValues[2].ifEmpty { neighborUnit }
        }
        val next = normalized.withIndex().filter { (i, other) ->
            i != index && other.left >= token.right - height * 0.15 &&
                other.left <= token.right + height * 0.45 &&
                other.top < token.bottom + height * 0.12 && other.bottom > token.top + height * 0.35
        }.minByOrNull { it.value.left }
        val nextText = next?.value?.text.orEmpty()
        val units = setOf("kg", "kgs", "公斤", "lb", "lbs", "st")
        add(text, nextText.takeIf { it in units }.orEmpty())
        if (next != null && nextText !in units) {
            val trailing = normalized.filter {
                it.left in next.value.right..(next.value.right + (height * 0.4).roundToInt()) &&
                    it.top < token.bottom && it.bottom > token.top && (it.text in units || it.text.matches(Regex("[0-9]")))
            }.minByOrNull(OcrToken::left)?.text.orEmpty()
            add(text + nextText + trailing)
            add(text + nextText)
        }
    }
    val numbers = options.mapTo(mutableSetOf()) { it.first }
    val hasOtherUnit = normalized.any { foreignUnit.containsMatchIn(it.text) } ||
        options.any { it.second in setOf("lb", "lbs", "st") }
    return WeightOcr(
        reading = numbers.singleOrNull(),
        kilograms = options.any { it.second in setOf("kg", "kgs", "公斤") },
        otherUnit = hasOtherUnit,
        conflicting = numbers.size > 1
    )
}

internal fun resolveWeightRecognition(segments: WeightSegments, ocr: WeightOcr): WeightRecognition {
    val region = segments.region
    if (ocr.otherUnit) return WeightRecognition(null, region, problem = "照片可能使用其他單位，請換算成 kg 後填寫。")
    val detected = segments.tenthsKg
    val read = ocr.reading
    if (segments.conflicting || ocr.conflicting || (detected != null && read != null && detected != read)) {
        return WeightRecognition(null, region, problem = "辨識結果不一致，請對照照片填寫。")
    }
    if (ocr.kilograms && read != null) return WeightRecognition(read, region)
    return WeightRecognition(null, region, needsUnit = detected)
}
