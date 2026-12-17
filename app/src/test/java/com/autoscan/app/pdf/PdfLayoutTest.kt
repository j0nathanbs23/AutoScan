package com.autoscan.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfLayoutTest {

    private val pageWidth = 595
    private val pageHeight = 842
    private val margin = 28f

    @Test
    fun tallPageFitsTheHeightAndStaysCentered() {
        val placement = PdfLayout.fit(1000, 2000, pageWidth, pageHeight, margin)
        assertTrue(placement.height <= pageHeight - 2 * margin + 0.01f)
        assertTrue(placement.width <= pageWidth - 2 * margin + 0.01f)
        assertEquals(pageWidth / 2f, placement.left + placement.width / 2f, 0.01f)
        assertEquals(pageHeight / 2f, placement.top + placement.height / 2f, 0.01f)
        assertEquals(1000f / 2000f, placement.width / placement.height, 0.001f)
    }

    @Test
    fun widePhotoFitsTheWidth() {
        val placement = PdfLayout.fit(2000, 1000, pageWidth, pageHeight, margin)
        assertTrue(placement.width <= pageWidth - 2 * margin + 0.01f)
        assertTrue(placement.height <= pageHeight - 2 * margin + 0.01f)
        assertEquals(pageWidth - 2 * margin, placement.width, 0.01f)
    }

    @Test
    fun squareImageIsCentered() {
        val placement = PdfLayout.fit(500, 500, pageWidth, pageHeight, margin)
        assertEquals(500f * placement.width / 500, placement.height, 0.01f)
        assertEquals(pageWidth - 2 * margin, placement.width, 0.01f)
    }

    @Test
    fun badSizesDoNotCrash() {
        val placement = PdfLayout.fit(0, 0, pageWidth, pageHeight, margin)
        assertTrue(placement.width > 0)
        assertTrue(placement.height > 0)

        val emptyPage = PdfLayout.fit(100, 100, 0, 0, margin)
        assertTrue(emptyPage.width > 0)
    }

    @Test
    fun largeMarginStillLeavesVisibleArea() {
        val placement = PdfLayout.fit(100, 100, 100, 100, 500f)
        assertEquals(1f, placement.width, 0.01f)
        assertEquals(1f, placement.height, 0.01f)
    }

    @Test
    fun negativeMarginIsClampedAndStaysCentered() {
        val placement = PdfLayout.fit(1000, 500, pageWidth, pageHeight, -50f)
        assertTrue(placement.width > 0)
        assertTrue(placement.height > 0)
        assertEquals(pageWidth / 2f, placement.left + placement.width / 2f, 0.01f)
        assertEquals(pageHeight / 2f, placement.top + placement.height / 2f, 0.01f)
    }
}
