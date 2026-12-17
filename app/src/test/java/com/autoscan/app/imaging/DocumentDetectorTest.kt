package com.autoscan.app.imaging

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentDetectorTest {

    @Test
    fun darkFrameHasNoDocument() {
        val image = TestImages.gray(200, 150, 35)
        assertNull(DocumentDetector.detect(image))
    }

    @Test
    fun brightRectangleIsDetectedAndOrderedClockwise() {
        val image = TestImages.gray(200, 150, 40)
        val corners = listOf(
            PointF(40f, 30f),
            PointF(160f, 30f),
            PointF(160f, 120f),
            PointF(40f, 120f)
        )
        TestImages.fillPolygon(image, corners, 220)

        val detection = DocumentDetector.detect(image)
        assertNotNull(detection)
        detection!!
        assertTrue("confidence ${detection.confidence}", detection.confidence > 0.6f)
        TestImages.assertNear(PointF(40f, 30f), detection.quad.topLeft, 4f)
        TestImages.assertNear(PointF(160f, 30f), detection.quad.topRight, 4f)
        TestImages.assertNear(PointF(160f, 120f), detection.quad.bottomRight, 4f)
        TestImages.assertNear(PointF(40f, 120f), detection.quad.bottomLeft, 4f)
    }

    @Test
    fun rotatedParallelogramIsDetected() {
        val image = TestImages.gray(200, 150, 45)
        val corners = listOf(
            PointF(40f, 30f),
            PointF(150f, 12f),
            PointF(176f, 118f),
            PointF(66f, 136f)
        )
        TestImages.fillPolygon(image, corners, 225)

        val detection = DocumentDetector.detect(image)
        assertNotNull(detection)
        detection!!
        TestImages.assertNear(corners[0], detection.quad.topLeft, 5f)
        TestImages.assertNear(corners[1], detection.quad.topRight, 5f)
        TestImages.assertNear(corners[2], detection.quad.bottomRight, 5f)
        TestImages.assertNear(corners[3], detection.quad.bottomLeft, 5f)
    }

    @Test
    fun largestBrightRegionWins() {
        val image = TestImages.gray(220, 160, 35)
        TestImages.fillPolygon(
            image,
            listOf(
                PointF(8f, 8f),
                PointF(48f, 8f),
                PointF(48f, 38f),
                PointF(8f, 38f)
            ),
            210
        )
        val large = listOf(
            PointF(100f, 30f),
            PointF(200f, 30f),
            PointF(200f, 145f),
            PointF(100f, 145f)
        )
        TestImages.fillPolygon(image, large, 230)

        val detection = DocumentDetector.detect(image)
        assertNotNull(detection)
        detection!!
        TestImages.assertNear(large[0], detection.quad.topLeft, 4f)
        TestImages.assertNear(large[2], detection.quad.bottomRight, 4f)
    }

    @Test
    fun tinyBrightBlobIsRejected() {
        val image = TestImages.gray(200, 150, 30)
        TestImages.fillPolygon(
            image,
            listOf(
                PointF(90f, 70f),
                PointF(100f, 70f),
                PointF(100f, 78f),
                PointF(90f, 78f)
            ),
            240
        )
        assertNull(DocumentDetector.detect(image))
    }

    @Test
    fun flatFrameWithNoContrastIsRejected() {
        val image = TestImages.gray(120, 90, 200)
        assertNull(DocumentDetector.detect(image))
    }

    @Test
    fun frameTouchingThreeBordersIsRejected() {
        val image = TestImages.gray(200, 150, 40)
        TestImages.fillPolygon(
            image,
            listOf(
                PointF(-1f, -1f),
                PointF(239f, -1f),
                PointF(239f, 100f),
                PointF(-1f, 100f)
            ),
            230
        )
        assertNull(DocumentDetector.detect(image))
    }

    @Test
    fun noiseDoesNotProduceADetection() {
        val width = 200
        val height = 150
        val pixels = ByteArray(width * height)
        var seed = 123456789
        for (i in pixels.indices) {
            seed = seed * 1103515245 + 12345
            pixels[i] = ((seed ushr 16) and 0xFF).toByte()
        }
        val image = GrayImage(width, height, pixels)
        assertNull(DocumentDetector.detect(image))
    }

    @Test
    fun brightPageOnBrightTableIsFoundByEdges() {
        val image = brightTable(240, 180)
        val corners = listOf(
            PointF(46f, 34f),
            PointF(194f, 30f),
            PointF(198f, 148f),
            PointF(42f, 152f)
        )
        TestImages.fillPageWithShadow(image, corners, 225, 200, 1.5f)

        val detection = DocumentDetector.detect(image)
        assertNotNull(detection)
        detection!!
        TestImages.assertNear(corners[0], detection.quad.topLeft, 8f)
        TestImages.assertNear(corners[1], detection.quad.topRight, 8f)
        TestImages.assertNear(corners[2], detection.quad.bottomRight, 8f)
        TestImages.assertNear(corners[3], detection.quad.bottomLeft, 8f)
    }

    @Test
    fun brightPageInPerspectiveIsFoundByEdges() {
        val image = brightTable(240, 180)
        val corners = listOf(
            PointF(62f, 32f),
            PointF(198f, 44f),
            PointF(188f, 150f),
            PointF(46f, 140f)
        )
        TestImages.fillPageWithShadow(image, corners, 225, 200, 1.5f)

        val detection = DocumentDetector.detect(image)
        assertNotNull(detection)
        detection!!
        TestImages.assertNear(corners[0], detection.quad.topLeft, 10f)
        TestImages.assertNear(corners[1], detection.quad.topRight, 10f)
        TestImages.assertNear(corners[2], detection.quad.bottomRight, 10f)
        TestImages.assertNear(corners[3], detection.quad.bottomLeft, 10f)
    }

    @Test
    fun brightPageWithTextStillFindsThePageBorder() {
        val image = brightTable(240, 180)
        val corners = listOf(
            PointF(48f, 30f),
            PointF(196f, 32f),
            PointF(196f, 150f),
            PointF(48f, 150f)
        )
        TestImages.fillPageWithShadow(image, corners, 233, 202, 1.5f)
        for (row in 0 until 9) {
            val top = 44f + row * 11f
            TestImages.fillPolygon(
                image,
                listOf(
                    PointF(62f, top),
                    PointF(182f, top),
                    PointF(182f, top + 4f),
                    PointF(62f, top + 4f)
                ),
                120
            )
        }

        val detection = DocumentDetector.detect(image)
        assertNotNull(detection)
        detection!!
        TestImages.assertNear(corners[0], detection.quad.topLeft, 10f)
        TestImages.assertNear(corners[1], detection.quad.topRight, 10f)
        TestImages.assertNear(corners[2], detection.quad.bottomRight, 10f)
        TestImages.assertNear(corners[3], detection.quad.bottomLeft, 10f)
    }

    @Test
    fun brightNoisyTableWithoutAPageIsRejected() {
        val width = 200
        val height = 150
        val pixels = ByteArray(width * height)
        var seed = 987654321
        for (y in 0 until height) {
            for (x in 0 until width) {
                seed = seed * 1103515245 + 12345
                val noise = ((seed ushr 16) and 0x0F) - 8
                pixels[y * width + x] = (228 + noise).toByte()
            }
        }
        assertNull(DocumentDetector.detect(GrayImage(width, height, pixels)))
    }

    @Test
    fun badInputSizesReturnNull() {
        assertNull(DocumentDetector.detect(GrayImage(4, 4, ByteArray(16))))
        assertNull(DocumentDetector.detect(GrayImage(100, 100, ByteArray(10))))
        assertNull(DocumentDetector.detect(GrayImage(0, 0, ByteArray(0))))
    }

    private fun brightTable(width: Int, height: Int): GrayImage {
        val pixels = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                // Even, bright light across a white table: 206 at the left edge
                // to 233 at the right edge.
                pixels[y * width + x] = (206 + 27 * x / width).toByte()
            }
        }
        return GrayImage(width, height, pixels)
    }

    @Test
    fun detectionCornersStayInsideTheFrame() {
        val image = TestImages.gray(300, 200, 50)
        TestImages.fillPolygon(
            image,
            listOf(
                PointF(12f, 12f),
                PointF(288f, 18f),
                PointF(280f, 190f),
                PointF(20f, 182f)
            ),
            220
        )

        val detection = DocumentDetector.detect(image)
        if (detection != null) {
            val quad = detection.quad
            for (point in listOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)) {
                assertTrue(point.x in 0f..299f)
                assertTrue(point.y in 0f..199f)
            }
            assertTrue(detection.confidence in 0f..1f)
        }
    }
}
