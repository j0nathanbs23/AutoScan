package com.autoscan.app.imaging

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Straightens the quadrilateral that holds the document into an upright
 * rectangle with a perspective transform and bilinear sampling.
 */
object PerspectiveCorrector {

    private const val FALLBACK = 0xFF808080.toInt()
    private const val MAX_OUTPUT_PIXELS = 64_000_000L

    fun warpPixels(
        source: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        quad: Quad,
        outWidth: Int,
        outHeight: Int
    ): IntArray {
        if (outWidth <= 0 || outHeight <= 0) return IntArray(0)
        if (outWidth.toLong() * outHeight.toLong() > MAX_OUTPUT_PIXELS) return IntArray(0)

        val outPixels = outWidth.toLong() * outHeight.toLong()
        if (outPixels > Int.MAX_VALUE) return IntArray(0)
        if (outWidth < 2 || outHeight < 2) return IntArray(outPixels.toInt()) { FALLBACK }
        if (srcWidth < 2 || srcHeight < 2) return IntArray(outPixels.toInt()) { FALLBACK }
        if (source.size.toLong() < srcWidth.toLong() * srcHeight.toLong()) {
            return IntArray(outPixels.toInt()) { FALLBACK }
        }
        if (!isUsable(quad)) return IntArray(outPixels.toInt()) { FALLBACK }

        val homography = computeHomography(quad, outWidth, outHeight)
            ?: return IntArray(outPixels.toInt()) { FALLBACK }

        val maxX = (srcWidth - 1).toDouble()
        val maxY = (srcHeight - 1).toDouble()
        val out = IntArray(outPixels.toInt())
        var index = 0
        for (y in 0 until outHeight) {
            val yd = y.toDouble()
            for (x in 0 until outWidth) {
                val xd = x.toDouble()
                val denominator = homography[6] * xd + homography[7] * yd + 1.0
                if (abs(denominator) < 1e-9) {
                    out[index++] = FALLBACK
                    continue
                }
                var sx = (homography[0] * xd + homography[1] * yd + homography[2]) / denominator
                var sy = (homography[3] * xd + homography[4] * yd + homography[5]) / denominator
                if (!sx.isFinite() || !sy.isFinite()) {
                    out[index++] = FALLBACK
                    continue
                }
                sx = sx.coerceIn(0.0, maxX)
                sy = sy.coerceIn(0.0, maxY)
                out[index++] = sample(source, srcWidth, srcHeight, sx, sy)
            }
        }
        return out
    }

    internal fun computeHomography(quad: Quad, outWidth: Int, outHeight: Int): DoubleArray? {
        val src = doubleArrayOf(
            quad.topLeft.x.toDouble(), quad.topLeft.y.toDouble(),
            quad.topRight.x.toDouble(), quad.topRight.y.toDouble(),
            quad.bottomRight.x.toDouble(), quad.bottomRight.y.toDouble(),
            quad.bottomLeft.x.toDouble(), quad.bottomLeft.y.toDouble()
        )
        val dst = doubleArrayOf(
            0.0, 0.0,
            (outWidth - 1).toDouble(), 0.0,
            (outWidth - 1).toDouble(), (outHeight - 1).toDouble(),
            0.0, (outHeight - 1).toDouble()
        )

        val matrix = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val x = dst[i * 2]
            val y = dst[i * 2 + 1]
            val u = src[i * 2]
            val v = src[i * 2 + 1]
            matrix[i * 2] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
            matrix[i * 2 + 1] =
                doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
        }

        for (column in 0 until 8) {
            var pivot = column
            for (row in column + 1 until 8) {
                if (abs(matrix[row][column]) > abs(matrix[pivot][column])) pivot = row
            }
            if (abs(matrix[pivot][column]) < 1e-10) return null
            if (pivot != column) {
                val tmp = matrix[pivot]
                matrix[pivot] = matrix[column]
                matrix[column] = tmp
            }
            val divisor = matrix[column][column]
            for (row in 0 until 8) {
                if (row == column) continue
                val factor = matrix[row][column] / divisor
                if (factor == 0.0) continue
                for (c in column..8) {
                    matrix[row][c] -= factor * matrix[column][c]
                }
            }
        }
        return DoubleArray(8) { matrix[it][8] / matrix[it][it] }
    }

    private fun isUsable(quad: Quad): Boolean {
        val points = listOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
        if (points.any { !it.x.isFinite() || !it.y.isFinite() }) return false
        return polygonArea(points) >= 1.0
    }

    private fun sample(source: IntArray, w: Int, h: Int, sx: Double, sy: Double): Int {
        var x = sx
        var y = sy
        val roundedX = Math.round(x).toDouble()
        val roundedY = Math.round(y).toDouble()
        if (abs(x - roundedX) < 0.001) x = roundedX
        if (abs(y - roundedY) < 0.001) y = roundedY

        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val fx = x - x0
        val fy = y - y0

        val c00 = source[y0 * w + x0]
        val c10 = source[y0 * w + x1]
        val c01 = source[y1 * w + x0]
        val c11 = source[y1 * w + x1]

        val a = blend(c00 ushr 24, c10 ushr 24, c01 ushr 24, c11 ushr 24, fx, fy)
        val r = blend(c00 ushr 16, c10 ushr 16, c01 ushr 16, c11 ushr 16, fx, fy)
        val g = blend(c00 ushr 8, c10 ushr 8, c01 ushr 8, c11 ushr 8, fx, fy)
        val b = blend(c00, c10, c01, c11, fx, fy)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun blend(c00: Int, c10: Int, c01: Int, c11: Int, fx: Double, fy: Double): Int {
        val top = (c00 and 0xFF) + ((c10 and 0xFF) - (c00 and 0xFF)) * fx
        val bottom = (c01 and 0xFF) + ((c11 and 0xFF) - (c01 and 0xFF)) * fx
        return (top + (bottom - top) * fy).roundToInt().coerceIn(0, 255)
    }
}
