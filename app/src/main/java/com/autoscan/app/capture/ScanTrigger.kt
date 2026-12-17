package com.autoscan.app.capture

import com.autoscan.app.imaging.Detection
import com.autoscan.app.imaging.PointF
import com.autoscan.app.imaging.Quad
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Tuning for the automatic scan loop.
 *
 * Movement and drift values are fractions of the frame diagonal. Time values
 * are milliseconds.
 */
data class ScanTriggerConfig(
    val stableFrames: Int = 5,
    val minStableMs: Long = 550L,
    val maxFrameMove: Float = 0.030f,
    val maxWindowDrift: Float = 0.060f,
    val maxAreaChange: Float = 0.12f,
    val minEdgeMargin: Float = 0.015f,
    val cooldownMs: Long = 1000L,
    val removalFrames: Int = 5,
    val sameItemCenterShift: Float = 0.10f,
    val sameItemMinAreaRatio: Float = 0.70f,
    val sameItemMaxAreaRatio: Float = 1.40f
)

sealed interface TriggerAction {
    data object None : TriggerAction
    data class Capture(val detection: Detection) : TriggerAction
}

/**
 * Decides when one stable item is ready for a picture.
 *
 * The loop is: wait for a stable, fully visible item -> capture once -> wait
 * until that item leaves or is replaced -> wait for the next item. The class is
 * pure Kotlin and confined to the camera analysis thread; reset() may be called
 * from the UI thread.
 */
class ScanTrigger(private val config: ScanTriggerConfig = ScanTriggerConfig()) {

    private enum class Phase { SEARCHING, COOLDOWN, WAIT_REMOVAL }

    private var phase = Phase.SEARCHING
    private var lastQuad: Quad? = null
    private var anchorQuad: Quad? = null
    private var stableFrames = 0
    private var stableSince = 0L
    private var cooldownUntil = 0L
    private var removalFrames = 0
    private var capturedQuad: Quad? = null
    private var lastSeenQuad: Quad? = null
    private var frameWidth = 0
    private var frameHeight = 0

    var stableFraction: Float = 0f
        private set

    @Synchronized
    fun onFrame(
        detection: Detection?,
        timestampMs: Long,
        frameWidth: Int,
        frameHeight: Int
    ): TriggerAction {
        if (frameWidth <= 0 || frameHeight <= 0) return TriggerAction.None
        this.frameWidth = frameWidth
        this.frameHeight = frameHeight
        val quad = detection?.quad
        if (quad != null) lastSeenQuad = quad

        return when (phase) {
            Phase.COOLDOWN -> {
                stableFraction = 0f
                if (timestampMs >= cooldownUntil) {
                    phase = Phase.WAIT_REMOVAL
                    removalFrames = if (quad == null) 1 else 0
                }
                TriggerAction.None
            }

            Phase.WAIT_REMOVAL -> {
                stableFraction = 0f
                if (quad == null) {
                    removalFrames++
                    if (removalFrames >= config.removalFrames) rearm()
                    TriggerAction.None
                } else if (capturedQuad == null) {
                    // A manual capture had no outline to compare with. Wait for
                    // a clear scene instead of risking a second picture.
                    removalFrames = 0
                    TriggerAction.None
                } else if (!sameItem(quad, capturedQuad!!)) {
                    // A new item replaced the old one without an empty frame.
                    phase = Phase.SEARCHING
                    capturedQuad = null
                    stableFrames = 0
                    lastQuad = null
                    anchorQuad = null
                    evaluate(detection, timestampMs)
                } else {
                    removalFrames = 0
                    TriggerAction.None
                }
            }

            Phase.SEARCHING -> evaluate(detection, timestampMs)
        }
    }

    @Synchronized
    fun reset() {
        phase = Phase.SEARCHING
        lastQuad = null
        anchorQuad = null
        stableFrames = 0
        stableSince = 0L
        cooldownUntil = 0L
        removalFrames = 0
        capturedQuad = null
        lastSeenQuad = null
        stableFraction = 0f
    }

    /**
     * A picture was taken by the manual shutter. Hold the automatic loop until
     * the current item leaves, so the same page is not saved twice.
     */
    @Synchronized
    fun markCaptured() {
        phase = Phase.WAIT_REMOVAL
        capturedQuad = lastSeenQuad
        removalFrames = 0
        lastQuad = null
        anchorQuad = null
        stableFrames = 0
        stableFraction = 0f
    }

