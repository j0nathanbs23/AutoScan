package com.autoscan.app.imaging

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class GrayFramesTest {

    // 4 x 2 luma plane, values 10..80. Stride equals width.
    private val source = byteArrayOf(
        10, 20, 30, 40,
        50, 60, 70, 80
    )

    @Test
    fun zeroRotationKeepsTheFrame() {
        val gray = GrayFrames.fromLuma(source, 4, 1, 4, 2, 0, 4)
        assertEquals(4, gray.width)
        assertEquals(2, gray.height)
        assertArrayEquals(source, gray.pixels)
    }

    @Test
    fun ninetyDegreesRotatesClockwise() {
        val gray = GrayFrames.fromLuma(source, 4, 1, 4, 2, 90, 2)
        assertEquals(2, gray.width)
        assertEquals(4, gray.height)
        assertArrayEquals(
            byteArrayOf(50, 10, 60, 20, 70, 30, 80, 40),
            gray.pixels
        )
    }

    @Test
    fun oneHundredEightyDegreesTurnsTheFrameAround() {
        val gray = GrayFrames.fromLuma(source, 4, 1, 4, 2, 180, 4)
        assertArrayEquals(
            byteArrayOf(80, 70, 60, 50, 40, 30, 20, 10),
            gray.pixels
        )
    }

    @Test
    fun twoHundredSeventyDegreesRotatesCounterClockwise() {
        val gray = GrayFrames.fromLuma(source, 4, 1, 4, 2, 270, 2)
        assertEquals(2, gray.width)
        assertEquals(4, gray.height)
        assertArrayEquals(
            byteArrayOf(40, 80, 30, 70, 20, 60, 10, 50),
            gray.pixels
        )
    }

    @Test
    fun paddedRowsAreReadWithTheStride() {
        // 2 x 2 frame at stride 6, pixel stride 2, with junk between pixels.
        val padded = byteArrayOf(
            11, 0, 22, 0, 99, 99,
            33, 0, 44, 0, 99, 99
        )
        val gray = GrayFrames.fromLuma(padded, 6, 2, 2, 2, 0, 2)
        assertArrayEquals(byteArrayOf(11, 22, 33, 44), gray.pixels)
    }

    @Test
    fun badInputDoesNotCrash() {
        val gray = GrayFrames.fromLuma(ByteArray(0), 0, 0, 0, 0, 90, 320)
        assertEquals(1, gray.width)
        assertEquals(1, gray.height)
    }
}
