package com.autoscan.app.capture

import com.autoscan.app.imaging.Detection
import com.autoscan.app.imaging.PointF
import com.autoscan.app.imaging.Quad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanTriggerTest {

    private val config = ScanTriggerConfig(
        stableFrames = 4,
        minStableMs = 400L,
        cooldownMs = 300L,
        removalFrames = 3
    )

    private fun quad(cx: Float = 160f, cy: Float = 120f, w: Float = 120f, h: Float = 80f): Quad =
        Quad(
            topLeft = PointF(cx - w / 2, cy - h / 2),
            topRight = PointF(cx + w / 2, cy - h / 2),
            bottomRight = PointF(cx + w / 2, cy + h / 2),
            bottomLeft = PointF(cx - w / 2, cy + h / 2)
        )

    private fun detection(cx: Float = 160f, cy: Float = 120f, w: Float = 120f, h: Float = 80f) =
        Detection(quad(cx, cy, w, h), 0.9f)

    private fun ScanTrigger.feed(
        detection: Detection?,
        t: Long
    ): TriggerAction = onFrame(detection, t, 320, 240)

    @Test
    fun steadyItemCapturesExactlyOnce() {
        val trigger = ScanTrigger(config)
        var captures = 0
        for (t in listOf(0L, 110L, 220L, 330L, 440L)) {
            if (trigger.feed(detection(), t) is TriggerAction.Capture) captures++
        }
        assertEquals(1, captures)
        assertEquals(1f, trigger.stableFraction, 0.001f)

        // The same item stays in view: no second picture.
        for (t in listOf(560L, 700L, 900L, 1200L, 2000L)) {
            assertTrue(trigger.feed(detection(), t) is TriggerAction.None)
        }
    }

    @Test
    fun itemThatKeepsMovingIsNotCaptured() {
        val trigger = ScanTrigger(config)
        var captures = 0
        for (i in 0..9) {
            val action = trigger.feed(detection(cx = 100f + i * 20f), i * 110L)
            if (action is TriggerAction.Capture) captures++
        }
        assertEquals(0, captures)
    }

    @Test
    fun smallJitterStillCaptures() {
        val trigger = ScanTrigger(config)
        var captures = 0
        for (i in 0..4) {
            val nudge = if (i % 2 == 0) 2f else -2f
            val action = trigger.feed(detection(cx = 160f + nudge), i * 110L)
            if (action is TriggerAction.Capture) captures++
        }
        assertEquals(1, captures)
    }

    @Test
    fun shortHoldDoesNotCapture() {
        val trigger = ScanTrigger(config)
        var captures = 0
        for (t in listOf(0L, 40L, 80L, 120L, 160L, 200L)) {
            if (trigger.feed(detection(), t) is TriggerAction.Capture) captures++
        }
        assertEquals(0, captures)
    }

    @Test
    fun itemThatLeavesRearmsTheLoop() {
        val trigger = ScanTrigger(config)
        captureOne(trigger)

        // Cooldown ends at 740 ms; the item stays until then.
        trigger.feed(detection(), 760)
        trigger.feed(null, 870)
        trigger.feed(null, 980)
        trigger.feed(null, 1090)

        var captures = 0
        for (t in listOf(1200L, 1310L, 1420L, 1530L, 1640L)) {
            if (trigger.feed(detection(), t) is TriggerAction.Capture) captures++
        }
        assertEquals(1, captures)
    }

    @Test
    fun differentItemDuringRemovalWaitIsCaptured() {
        val trigger = ScanTrigger(config)
        captureOne(trigger)

        trigger.feed(detection(), 760)
        val replaced = detection(cx = 50f, cy = 40f, w = 60f, h = 40f)
        var captures = 0
        for (t in listOf(870L, 980L, 1090L, 1200L, 1310L)) {
            if (trigger.feed(replaced, t) is TriggerAction.Capture) captures++
        }
        assertEquals(1, captures)
    }

    @Test
    fun itemTouchingTheFrameEdgeIsNotCaptured() {
        val trigger = ScanTrigger(config)
        val edgeQuad = Quad(
            PointF(-5f, 40f),
            PointF(120f, 40f),
            PointF(120f, 120f),
            PointF(-5f, 120f)
        )
        for (t in listOf(0L, 110L, 220L, 330L, 440L)) {
            assertTrue(trigger.feed(Detection(edgeQuad, 0.9f), t) is TriggerAction.None)
        }
    }

    @Test
    fun manualCaptureBlocksAutoUntilTheItemLeaves() {
        val trigger = ScanTrigger(config)
        trigger.feed(detection(), 0)
        trigger.feed(detection(), 110)
        trigger.markCaptured()

        var captures = 0
        for (t in listOf(220L, 330L, 440L, 550L, 660L, 770L, 880L, 990L)) {
            if (trigger.feed(detection(), t) is TriggerAction.Capture) captures++
        }
        assertEquals(0, captures)

        trigger.feed(null, 1100)
        trigger.feed(null, 1210)
        trigger.feed(null, 1320)

        for (t in listOf(1430L, 1540L, 1650L, 1760L, 1870L)) {
            if (trigger.feed(detection(), t) is TriggerAction.Capture) captures++
        }
        assertEquals(1, captures)
    }

    @Test
    fun manualCaptureWithoutAnOutlineWaitsForAClearFrame() {
        val trigger = ScanTrigger(config)
        trigger.markCaptured()

        var captures = 0
        for (t in listOf(0L, 110L, 220L, 330L, 440L, 550L)) {
            if (trigger.feed(detection(), t) is TriggerAction.Capture) captures++
        }
        assertEquals(0, captures)

        trigger.feed(null, 660)
        trigger.feed(null, 770)
        trigger.feed(null, 880)

        for (t in listOf(990L, 1100L, 1210L, 1320L, 1430L)) {
            if (trigger.feed(detection(), t) is TriggerAction.Capture) captures++
        }
        assertEquals(1, captures)
    }

    @Test
    fun resetAllowsImmediateNewCapture() {
        val trigger = ScanTrigger(config)
        captureOne(trigger)
        trigger.reset()

        var captures = 0
        for (t in listOf(1000L, 1110L, 1220L, 1330L, 1440L)) {
            if (trigger.feed(detection(), t) is TriggerAction.Capture) captures++
        }
        assertEquals(1, captures)
    }

    @Test
    fun captureCarriesTheDetection() {
        val trigger = ScanTrigger(config)
        var captured: Detection? = null
        for (t in listOf(0L, 110L, 220L, 330L, 440L)) {
            val action = trigger.feed(detection(), t)
            if (action is TriggerAction.Capture) captured = action.detection
        }
        assertTrue(captured != null)
        assertEquals(160f, captured!!.quad.topLeft.x + 60f, 0.01f)
    }

    private fun captureOne(trigger: ScanTrigger) {
        for (t in listOf(0L, 110L, 220L, 330L, 440L)) {
            trigger.feed(detection(), t)
        }
    }
}
