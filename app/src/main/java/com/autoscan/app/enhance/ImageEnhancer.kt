package com.autoscan.app.enhance

import java.util.Arrays
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class EnhancementMode {
    COLOR,
    GRAYSCALE,
    BLACK_WHITE
}

/**
 * Pixel enhancement for finished scans. Pure Kotlin and deterministic so the
 * filters stay testable without a device.
 *
 * COLOR: raises bright paper in shadow toward the brightest paper in the scan,
 * then adds a small lift to bright paper. The lift fades out near white. Every
 * gain is at least 1, so nothing gets darker, and dark ink gets no lift.
 * GRAYSCALE: luminance with a contrast stretch.
 * BLACK_WHITE: the same brighten-only lift, then a threshold around the local
 * paper level. White text on dark bands stays white.
 *
 * Alpha is always preserved. Invalid input returns an empty array.
 */
object ImageEnhancer {

    fun enhance(
        pixels: IntArray,
        width: Int,
        height: Int,
        mode: EnhancementMode
    ): IntArray {
        if (width <= 0 || height <= 0) return IntArray(0)
        val count = width.toLong() * height.toLong()
        if (count > Int.MAX_VALUE || pixels.size.toLong() < count) return IntArray(0)
        val n = count.toInt()

        val luma = ByteArray(n)
        for (i in 0 until n) {
            luma[i] = luminance(pixels[i]).toByte()
        }

        return when (mode) {
            EnhancementMode.COLOR -> color(pixels, luma, width, height)
            EnhancementMode.GRAYSCALE -> grayscale(pixels, luma, n)
            EnhancementMode.BLACK_WHITE -> blackWhite(pixels, luma, width, height)
        }
    }

    private fun grayscale(pixels: IntArray, luma: ByteArray, count: Int): IntArray {
        val histogram = histogram(luma)
        val rawLow = percentile(histogram, count, 0.02)
        val high = percentile(histogram, count, 0.98)
        val hasRange = high - rawLow >= 8
        val low = if (hasRange) rawLow else 0
        val gain = if (hasRange) 255f / (high - rawLow) else 1f

        val out = IntArray(count)
        for (i in 0 until count) {
            val value = stretch(luma[i].toInt() and 0xFF, low, gain)
            out[i] = (pixels[i] and 0xFF000000.toInt()) or (value shl 16) or (value shl 8) or value
        }
        return out
    }