    private fun evaluate(detection: Detection?, timestampMs: Long): TriggerAction {
        stableFraction = 0f
        if (detection == null) {
            stableFrames = 0
            lastQuad = null
            anchorQuad = null
            return TriggerAction.None
        }

        val quad = detection.quad
        if (!fullyInside(quad)) {
            stableFrames = 0
            lastQuad = null
            anchorQuad = null
            return TriggerAction.None
        }

        val previous = lastQuad
        if (previous == null) {
            stableFrames = 1
            stableSince = timestampMs
            anchorQuad = quad
        } else {
            val moved = maxCornerShift(previous, quad)
            val drift = anchorQuad?.let { maxCornerShift(it, quad) } ?: 0f
            val areaRatio = area(quad) / max(area(previous), 0.001f)
            val steady = moved <= config.maxFrameMove &&
                drift <= config.maxWindowDrift &&
                areaRatio in (1f - config.maxAreaChange)..(1f + config.maxAreaChange)

            if (steady) {
                stableFrames++
            } else {
                stableFrames = 1
                stableSince = timestampMs
                anchorQuad = quad
            }
        }
        lastQuad = quad

        val frameScore = (stableFrames.toFloat() / config.stableFrames).coerceIn(0f, 1f)
        val timeScore =
            ((timestampMs - stableSince).toFloat() / config.minStableMs).coerceIn(0f, 1f)
        stableFraction = minOf(frameScore, timeScore)

        val ready = stableFrames >= config.stableFrames &&
            timestampMs - stableSince >= config.minStableMs
        if (!ready) return TriggerAction.None

        phase = Phase.COOLDOWN
        cooldownUntil = timestampMs + config.cooldownMs
        capturedQuad = quad
        lastQuad = null
        anchorQuad = null
        stableFrames = 0
        stableFraction = 1f
        return TriggerAction.Capture(detection)
    }

    private fun rearm() {
        phase = Phase.SEARCHING
        removalFrames = 0
        capturedQuad = null
        lastSeenQuad = null
        lastQuad = null
        anchorQuad = null
        stableFrames = 0
    }

    private fun fullyInside(quad: Quad): Boolean {
        val marginX = frameWidth * config.minEdgeMargin
        val marginY = frameHeight * config.minEdgeMargin
        return quad.points.all {
            it.x in marginX..(frameWidth - marginX) &&
                it.y in marginY..(frameHeight - marginY)
        }
    }

    private fun sameItem(a: Quad, b: Quad): Boolean {
        val centerA = center(a)
        val centerB = center(b)
        val diagonal = hypot(frameWidth.toDouble(), frameHeight.toDouble()).toFloat()
        val shift = distance(centerA, centerB) / max(diagonal, 0.001f)
        val ratio = area(a) / max(area(b), 0.001f)
        return shift <= config.sameItemCenterShift &&
            ratio in config.sameItemMinAreaRatio..config.sameItemMaxAreaRatio
    }

    private fun maxCornerShift(a: Quad, b: Quad): Float {
        val diagonal = max(hypot(frameWidth.toDouble(), frameHeight.toDouble()).toFloat(), 0.001f)
        var largest = 0f
        val pointsA = a.points
        val pointsB = b.points
        for (i in 0 until 4) {
            largest = max(largest, distance(pointsA[i], pointsB[i]))
        }
        return largest / diagonal
    }

    private fun center(quad: Quad): PointF = PointF(
        (quad.topLeft.x + quad.topRight.x + quad.bottomRight.x + quad.bottomLeft.x) / 4f,
        (quad.topLeft.y + quad.topRight.y + quad.bottomRight.y + quad.bottomLeft.y) / 4f
    )

    private fun area(quad: Quad): Float {
        val points = quad.points
        var sum = 0.0
        for (i in 0 until 4) {
            val a = points[i]
            val b = points[(i + 1) % 4]
            sum += a.x.toDouble() * b.y - b.x.toDouble() * a.y
        }
        return (abs(sum) * 0.5).toFloat()
    }

    private fun distance(a: PointF, b: PointF): Float =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

    private val Quad.points: List<PointF>
        get() = listOf(topLeft, topRight, bottomRight, bottomLeft)
}
