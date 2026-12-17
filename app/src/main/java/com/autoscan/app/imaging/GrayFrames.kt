package com.autoscan.app.imaging

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Converts a camera Y (luma) plane into an upright, downscaled GrayImage.
 *
 * Pure Kotlin so the rotation and sampling rules can be unit tested. The YUV
 * plane is landscape sensor data; rotationDegrees is the clockwise rotation
 * that makes it upright for the preview.
 */
object GrayFrames {

    fun fromLuma(
        luma: ByteArray,
        rowStride: Int,
        pixelStride: Int,
        srcWidth: Int,
        srcHeight: Int,
        rotationDegrees: Int,
        outWidth: Int
    ): GrayImage {
        if (srcWidth < 1 || srcHeight < 1 || rowStride < 1 || pixelStride < 1 ||
            outWidth < 1 || luma.isEmpty()
        ) {
            return GrayImage(1, 1, byteArrayOf(0))
        }

        val rotation = ((rotationDegrees % 360) + 360) % 360
        val rotatedWidth: Int
        val rotatedHeight: Int
        if (rotation == 90 || rotation == 270) {
            rotatedWidth = srcHeight
            rotatedHeight = srcWidth
        } else {
            rotatedWidth = srcWidth
            rotatedHeight = srcHeight
        }

        val width = outWidth.coerceIn(1, rotatedWidth)
        val height = max(1, (rotatedHeight * width.toDouble() / rotatedWidth).roundToInt())
        val out = ByteArray(width * height)

        for (y in 0 until height) {
            val v = (y + 0.5) / height
            for (x in 0 until width) {
                val u = (x + 0.5) / width
                val sourceX: Double
                val sourceY: Double
                when (rotation) {
                    90 -> {
                        sourceX = v * srcWidth - 0.5
                        sourceY = srcHeight - 0.5 - u * srcHeight
                    }
                    180 -> {
                        sourceX = srcWidth - 0.5 - u * srcWidth
                        sourceY = srcHeight - 0.5 - v * srcHeight
                    }
                    270 -> {
                        sourceX = srcWidth - 0.5 - v * srcWidth
                        sourceY = u * srcHeight - 0.5
                    }
                    else -> {
                        sourceX = u * srcWidth - 0.5
                        sourceY = v * srcHeight - 0.5
                    }
                }
                val sx = sourceX.roundToInt().coerceIn(0, srcWidth - 1)
                val sy = sourceY.roundToInt().coerceIn(0, srcHeight - 1)
                val index = sy * rowStride + sx * pixelStride
                out[y * width + x] = if (index in luma.indices) luma[index] else 0
            }
        }
        return GrayImage(width, height, out)
    }
}
