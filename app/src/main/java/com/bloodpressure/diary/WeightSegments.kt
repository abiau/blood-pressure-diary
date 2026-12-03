package com.bloodpressure.diary

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class WeightSegments(val tenthsKg: Int?, val region: WeightRegion?, val conflicting: Boolean = false)

private data class Glyph(val bounds: Rect, val digit: Int, val confidence: Double) {
    val x get() = bounds.x
    val y get() = bounds.y
    val width get() = bounds.width
    val height get() = bounds.height
    val right get() = x + width

    fun followedBy(other: Glyph): Boolean {
        val gap = other.x - right
        return gap > -height * 0.095 && gap < height * 0.52 &&
            other.height.toDouble() / height in 0.77..1.28 && abs(other.y - y) < height * 0.21
    }
}

private data class WeightCandidate(
    val weight: Int, val bounds: Rect, val confidence: Double, val pass: Int,
    val brightExposure: Double? = null
)

// The scale's digit row occupies a small part of a typical photo. Look for aligned
// glyphs rather than assuming the full outline of the LCD is visible between feet.
internal fun readWeightSegments(rgb: Mat): WeightSegments {
    val working = Mat()
    val scale = minOf(1.0, 1_500.0 / maxOf(rgb.rows(), rgb.cols()))
    val width = (rgb.cols() * scale).roundToInt()
    val height = (rgb.rows() * scale).roundToInt()
    if (minOf(width, height) < 80) return WeightSegments(null, null)
    Imgproc.resize(rgb, working, Size(width.toDouble(), height.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
    val left = (width * 0.19).roundToInt()
    val top = (height * 0.19).roundToInt()
    val photo = working.submat(top, (height * 0.84).roundToInt(), left, (width * 0.83).roundToInt())
    val gray = Mat()
    val blur = Mat()
    val light = Mat()
    val dark = Mat()
    val blue = Mat()
    val binary = Mat()
    val joined = Mat()
    val labels = Mat()
    val stats = Mat()
    val centroids = Mat()
    val kernels = listOf(3, 5).map { Mat.ones(it, it, CvType.CV_8U) }
    try {
        Imgproc.cvtColor(photo, gray, Imgproc.COLOR_RGB2GRAY)
        Imgproc.GaussianBlur(gray, blur, Size(0.0, 0.0), 4.0)
        Core.subtract(gray, blur, light)
        Core.subtract(blur, gray, dark)
        weightBlueMask(photo, blue)
        val bluePixels = BinaryPixels(blue)
        val grayscale = BinaryPixels(gray)
        val passes = listOf(
            Triple(gray, false, (75..235 step 10).toList()),
            Triple(light, false, listOf(5, 10, 16, 22, 30, 40)),
            Triple(gray, true, (26..138 step 6).toList()),
            Triple(dark, false, listOf(3, 6, 9, 13, 19))
        )
        val candidates = mutableListOf<WeightCandidate>()
        var pass = 0
        for ((method, profile) in passes.withIndex()) {
            val (source, invert, thresholds) = profile
            val brightDigits = method < 2
            for (cut in thresholds) {
                pass++
                Imgproc.threshold(source, binary, cut.toDouble(), 1.0,
                    if (invert) Imgproc.THRESH_BINARY_INV else Imgproc.THRESH_BINARY)
                val pixels = BinaryPixels(binary)
                for (kernel in kernels) {
                    Imgproc.morphologyEx(binary, joined, Imgproc.MORPH_CLOSE, kernel)
                    Imgproc.connectedComponentsWithStats(joined, labels, stats, centroids, 8, CvType.CV_32S)
                    val boxes = IntArray(stats.rows() * stats.cols())
                    stats.get(0, 0, boxes)
                    val glyphs = (1 until stats.rows()).mapNotNull { row ->
                        val start = row * stats.cols()
                        val x = boxes[start + Imgproc.CC_STAT_LEFT]
                        val y = boxes[start + Imgproc.CC_STAT_TOP]
                        val w = boxes[start + Imgproc.CC_STAT_WIDTH]
                        val h = boxes[start + Imgproc.CC_STAT_HEIGHT]
                        val area = boxes[start + Imgproc.CC_STAT_AREA]
                        val box = Rect(x, y, w, h)
                        if (h < maxOf(13.0, binary.rows() * 0.021) || h > binary.rows() * 0.16 ||
                            w.toDouble() / h !in 0.095..0.86 || area < w * h * 0.14 ||
                            x <= 1 || y <= 1 || x + w >= binary.cols() - 1 || y + h >= binary.rows() - 1
                        ) null else readGlyph(pixels, box)
                    }.sortedBy(Glyph::x)
                    val rows = findWeightRows(glyphs, pixels, bluePixels, brightDigits, pass)
                    candidates += if (method == 0) rows.map {
                        it.copy(brightExposure = grayscale.relativeExposure(it.bounds, cut))
                    } else rows
                }
            }
        }
        val ranked = candidates.groupBy(WeightCandidate::weight).values.mapNotNull { matches ->
            // Low absolute thresholds include backlight bleed and can make an inactive bar look lit.
            val bright = matches.filter { (it.brightExposure ?: -1.0) >= 0.55 }
            val local = matches.filter { it.brightExposure == null }
            val usable = bright.ifEmpty { local.takeIf { it.map(WeightCandidate::pass).distinct().size >= 2 }.orEmpty() }
            val best = usable.maxByOrNull { it.confidence + (it.brightExposure ?: 0.0) } ?: return@mapNotNull null
            val support = usable.map(WeightCandidate::pass).distinct().size
            best to (best.confidence + (best.brightExposure ?: 0.0) + minOf(support - 1, 3) * 0.08)
        }.sortedByDescending { it.second }
        val strongest = ranked.firstOrNull()
        val best = strongest?.first ?: candidates.maxByOrNull(WeightCandidate::confidence)
            ?: return WeightSegments(null, null)
        val bounds = best.bounds
        // Include the unit to the right of the digits in the crop sent to OCR and shown during review.
        val region = WeightRegion(
            (bounds.x + left - bounds.height * 0.22) / width,
            (bounds.y + top - bounds.height * 0.25) / height,
            (bounds.x + left + bounds.width + bounds.height * 0.65) / width,
            (bounds.y + top + bounds.height * 1.30) / height
        )
        val score = strongest?.second ?: 0.0
        val ambiguous = ranked.getOrNull(1)?.let { score - it.second < 0.28 } == true
        return WeightSegments(best.weight.takeUnless { ambiguous || score < 0.46 }, region, ambiguous)
    } finally {
        (listOf(photo, working, gray, blur, light, dark, blue, binary, joined, labels, stats, centroids) + kernels)
            .forEach(Mat::release)
    }
}

private fun weightBlueMask(rgb: Mat, mask: Mat) {
    val colors = ByteArray(rgb.rows() * rgb.cols() * 3)
    // The source is a submatrix, so copy rows to respect the parent stride.
    val row = ByteArray(rgb.cols() * 3)
    for (y in 0 until rgb.rows()) {
        rgb.get(y, 0, row)
        row.copyInto(colors, y * row.size)
    }
    val blue = ByteArray(colors.size / 3)
    for (i in blue.indices) {
        val r = colors[i * 3].toInt() and 255
        val g = colors[i * 3 + 1].toInt() and 255
        val b = colors[i * 3 + 2].toInt() and 255
        if (b > 26 && b - r > 16 && b - g > 8) blue[i] = 1
    }
    mask.create(rgb.rows(), rgb.cols(), CvType.CV_8U)
    mask.put(0, 0, blue)
}

private fun findWeightRows(
    glyphs: List<Glyph>, pixels: BinaryPixels, blue: BinaryPixels, bright: Boolean, pass: Int
): List<WeightCandidate> {
    val result = mutableListOf<WeightCandidate>()
    for ((index, first) in glyphs.withIndex()) {
        val neighbors = glyphs.subList(index + 1, glyphs.size).takeWhile { it.x - first.x < first.height * 1.4 }
        for (second in neighbors.filter(first::followedBy)) {
            val next = glyphs.asSequence().dropWhile { it.x <= second.x }
                .takeWhile { it.x - second.x < first.height * 1.4 }
                .filter(second::followedBy)
                .filter { abs(it.y - first.y) < first.height * 0.21 }
            for (third in next) {
                if (glyphs.any { it.x > third.x && third.followedBy(it) }) continue
                val preceding = glyphs.subList(0, index).filter { it.followedBy(first) }
                val triples = if (preceding.isEmpty()) listOf(listOf(first, second, third))
                    else preceding.map { listOf(it, first, second, third) }
                for (row in triples) {
                    if (row.first().digit == 0 || !hasDecimal(pixels, second, third, row)) continue
                    val x = row.first().x
                    val y = row.minOf(Glyph::y)
                    val bottom = row.maxOf { it.y + it.height }
                    val pad = (first.height * 0.25).roundToInt()
                    val blueRatio = blue.mean(x - pad, y - pad, third.right + pad, bottom + pad)
                    if ((bright && blueRatio < 0.22) || (!bright && blueRatio > 0.19)) continue
                    val weight = row.fold(0) { value, glyph -> value * 10 + glyph.digit }
                    result += WeightCandidate(weight, Rect(x, y, third.right - x, bottom - y),
                        row.sumOf(Glyph::confidence), pass)
                }
            }
        }
    }
    return result
}

private fun hasDecimal(pixels: BinaryPixels, second: Glyph, third: Glyph, row: List<Glyph>): Boolean {
    val h = second.height
    val left = second.right - (h * 0.15).roundToInt()
    val right = minOf(third.right, third.x + (h * 0.18).roundToInt())
    val top = second.y + (h * 0.79).roundToInt()
    val bottom = second.y + (h * 1.07).roundToInt()
    if (pixels.mean(left, top, right, bottom) < 0.055) return false
    if (!pixels.hasDot(left, top, right, bottom, h)) return false
    // Reject a separate dot elsewhere in the same row; the scale has one decimal place.
    return row.zipWithNext().dropLast(1).none { (digit, next) ->
        pixels.hasDot(digit.right - (h * 0.10).roundToInt(), top, next.x + (h * 0.10).roundToInt(), bottom, h)
    }
}

private fun readGlyph(pixels: BinaryPixels, rect: Rect): Glyph? {
    fun zone(left: Double, top: Double, right: Double, bottom: Double) = pixels.mean(
        rect.x + (left * rect.width).roundToInt(), rect.y + (top * rect.height).roundToInt(),
        rect.x + (right * rect.width).roundToInt(), rect.y + (bottom * rect.height).roundToInt()
    )
    if (rect.width.toDouble() / rect.height < 0.26) {
        // A narrow digit 1 may have a small break between its two vertical strokes.
        val coverage = zone(0.0, 0.15, 1.0, 0.85)
        return Glyph(rect, 1, 0.19).takeIf {
            coverage > 0.38 && zone(0.0, 0.16, 1.0, 0.42) > 0.36 && zone(0.0, 0.57, 1.0, 0.84) > 0.36
        }
    }
    val signals = listOf(
        zone(0.34, 0.0, 0.66, 0.19), zone(0.62, 0.18, 1.0, 0.43), zone(0.62, 0.57, 1.0, 0.82),
        zone(0.34, 0.81, 0.66, 1.0), zone(0.0, 0.57, 0.38, 0.82), zone(0.0, 0.18, 0.38, 0.43),
        zone(0.34, 0.43, 0.66, 0.57)
    )
    val threshold = 0.28
    val margin = signals.minOf { abs(it - threshold) }
    if (margin < 0.026) return null
    val mask = signals.foldIndexed(0) { index, bits, signal ->
        if (signal > threshold) bits or (1 shl index) else bits
    }
    val digit = digitsByMask[mask]?.takeUnless { it == 1 } ?: return null
    return Glyph(rect, digit, margin)
}

private class BinaryPixels(mat: Mat) {
    private val width = mat.cols()
    private val height = mat.rows()
    private val values = ByteArray(width * height).also { mat.get(0, 0, it) }

    private fun set(x: Int, y: Int) = x in 0 until width && y in 0 until height && values[y * width + x].toInt() == 1

    fun mean(left: Int, top: Int, right: Int, bottom: Int): Double {
        val x0 = left.coerceIn(0, width)
        val x1 = right.coerceIn(0, width)
        val y0 = top.coerceIn(0, height)
        val y1 = bottom.coerceIn(0, height)
        if (x0 >= x1 || y0 >= y1) return 0.0
        var count = 0
        for (y in y0 until y1) for (x in x0 until x1) count += values[y * width + x]
        return count.toDouble() / ((x1 - x0) * (y1 - y0))
    }

    fun relativeExposure(bounds: Rect, threshold: Int): Double {
        val histogram = IntArray(256)
        for (y in bounds.y until bounds.y + bounds.height) {
            for (x in bounds.x until bounds.x + bounds.width) {
                histogram[values[y * width + x].toInt() and 255]++
            }
        }
        fun percentile(fraction: Double): Int {
            val target = bounds.width * bounds.height * fraction
            var count = 0
            for (value in histogram.indices) {
                count += histogram[value]
                if (count >= target) return value
            }
            return 255
        }
        val background = percentile(0.40)
        val lit = percentile(0.97)
        if (lit - background < 34) return 0.0
        return (threshold - background).toDouble() / (lit - background)
    }

    fun hasDot(left: Int, top: Int, right: Int, bottom: Int, digitHeight: Int): Boolean {
        val dotWidth = maxOf(2, (digitHeight * 0.06).roundToInt())
        val dotLimit = maxOf(4, (digitHeight * 0.20).roundToInt())
        for (y in top until bottom) {
            var x = left
            while (x < right) {
                if (!set(x, y)) {
                    x++
                    continue
                }
                val start = x
                while (x < right && set(x, y)) x++
                val span = x - start
                if (span !in dotWidth..dotLimit || set(start - 1, y) || set(x, y)) continue
                val center = start + span / 2
                var y0 = y
                var y1 = y
                while (y - y0 <= dotLimit && set(center, y0 - 1)) y0--
                while (y1 - y <= dotLimit && set(center, y1 + 1)) y1++
                val dotHeight = y1 - y0 + 1
                if (dotHeight in dotWidth..dotLimit && y0 >= top - dotWidth && y1 < bottom + dotWidth &&
                    dotHeight.toDouble() / span in 0.5..2.0) return true
            }
        }
        return false
    }
}
