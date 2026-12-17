package com.autoscan.app.imaging

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerspectiveCorrectorTest {

    private fun fullFrameQuad(width: Int, height: Int): Quad =
        Quad(
            PointF(0f, 0f),
            PointF((width - 1).toFloat(), 0f),
            PointF((width - 1).toFloat(), (height - 1).toFloat()),
            PointF(0f, (height - 1).toFloat())
        )

    @Test
    fun identityQuadKeepsEveryPixel() {
        val width = 8
        val height = 6
        val source = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                source[y * width + x] = TestImages.argb(x * 20, y * 30, 100)
            }
        }

        val output = PerspectiveCorrector.warpPixels(
            source,
            width,
            height,
            fullFrameQuad(width, height),
            width,
            height
        )
        assertArrayEquals(source, output)
    }

    @Test
    fun warpedDocumentKeepsItsColors() {
        val width = 100
        val height = 100
        val black = TestImages.argb(0, 0, 0)
        val white = TestImages.argb(255, 255, 255)
        val source = IntArray(width * height) { black }
        val document = listOf(
            PointF(20f, 10f),
            PointF(90f, 20f),
            PointF(80f, 90f),
            PointF(10f, 80f)
        )
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (TestImages.contains(document, x + 0.5f, y + 0.5f)) {
                    source[y * width + x] = white
                }
            }
        }

        val quad = Quad(document[0], document[1], document[2], document[3])
        val output = PerspectiveCorrector.warpPixels(source, width, height, quad, 60, 60)

        val whiteCount = output.count { it == white }
        // The one-pixel black fringe at the source outline is expected.
        assertTrue("white pixels $whiteCount of ${output.size}", whiteCount >= output.size * 90 / 100)
    }

    @Test
    fun halfWhiteHalfBlackSourceStaysSplit() {
        val width = 64
        val height = 64
        val white = TestImages.argb(255, 255, 255)
        val black = TestImages.argb(0, 0, 0)
        val source = IntArray(width * height) { index ->
            if (index % width < width / 2) white else black
        }

        val output = PerspectiveCorrector.warpPixels(
            source,
            width,
            height,
            fullFrameQuad(width, height),
            width,
            height
        )
        assertEquals(white, output[10 * width + 10])
        assertEquals(black, output[10 * width + 54])
    }

    @Test
    fun degenerateQuadReturnsFlatFallback() {
        val source = IntArray(100) { TestImages.argb(10, 20, 30) }
        val point = PointF(5f, 5f)
        val output = PerspectiveCorrector.warpPixels(
            source,
            10,
            10,
            Quad(point, point, point, point),
            4,
            4
        )
        assertEquals(16, output.size)
        assertTrue(output.all { it == 0xFF808080.toInt() })
    }

    @Test
    fun nonFiniteQuadDoesNotCrash() {
        val source = IntArray(100) { TestImages.argb(1, 2, 3) }
        val nan = PointF(Float.NaN, Float.NaN)
        val output = PerspectiveCorrector.warpPixels(
            source,
            10,
            10,
            Quad(nan, nan, nan, nan),
            4,
            4
        )
        assertEquals(16, output.size)
        assertTrue(output.all { it == 0xFF808080.toInt() })
    }

    @Test
    fun shortSourceArrayDoesNotCrash() {
        val output = PerspectiveCorrector.warpPixels(
            IntArray(5),
            10,
            10,
            fullFrameQuad(10, 10),
            4,
            4
        )
        assertEquals(16, output.size)
    }

    @Test
    fun zeroOutputSizeReturnsEmptyArray() {
        val output = PerspectiveCorrector.warpPixels(
            IntArray(100),
            10,
            10,
            fullFrameQuad(10, 10),
            0,
            10
        )
        assertEquals(0, output.size)
    }

    @Test
    fun quadOutsideTheSourceClampsWithoutCrashing() {
        val source = IntArray(20 * 20) { TestImages.argb(90, 90, 90) }
        val quad = Quad(
            PointF(-100f, -100f),
            PointF(500f, -80f),
            PointF(480f, 500f),
            PointF(-90f, 480f)
        )
        val output = PerspectiveCorrector.warpPixels(source, 20, 20, quad, 8, 8)
        assertEquals(64, output.size)
        assertTrue(output.all { (it ushr 24) == 0xFF })
    }
}
