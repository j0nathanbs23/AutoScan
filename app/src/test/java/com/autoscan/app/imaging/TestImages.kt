package com.autoscan.app.imaging

internal object TestImages {

    fun gray(width: Int, height: Int, background: Int): GrayImage =
        GrayImage(width, height, ByteArray(width * height) { background.toByte() })

    fun fillPolygon(image: GrayImage, points: List<PointF>, value: Int) {
        val bytes = value.toByte()
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                if (contains(points, x + 0.5f, y + 0.5f)) {
                    image.pixels[y * image.width + x] = bytes
                }
            }
        }
    }

    fun contains(points: List<PointF>, x: Float, y: Float): Boolean {
        var inside = false
        var j = points.size - 1
        for (i in points.indices) {
            val xi = points[i].x
            val yi = points[i].y
            val xj = points[j].x
            val yj = points[j].y
            val crosses = (yi > y) != (yj > y)
            if (crosses && x < (xj - xi) * (y - yi) / (yj - yi) + xi) {
                inside = !inside
            }
            j = i
        }
        return inside
    }

    /**
     * Fills a page and a thin darker border ring inside it, like the shadow a
     * sheet casts on a white table.
     */
    fun fillPageWithShadow(
        image: GrayImage,
        points: List<PointF>,
        pageValue: Int,
        shadowValue: Int,
        shadowWidth: Float
    ) {
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val px = x + 0.5f
                val py = y + 0.5f
                if (!contains(points, px, py)) continue
                var nearest = Float.MAX_VALUE
                for (i in points.indices) {
                    val a = points[i]
                    val b = points[(i + 1) % points.size]
                    val d = segmentDistance(px, py, a, b)
                    if (d < nearest) nearest = d
                }
                val value = if (nearest <= shadowWidth) shadowValue else pageValue
                image.pixels[y * image.width + x] = value.toByte()
            }
        }
    }

    private fun segmentDistance(x: Float, y: Float, a: PointF, b: PointF): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared < 0.0001f) return kotlin.math.hypot(x - a.x, y - a.y)
        val t = (((x - a.x) * dx + (y - a.y) * dy) / lengthSquared).coerceIn(0f, 1f)
        return kotlin.math.hypot(x - (a.x + dx * t), y - (a.y + dy * t))
    }

    fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    fun assertNear(expected: PointF, actual: PointF, tolerance: Float) {
        org.junit.Assert.assertEquals("x", expected.x, actual.x, tolerance)
        org.junit.Assert.assertEquals("y", expected.y, actual.y, tolerance)
    }
}
