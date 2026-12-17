package com.autoscan.app.pdf

import kotlin.math.max
import kotlin.math.min

data class PagePlacement(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
)

/**
 * Places one scan on a PDF page, centered and scaled to fit the margins.
 * Pure Kotlin so the layout is unit testable.
 */
object PdfLayout {

    fun fit(
        imageWidth: Int,
        imageHeight: Int,
        pageWidth: Int,
        pageHeight: Int,
        margin: Float
    ): PagePlacement {
        val safeMargin = margin.coerceAtLeast(0f)
        val availableWidth = max(1f, pageWidth - 2f * safeMargin)
        val availableHeight = max(1f, pageHeight - 2f * safeMargin)
        if (imageWidth <= 0 || imageHeight <= 0 || pageWidth <= 0 || pageHeight <= 0) {
            return PagePlacement(
                left = pageWidth / 2f - availableWidth / 2f,
                top = pageHeight / 2f - availableHeight / 2f,
                width = availableWidth,
                height = availableHeight
            )
        }

        val scale = min(
            availableWidth / imageWidth.toFloat(),
            availableHeight / imageHeight.toFloat()
        )
        val width = imageWidth * scale
        val height = imageHeight * scale
        return PagePlacement(
            left = (pageWidth - width) / 2f,
            top = (pageHeight - height) / 2f,
            width = width,
            height = height
        )
    }
}
