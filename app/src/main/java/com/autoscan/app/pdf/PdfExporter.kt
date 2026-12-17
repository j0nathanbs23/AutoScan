package com.autoscan.app.pdf

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * Builds one PDF from the scans of this session and saves it to
 * Download/AutoScan. Runs off the main thread.
 */
object PdfExporter {

    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 28f
    private const val MAX_SOURCE_SIDE = 1600

    suspend fun export(context: Context, uris: List<Uri>): Uri? = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext null
        val document = PdfDocument()
        try {
            for (uri in uris) {
                val bitmap = decode(context, uri) ?: continue
                try {
                    val page = document.startPage(
                        PdfDocument.PageInfo.Builder(
                            PAGE_WIDTH,
                            PAGE_HEIGHT,
                            document.pages.size + 1
                        ).create()
                    )
                    page.canvas.drawColor(Color.WHITE)
                    val placement = PdfLayout.fit(
                        bitmap.width,
                        bitmap.height,
                        PAGE_WIDTH,
                        PAGE_HEIGHT,
                        MARGIN
                    )
                    val destination = RectF(
                        placement.left,
                        placement.top,
                        placement.left + placement.width,
                        placement.top + placement.height
                    )
                    page.canvas.drawBitmap(
                        bitmap,
                        null,
                        destination,
                        Paint(Paint.FILTER_BITMAP_FLAG)
                    )
                    document.finishPage(page)
                } finally {
                    bitmap.recycle()
                }
            }
            if (document.pages.isEmpty()) return@withContext null
            save(context, document)
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { document.close() }
        }
    }

    private fun decode(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        }.getOrNull() ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_SOURCE_SIDE) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }.getOrNull()
    }

    private fun save(context: Context, document: PdfDocument): Uri? {
        val resolver = context.contentResolver
        val name = "AutoScan_${timestamp()}.pdf"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOWNLOADS}/AutoScan"
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull()
            ?: return null

        return try {
            val stream = resolver.openOutputStream(uri)
                ?: throw IOException("No output stream")
            stream.use { document.writeTo(it) }
            val cleared = resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null
            )
            if (cleared <= 0) throw IOException("Could not publish the PDF")
            uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}
