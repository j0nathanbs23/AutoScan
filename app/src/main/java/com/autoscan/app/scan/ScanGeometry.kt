package com.autoscan.app.scan

import com.autoscan.app.imaging.PointF
import com.autoscan.app.imaging.Quad
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

data class PixelSize(val width: Int, val height: Int)

/**
 * Size rules for the straightened scan. Pure Kotlin so they are unit testable.
 *
 * The quad is expected in source-image pixels. The output keeps its aspect,
 * never gets a long side over [maxSide], and gets a useful minimum long side.
 */
object ScanGeometry {
    const val DEFAULT_MAX_SIDE = 2400
    const val DEFAULT_MIN_SIDE = 400

    fun outputSizeFor(
        quad: Quad,
        maxSide: Int = DEFAULT_MAX_SIDE,
        minSide: Int = DEFAULT_MIN_SIDE
    ): PixelSize {
        val cap = maxSide.coerceAtLeast(1)
        val floor = minSide.coerceIn(1, cap)

        val width = max(
            length(quad.topLeft, quad.topRight),
            length(quad.bottomLeft, quad.bottomRight)
        )
        val height = max(
            length(quad.topLeft, quad.bottomLeft),
            length(quad.topRight, quad.bottomRight)
        )
        if (!width.isFinite() || !height.isFinite() || width < 1f || height < 1f) {
            return PixelSize(floor, floor)
        }

        val longest = max(width, height)
        val scale = minOf(1f, cap / longest)
        var outWidth = width * scale
        var outHeight = height * scale

        val longestOut = max(outWidth, outHeight)
        if (longestOut < floor) {
            val up = floor / longestOut
            outWidth *= up
            outHeight *= up
        }

        return PixelSize(
            outWidth.roundToInt().coerceIn(1, cap),
            outHeight.roundToInt().coerceIn(1, cap)
        )
    }

    /**
     * A quad is only worth cropping when it is finite and has a real area.
     * This keeps a broken detection from producing a gray placeholder scan.
     */
    fun isCropUsable(quad: Quad, minArea: Float = 64f): Boolean {
        val points = listOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
        if (points.any { !it.x.isFinite() || !it.y.isFinite() }) return false
        var sum = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % 4]
            sum += a.x.toDouble() * b.y - b.x.toDouble() * a.y
        }
        return abs(sum) * 0.5 >= minArea
    }

    fun scaleQuad(
        quad: Quad,
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int
    ): Quad {
        if (sourceWidth <= 0 || sourceHeight <= 0) return quad
        val scaleX = targetWidth.toFloat() / sourceWidth
        val scaleY = targetHeight.toFloat() / sourceHeight

        fun map(point: PointF) = PointF(point.x * scaleX, point.y * scaleY)

        return Quad(
            map(quad.topLeft),
            map(quad.topRight),
            map(quad.bottomRight),
            map(quad.bottomLeft)
        )
    }

    private fun length(a: PointF, b: PointF): Float =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()
}
