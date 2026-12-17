package com.autoscan.app.capture

import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.autoscan.app.imaging.Detection
import com.autoscan.app.imaging.DocumentDetector
import com.autoscan.app.imaging.GrayFrames

data class FrameResult(
    val detection: Detection?,
    val frameWidth: Int,
    val frameHeight: Int,
    val stableFraction: Float,
    val action: TriggerAction
)

/**
 * CameraX analyzer that turns each luma frame into a detection and a trigger
 * decision. Analysis is throttled to keep the phone cool. The callback runs on
 * the analysis thread.
 */
class AutoCaptureAnalyzer(
    private val onResult: (FrameResult) -> Unit
) : ImageAnalysis.Analyzer {

    private val trigger = ScanTrigger()
    private var lastAnalysisMs = 0L

    @Volatile
    private var active = true

    @Volatile
    private var manualCapturePending = false

    override fun analyze(image: ImageProxy) {
        if (!active) {
            image.close()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastAnalysisMs < MIN_INTERVAL_MS) {
            image.close()
            return
        }
        lastAnalysisMs = now

        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val gray = GrayFrames.fromLuma(
                luma = bytes,
                rowStride = plane.rowStride,
                pixelStride = plane.pixelStride,
                srcWidth = image.width,
                srcHeight = image.height,
                rotationDegrees = image.imageInfo.rotationDegrees,
                outWidth = ANALYSIS_WIDTH
            )
            val detection = DocumentDetector.detect(gray)
            if (manualCapturePending) {
                trigger.markCaptured()
                manualCapturePending = false
            }
            val action = trigger.onFrame(detection, now, gray.width, gray.height)
            if (active) {
                onResult(
                    FrameResult(
                        detection = detection,
                        frameWidth = gray.width,
                        frameHeight = gray.height,
                        stableFraction = trigger.stableFraction,
                        action = action
                    )
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Frame analysis failed", t)
        } finally {
            image.close()
        }
    }

    /**
     * Tells the trigger that the manual shutter saved the current item. The
     * next analysis frame stops automatic captures until the item leaves.
     */
    fun notifyManualCapture() {
        manualCapturePending = true
    }

    fun reset() {
        manualCapturePending = false
        trigger.reset()
    }

    fun close() {
        active = false
    }

    private companion object {
        const val ANALYSIS_WIDTH = 320
        const val MIN_INTERVAL_MS = 140L
        const val TAG = "AutoCapture"
    }
}
