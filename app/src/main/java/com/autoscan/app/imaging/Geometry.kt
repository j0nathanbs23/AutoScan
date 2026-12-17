package com.autoscan.app.imaging

import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Row-major luminance image. Each byte holds 0..255.
 */
class GrayImage(
    val width: Int,
    val height: Int,
    val pixels: ByteArray
)

data class PointF(val x: Float, val y: Float)

/**
 * Four corners in clockwise order, starting at the corner nearest the image
 * top-left: topLeft, topRight, bottomRight, bottomLeft.
 */
data class Quad(
    val topLeft: PointF,
    val topRight: PointF,
    val bottomRight: PointF,
    val bottomLeft: PointF
)

data class Detection(
    val quad: Quad,
    val confidence: Float
)

internal fun distance(a: PointF, b: PointF): Float =
    hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

internal fun polygonArea(points: List<PointF>): Double {
    var sum = 0.0
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % points.size]
        sum += a.x.toDouble() * b.y - b.x.toDouble() * a.y
    }
    return kotlin.math.abs(sum) * 0.5
}

/**
 * Sort four loose corners into [Quad] order. Returns null when the points are
 * not four usable corners.
 */
internal fun orderedQuad(corners: List<PointF>): Quad? {
    if (corners.size != 4) return null
    if (corners.any { !it.x.isFinite() || !it.y.isFinite() }) return null

    val cx = corners.sumOf { it.x.toDouble() } / 4.0
    val cy = corners.sumOf { it.y.toDouble() } / 4.0
    val byAngle = corners.sortedBy { atan2(it.y.toDouble() - cy, it.x.toDouble() - cx) }

    var signed = 0.0
    for (i in byAngle.indices) {
        val a = byAngle[i]
        val b = byAngle[(i + 1) % byAngle.size]
        signed += a.x.toDouble() * b.y - b.x.toDouble() * a.y
    }
    // In screen coordinates (y grows down), a positive signed area is clockwise.
    val clockwise = if (signed < 0.0) byAngle.reversed() else byAngle

    var start = 0
    var bestDistance = Double.MAX_VALUE
    clockwise.forEachIndexed { index, point ->
        val d = point.x.toDouble() * point.x + point.y.toDouble() * point.y
        if (d < bestDistance) {
            bestDistance = d
            start = index
        }
    }

    val ordered = List(4) { clockwise[(start + it) % 4] }
    return Quad(ordered[0], ordered[1], ordered[2], ordered[3])
}
