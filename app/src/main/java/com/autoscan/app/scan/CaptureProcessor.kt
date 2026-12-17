package com.autoscan.app.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.autoscan.app.enhance.EnhancementMode
import com.autoscan.app.enhance.ImageEnhancer
import com.autoscan.app.imaging.Detection
import com.autoscan.app.imaging.DocumentDetector
import com.autoscan.app.imaging.GrayImage
import com.autoscan.app.imaging.PerspectiveCorrector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns one camera JPEG into one gallery scan: decode, upright rotation, item
 * detection, perspective crop, then save. Runs off the main thread.
 */
class CaptureProcessor(private val context: Context) {

    suspend fun process(
        jpeg: File,
        mode: EnhancementMode = EnhancementMode.COLOR
    ): ScanOutcome = withContext(Dispatchers.IO) {
        var decoded: Bitmap? = null
        var cropped: Bitmap? = null
        var enhancedBitmap: Bitmap? = null
        try {
            decoded = decode(jpeg) ?: return@withContext ScanOutcome.Failure(
                "Could not read the photo."
            )

            val analysis = analyze(decoded)
            val detection = analysis.detection
            if (detection != null && detection.confidence >= MIN_CONFIDENCE) {
                cropped = crop(decoded, detection, analysis.width, analysis.height)
            }

            val base = cropped ?: decoded
            enhancedBitmap = enhance(base, mode)
            val finalBitmap = enhancedBitmap ?: base
            val uri = ImageStore.save(context, finalBitmap)
                ?: return@withContext ScanOutcome.Failure("Could not save to the gallery.")

            ScanOutcome.Success(
                uri = uri,
                thumbnail = thumbnail(finalBitmap),
                cropped = cropped != null,
                width = finalBitmap.width,
                height = finalBitmap.height
            )
        } catch (t: Throwable) {
            ScanOutcome.Failure(t.message ?: "Could not process the photo.")
        } finally {
            if (enhancedBitmap != null && enhancedBitmap !== cropped && enhancedBitmap !== decoded) {
                enhancedBitmap.recycle()
            }
            if (cropped != null && cropped !== decoded) cropped.recycle()
            decoded?.recycle()
        }
    }

    private fun enhance(source: Bitmap, mode: EnhancementMode): Bitmap? {
        if (source.width < 1 || source.height < 1) return null
        val width = source.width
        val height = source.height
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)
        val enhanced = ImageEnhancer.enhance(pixels, width, height, mode)
        if (enhanced.size != pixels.size) return null
        return Bitmap.createBitmap(enhanced, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun decode(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null

        val rotation = runCatching {
            ExifInterface(file.absolutePath).rotationDegrees
        }.getOrDefault(0)
        if (rotation % 360 == 0) return raw

        return try {
            val upright = Bitmap.createBitmap(
                raw, 0, 0, raw.width, raw.height,
                Matrix().apply { postRotate(rotation.toFloat()) },
                true
            )
            if (upright !== raw) raw.recycle()
            upright
        } catch (t: Throwable) {
            raw
        }
    }

    private data class Analysis(
        val detection: Detection?,
        val width: Int,
        val height: Int
    )

    private fun analyze(source: Bitmap): Analysis {
        if (source.width < 8 || source.height < 8) return Analysis(null, 0, 0)
        val width = min(ANALYSIS_WIDTH, source.width)
        val height = max(8, (source.height.toDouble() * width / source.width).roundToInt())

        val small = Bitmap.createScaledBitmap(source, width, height, true)
        return try {
            val pixels = IntArray(width * height)
            small.getPixels(pixels, 0, width, 0, 0, width, height)
            val gray = ByteArray(pixels.size)
            for (i in pixels.indices) {
                val color = pixels[i]
                val red = (color shr 16) and 0xFF
                val green = (color shr 8) and 0xFF
                val blue = color and 0xFF
                gray[i] = ((red * 77 + green * 150 + blue * 29) shr 8).toByte()
            }
            Analysis(
                detection = DocumentDetector.detect(GrayImage(width, height, gray)),
                width = width,
                height = height
            )
        } finally {
            if (small !== source) small.recycle()
        }
    }

    private fun crop(
        source: Bitmap,
        detection: Detection,
        analysisWidth: Int,
        analysisHeight: Int
    ): Bitmap? {
        val quad = ScanGeometry.scaleQuad(
            detection.quad,
            analysisWidth,
            analysisHeight,
            source.width,
            source.height
        )
        if (!ScanGeometry.isCropUsable(quad)) return null
        val size = ScanGeometry.outputSizeFor(quad)
        if (size.width < 2 || size.height < 2) return null

        val sourcePixels = IntArray(source.width * source.height)
        source.getPixels(sourcePixels, 0, source.width, 0, 0, source.width, source.height)
        val warped = PerspectiveCorrector.warpPixels(
            source = sourcePixels,
            srcWidth = source.width,
            srcHeight = source.height,
            quad = quad,
            outWidth = size.width,
            outHeight = size.height
        )
        if (warped.size != size.width * size.height) return null
        return Bitmap.createBitmap(warped, size.width, size.height, Bitmap.Config.ARGB_8888)
    }

    private fun thumbnail(source: Bitmap): Bitmap {
        val longest = max(source.width, source.height)
        if (longest <= THUMBNAIL_SIDE) return source.copy(Bitmap.Config.ARGB_8888, false)

        val scale = THUMBNAIL_SIDE.toFloat() / longest
        val width = max(1, (source.width * scale).roundToInt())
        val height = max(1, (source.height * scale).roundToInt())
        val scaled = Bitmap.createScaledBitmap(source, width, height, true)
        return if (scaled === source) source.copy(Bitmap.Config.ARGB_8888, false) else scaled
    }

    private companion object {
        const val MAX_SIDE = 2400
        const val ANALYSIS_WIDTH = 320
        const val THUMBNAIL_SIDE = 160
        const val MIN_CONFIDENCE = 0.5f
    }
}
