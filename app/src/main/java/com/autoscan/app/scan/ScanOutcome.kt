package com.autoscan.app.scan

import android.graphics.Bitmap
import android.net.Uri

sealed interface ScanOutcome {
    data class Success(
        val uri: Uri,
        val thumbnail: Bitmap,
        val cropped: Boolean,
        val width: Int,
        val height: Int
    ) : ScanOutcome

    data class Failure(val message: String) : ScanOutcome
}