    /**
     * Colour scans get one illumination correction: the local paper level goes
     * toward the brightest paper in the scan, and bright paper then gets a
     * small extra lift. The factor is never below 1, so no channel can get
     * darker. One shared gain stops at white, so bright colour stays.
     */
    private fun color(
        pixels: IntArray,
        luma: ByteArray,
        width: Int,
        height: Int
    ): IntArray {
        val count = width * height
        val background = backgroundMap(luma, width, height)
        val reference = percentile(histogram(luma), count, PAPER_PERCENTILE)
        val out = IntArray(count)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val index = row + x
                val value = luma[index].toInt() and 0xFF
                val paper = background.at(x, y, width, height)
                val source = pixels[index]
                val alpha = source and 0xFF000000.toInt()
                val red = (source shr 16) and 0xFF
                val green = (source shr 8) and 0xFF
                val blue = source and 0xFF
                val lift = min(
                    shadowLift(value, paper, reference) * highlightLift(value, paper),
                    255f / maxOf(red, green, blue)
                )
                out[index] = alpha or
                    (liftChannel(red, lift) shl 16) or
                    (liftChannel(green, lift) shl 8) or
                    liftChannel(blue, lift)
            }
        }
        return out
    }

    private fun liftChannel(value: Int, lift: Float): Int =
        if (lift <= 1f) value else (value * lift).roundToInt().coerceAtMost(255)

    /**
     * Small extra lift for bright paper, so scans do not look gray. It applies
     * only when the area is already bright paper and the pixel matches the
     * local paper level. The lift fades as the paper nears white, so bright
     * detail and colour stay. Dark ink gets exactly 1.
     */
    private fun highlightLift(value: Int, paper: Float): Float {
        if (paper <= HIGHLIGHT_DARK_PAPER) return 1f
        val area = smoothStep(HIGHLIGHT_DARK_PAPER, HIGHLIGHT_BRIGHT_PAPER, paper)
        val headroom = ((255f - paper) / (255f - HIGHLIGHT_BRIGHT_PAPER)).coerceIn(0f, 1f)
        val tone = smoothStep(HIGHLIGHT_TONE_LEVEL, 1f, value / paper)
        return 1f + (HIGHLIGHT_GAIN - 1f) * area * headroom * tone
    }

    /**
     * Adaptive threshold that keeps polarity in both directions: white text on
     * a dark band stays white, dark text on paper stays black. The brighten-only
     * lift runs first, so dim paper in a shadow still reads as paper. A flat
     * dark region has no bright paper level, so it falls back to Otsu.
     */
    private fun blackWhite(
        pixels: IntArray,
        luma: ByteArray,
        width: Int,
        height: Int
    ): IntArray {
        val count = width * height
        val background = backgroundMap(luma, width, height)
        val reference = percentile(histogram(luma), count, PAPER_PERCENTILE)

        val lifted = ByteArray(count)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val index = row + x
                val value = luma[index].toInt() and 0xFF
                lifted[index] = liftChannel(value, shadowLift(
                    value,
                    background.at(x, y, width, height),
                    reference
                )).toByte()
            }
        }
        val globalThreshold = otsu(lifted, count)

        val out = IntArray(count)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val index = row + x
                val paper = background.at(x, y, width, height)
                val paperLevel = paper * shadowLift(paper.roundToInt(), paper, reference)
                val threshold = if (paperLevel >= MIN_LOCAL_BACKGROUND) {
                    paperLevel * BINARIZE_LEVEL
                } else {
                    globalThreshold.toFloat()
                }
                val ink = if ((lifted[index].toInt() and 0xFF) < threshold) 0 else 255
                val alpha = pixels[index] and 0xFF000000.toInt()
                out[index] = alpha or (ink shl 16) or (ink shl 8) or ink
            }
        }
        return out
    }

    /**
     * Bright paper level per area, used to separate lighting from content.
     * Block means keep single bright specks out. A high percentile over a wide
     * window then finds the paper level: dark print does not pull it down, and
     * small bright content does not push it up. A box blur makes the correction
     * smooth.
     */
    private fun backgroundMap(luma: ByteArray, width: Int, height: Int): Background {
        val step = max(1, min(width, height) / BACKGROUND_SIZE)
        val smallWidth = max(1, (width + step - 1) / step)
        val smallHeight = max(1, (height + step - 1) / step)
        val blocks = FloatArray(smallWidth * smallHeight)
        for (blockY in 0 until smallHeight) {
            val y0 = blockY * step
            val y1 = min(height, y0 + step)
            for (blockX in 0 until smallWidth) {
                val x0 = blockX * step
                val x1 = min(width, x0 + step)
                var sum = 0L
                var n = 0
                for (y in y0 until y1) {
                    val row = y * width
                    for (x in x0 until x1) {
                        sum += (luma[row + x].toLong() and 0xFF)
                        n++
                    }
                }
                blocks[blockY * smallWidth + blockX] =
                    if (n == 0) 0f else sum.toFloat() / n
            }
        }

        val radius = max(1, min(smallWidth, smallHeight) / BACKGROUND_RADIUS_DIVISOR)
        val paper = FloatArray(blocks.size)
        val window = FloatArray((2 * radius + 1) * (2 * radius + 1))
        for (y in 0 until smallHeight) {
            val y0 = max(0, y - radius)
            val y1 = min(smallHeight - 1, y + radius)
            for (x in 0 until smallWidth) {
                val x0 = max(0, x - radius)
                val x1 = min(smallWidth - 1, x + radius)
                var n = 0
                for (yy in y0..y1) {
                    val row = yy * smallWidth
                    for (xx in x0..x1) {
                        window[n++] = blocks[row + xx]
                    }
                }
                Arrays.sort(window, 0, n)
                val index = ((n - 1) * BACKGROUND_PERCENTILE).roundToInt().coerceIn(0, n - 1)
                paper[y * smallWidth + x] = window[index]
            }
        }
        return Background(smallWidth, smallHeight, boxBlur(paper, smallWidth, smallHeight, radius))
    }

    private fun boxBlur(source: FloatArray, width: Int, height: Int, radius: Int): FloatArray {
        val horizontal = FloatArray(source.size)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val x0 = max(0, x - radius)
                val x1 = min(width - 1, x + radius)
                var sum = 0f
                for (xx in x0..x1) sum += source[row + xx]
                horizontal[row + x] = sum / (x1 - x0 + 1)
            }
        }
        val out = FloatArray(source.size)
        for (y in 0 until height) {
            val y0 = max(0, y - radius)
            val y1 = min(height - 1, y + radius)
            for (x in 0 until width) {
                var sum = 0f
                for (yy in y0..y1) sum += horizontal[yy * width + x]
                out[y * width + x] = sum / (y1 - y0 + 1)
            }
        }
        return out
    }

    /**
     * Lift factor for one pixel. It is 1 (no change) when the area is already
     * bright paper, when the area itself is too dark to be paper, or when the
     * pixel is well below the local paper level (ink). Never below 1.
     */
    private fun shadowLift(value: Int, paper: Float, reference: Int): Float {
        if (paper <= 1f || reference <= paper) return 1f
        val ratio = (reference / paper).coerceAtMost(MAX_LIFT)
        val area = smoothStep(AREA_DARK_EDGE, AREA_BRIGHT_EDGE, paper)
        val tone = smoothStep(INK_LEVEL, PAPER_LEVEL, value / paper)
        return 1f + (ratio - 1f) * area * tone
    }

    private fun smoothStep(edge0: Float, edge1: Float, value: Float): Float {
        if (edge1 <= edge0) return if (value >= edge1) 1f else 0f
        val t = ((value - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private class Background(
        private val width: Int,
        private val height: Int,
        private val values: FloatArray
    ) {
        fun at(x: Int, y: Int, fullWidth: Int, fullHeight: Int): Float {
            val fx = (x.toFloat() * (width - 1) / max(1, fullWidth - 1))
                .coerceIn(0f, width - 1f)
            val fy = (y.toFloat() * (height - 1) / max(1, fullHeight - 1))
                .coerceIn(0f, height - 1f)
            val x0 = floor(fx).toInt()
            val y0 = floor(fy).toInt()
            val x1 = min(x0 + 1, width - 1)
            val y1 = min(y0 + 1, height - 1)
            val tx = fx - x0
            val ty = fy - y0
            val top = values[y0 * width + x0] * (1f - tx) + values[y0 * width + x1] * tx
            val bottom = values[y1 * width + x0] * (1f - tx) + values[y1 * width + x1] * tx
            return top * (1f - ty) + bottom * ty
        }
    }

    private fun otsu(luma: ByteArray, count: Int): Int {
        val histogram = histogram(luma)
        var total = 0.0
        for (value in 0..255) total += value.toDouble() * histogram[value]

        var backgroundWeight = 0
        var backgroundSum = 0.0
        var best = -1.0
        var threshold = 127
        for (value in 0..255) {
            backgroundWeight += histogram[value]
            if (backgroundWeight == 0) continue
            val foregroundWeight = count - backgroundWeight
            if (foregroundWeight == 0) break
            backgroundSum += value.toDouble() * histogram[value]
            val backgroundMean = backgroundSum / backgroundWeight
            val foregroundMean = (total - backgroundSum) / foregroundWeight
            val delta = backgroundMean - foregroundMean
            val score = backgroundWeight.toDouble() * foregroundWeight * delta * delta
            if (score > best) {
                best = score
                threshold = value
            }
        }
        return threshold
    }

    private fun histogram(luma: ByteArray): IntArray {
        val histogram = IntArray(256)
        for (value in luma) {
            histogram[value.toInt() and 0xFF]++
        }
        return histogram
    }

    private fun percentile(histogram: IntArray, total: Int, fraction: Double): Int {
        val target = max(1, (total * fraction).toInt())
        var sum = 0
        for (value in 0..255) {
            sum += histogram[value]
            if (sum >= target) return value
        }
        return 255
    }

    private fun stretch(value: Int, low: Int, gain: Float): Int =
        ((value - low) * gain).roundToInt().coerceIn(0, 255)

    private fun luminance(color: Int): Int {
        val red = (color shr 16) and 0xFF
        val green = (color shr 8) and 0xFF
        val blue = color and 0xFF
        return (red * 77 + green * 150 + blue * 29) shr 8
    }

    private const val PAPER_PERCENTILE = 0.85
    private const val BACKGROUND_SIZE = 48
    private const val BACKGROUND_RADIUS_DIVISOR = 6
    private const val BACKGROUND_PERCENTILE = 0.85f
    private const val MAX_LIFT = 1.6f
    private const val AREA_DARK_EDGE = 45f
    private const val AREA_BRIGHT_EDGE = 115f

    /** Bright paper gets at most this small extra gain. */
    private const val HIGHLIGHT_GAIN = 1.12f

    /** Areas at or below this paper level get no highlight lift. */
    private const val HIGHLIGHT_DARK_PAPER = 150f

    /** The lift is full up to this paper level, then fades toward white. */
    private const val HIGHLIGHT_BRIGHT_PAPER = 210f

    /** A pixel needs this share of the local paper level to get the lift. */
    private const val HIGHLIGHT_TONE_LEVEL = 0.9f

    /** Ink sits below this share of the local paper level and gets no lift. */
    private const val INK_LEVEL = 0.55f

    /** A pixel at this share of the local paper level is fully paper. */
    private const val PAPER_LEVEL = 0.85f
    private const val MIN_LOCAL_BACKGROUND = 90f
    private const val BINARIZE_LEVEL = 0.78f
}
