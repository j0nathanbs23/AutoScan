package com.autoscan.app.scan

import com.autoscan.app.imaging.PointF
import com.autoscan.app.imaging.Quad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanGeometryTest {

    private fun rect(x: Float, y: Float, width: Float, height: Float) = Quad(
        topLeft = PointF(x, y),
        topRight = PointF(x + width, y),
        bottomRight = PointF(x + width, y + height),
        bottomLeft = PointF(x, y + height)
    )

    @Test
    fun wideItemKeepsItsAspect() {
        val size = ScanGeometry.outputSizeFor(rect(0f, 0f, 1200f, 600f))
        assertEquals(1200, size.width)
        assertEquals(600, size.height)
    }

    @Test
    fun tallItemKeepsItsAspect() {
        val size = ScanGeometry.outputSizeFor(rect(0f, 0f, 600f, 1200f))
        assertEquals(600, size.width)
        assertEquals(1200, size.height)
    }

    @Test
    fun longSideIsCappedAndAspectIsKept() {
        val size = ScanGeometry.outputSizeFor(rect(0f, 0f, 5000f, 3000f))
        assertEquals(2400, size.width)
        assertEquals(1440, size.height)
    }

    @Test
    fun tinyItemGetsTheMinimumLongSide() {
        val size = ScanGeometry.outputSizeFor(rect(0f, 0f, 100f, 200f))
        assertEquals(200, size.width)
        assertEquals(400, size.height)
        assertTrue(size.height == ScanGeometry.DEFAULT_MIN_SIDE)
    }

    @Test
    fun zeroQuadFallsBackSafely() {
        val size = ScanGeometry.outputSizeFor(rect(0f, 0f, 0f, 0f))
        assertEquals(ScanGeometry.DEFAULT_MIN_SIDE, size.width)
        assertEquals(ScanGeometry.DEFAULT_MIN_SIDE, size.height)
    }

    @Test
    fun brokenCoordinatesFallBackSafely() {
        val quad = Quad(
            PointF(Float.NaN, 0f),
            PointF(1f, 0f),
            PointF(1f, 1f),
            PointF(0f, 1f)
        )
        val size = ScanGeometry.outputSizeFor(quad)
        assertEquals(ScanGeometry.DEFAULT_MIN_SIDE, size.width)
        assertEquals(ScanGeometry.DEFAULT_MIN_SIDE, size.height)
    }

    @Test
    fun scaleQuadMapsEveryCorner() {
        val quad = rect(10f, 20f, 50f, 30f)
        val scaled = ScanGeometry.scaleQuad(quad, 100, 100, 400, 200)
        assertEquals(40f, scaled.topLeft.x, 0.001f)
        assertEquals(40f, scaled.topLeft.y, 0.001f)
        assertEquals(240f, scaled.topRight.x, 0.001f)
        assertEquals(240f, scaled.bottomRight.x, 0.001f)
        assertEquals(100f, scaled.bottomRight.y, 0.001f)
        assertEquals(40f, scaled.bottomLeft.x, 0.001f)
    }

    @Test
    fun degenerateCropIsRejected() {
        assertTrue(!ScanGeometry.isCropUsable(rect(0f, 0f, 0f, 0f)))
        assertTrue(!ScanGeometry.isCropUsable(rect(0f, 0f, 2f, 2f)))
        assertTrue(ScanGeometry.isCropUsable(rect(0f, 0f, 40f, 30f)))
    }

    @Test
    fun nonFiniteCropIsRejected() {
        val quad = Quad(
            PointF(Float.NaN, 0f),
            PointF(100f, 0f),
            PointF(100f, 100f),
            PointF(0f, 100f)
        )
        assertTrue(!ScanGeometry.isCropUsable(quad))
    }

    @Test
    fun customMaximumIsRespected() {
        val size = ScanGeometry.outputSizeFor(rect(0f, 0f, 1200f, 600f), maxSide = 1000)
        assertEquals(1000, size.width)
        assertEquals(500, size.height)
    }
}
