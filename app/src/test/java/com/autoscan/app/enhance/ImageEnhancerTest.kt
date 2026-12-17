package com.autoscan.app.enhance

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageEnhancerTest {

    private fun argb(red: Int, green: Int, blue: Int, alpha: Int = 255): Int =
        (alpha shl 24) or (red shl 16) or (green shl 8) or blue

    private fun channelRed(color: Int) = (color shr 16) and 0xFF

    @Test
    fun allModesKeepSizeAndAlpha() {
        val width = 16
        val height = 12
        val source = IntArray(width * height) { index ->
            argb(
                red = index % 256,
                green = (index * 3) % 256,
                blue = (index * 7) % 256,
                alpha = 0x7F
            )
        }
        for (mode in EnhancementMode.entries) {
            val out = ImageEnhancer.enhance(source, width, height, mode)
            assertEquals(source.size, out.size)
            assertTrue(out.all { (it ushr 24) == 0x7F })
        }
    }

    @Test
    fun grayscaleMakesEveryChannelEqual() {
        val source = intArrayOf(argb(200, 40, 90), argb(30, 180, 220))
        val out = ImageEnhancer.enhance(source, 2, 1, EnhancementMode.GRAYSCALE)
        for (color in out) {
            val red = (color shr 16) and 0xFF
            val green = (color shr 8) and 0xFF
            assertEquals(red, green)
            assertEquals(red, color and 0xFF)
        }
    }

    @Test
    fun blackWhiteOutputHasOnlyBlackOrWhite() {
        val width = 40
        val height = 40
        val source = IntArray(width * height) { index ->
            val row = index / width
            if (row in 18..22) argb(50, 50, 50) else argb(210, 210, 210)
        }
        val out = ImageEnhancer.enhance(source, width, height, EnhancementMode.BLACK_WHITE)
        assertTrue(out.all { it and 0xFF == 0 || it and 0xFF == 255 })
    }

    @Test
    fun blackWhiteKeepsTextDarkAndPaperWhite() {
        val width = 64
        val height = 64
        val source = IntArray(width * height) { index ->
            val row = index / width
            if (row in 20..24) argb(50, 50, 50) else argb(210, 210, 210)
        }
        val out = ImageEnhancer.enhance(source, width, height, EnhancementMode.BLACK_WHITE)
        assertEquals(0, channelRed(out[22 * width + 32]))
        assertEquals(255, channelRed(out[10 * width + 32]))
    }

    @Test
    fun flatGrayDoesNotExplode() {
        val source = IntArray(64 * 64) { argb(128, 128, 128) }
        for (mode in listOf(EnhancementMode.COLOR, EnhancementMode.GRAYSCALE)) {
            val out = ImageEnhancer.enhance(source, 64, 64, mode)
            val red = channelRed(out[32 * 64 + 32])
            assertTrue("mode=$mode red=$red", red in 118..138)
        }
    }

    @Test
    fun shadowedPageGetsMoreEven() {
        val width = 64
        val height = 64
        val source = IntArray(width * height) { index ->
            val x = index % width
            val row = index / width
            val paper = if (x < width / 2) 200 else 120
            if (row in 30..34) argb(60, 60, 60) else argb(paper, paper, paper)
        }
        val out = ImageEnhancer.enhance(source, width, height, EnhancementMode.COLOR)

        fun medianPaper(x0: Int, x1: Int): Int {
            val values = ArrayList<Int>()
            for (y in 10..19) {
                for (x in x0..x1) values.add(channelRed(out[y * width + x]))
            }
            return values.sorted()[values.size / 2]
        }

        val left = medianPaper(8, 20)
        val right = medianPaper(44, 56)
        assertTrue("left=$left right=$right", kotlin.math.abs(left - right) < 35)
    }

    @Test
    fun grayscaleContrastStretchExpandsNarrowRange() {
        val source = IntArray(40 * 40) { index ->
            val value = 100 + (index % 41)
            val clamped = value.coerceAtMost(140)
            argb(clamped, clamped, clamped)
        }
        val out = ImageEnhancer.enhance(source, 40, 40, EnhancementMode.GRAYSCALE)
        val values = out.map { channelRed(it) }
        assertTrue((values.max() - values.min()) > 200)
    }

    @Test
    fun emptyOrMismatchedInputIsSafe() {
        assertArrayEquals(
            IntArray(0),
            ImageEnhancer.enhance(IntArray(0), 0, 0, EnhancementMode.COLOR)
        )
        assertArrayEquals(
            IntArray(0),
            ImageEnhancer.enhance(IntArray(5), 10, 10, EnhancementMode.GRAYSCALE)
        )
    }

    @Test
    fun colorDoesNotFlipTonesInsideADarkPanel() {
        val width = 100
        val height = 100
        val source = IntArray(width * height) { argb(220, 220, 220) }
        for (y in 20..79) {
            for (x in 10..89) source[y * width + x] = argb(45, 45, 45)
        }
        for (y in 45..54) {
            for (x in 45..54) source[y * width + x] = argb(150, 150, 150)
        }

        val out = ImageEnhancer.enhance(source, width, height, EnhancementMode.COLOR)
        val paperFar = channelRed(out[8 * width + 50])
        val paperNear = channelRed(out[16 * width + 50])
        val panel = channelRed(out[30 * width + 30])
        val gray = channelRed(out[50 * width + 50])

        assertTrue("paperFar=$paperFar paperNear=$paperNear", paperFar >= 210 && paperNear >= 210)
        assertTrue("panel=$panel", panel <= 90)
        assertTrue("paper=$paperFar gray=$gray", gray < paperFar - 60)
    }

    @Test
    fun colorOnlyBrightensAndKeepsInkDark() {
        val width = 96
        val height = 96
        val source = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            val paper = if (x < width / 2) 230 else 130
            if (y in 40..44) argb(40, 40, 40) else argb(paper, paper, paper)
        }
        val out = ImageEnhancer.enhance(source, width, height, EnhancementMode.COLOR)

        for (index in source.indices) {
            val before = source[index]
            val after = out[index]
            for (shift in intArrayOf(16, 8, 0)) {
                val from = (before shr shift) and 0xFF
                val to = (after shr shift) and 0xFF
                assertTrue("channel $shift at $index: $from -> $to", to >= from)
            }
        }

        val shadowPaper = channelRed(out[10 * width + 80])
        assertTrue("shadowPaper=$shadowPaper", shadowPaper > 160)
        assertEquals(40, channelRed(out[42 * width + 80]))
        assertEquals(40, channelRed(out[42 * width + 20]))
    }

    @Test
    fun colorHighlightWhitensBrightPaperAndLeavesInkAlone() {
        val width = 96
        val height = 96
        val source = IntArray(width * height) { index ->
            val y = index / width
            if (y in 44..48) argb(40, 40, 40) else argb(200, 195, 190)
        }

        val out = ImageEnhancer.enhance(source, width, height, EnhancementMode.COLOR)
        val paper = channelRed(out[10 * width + 48])
        val ink = out[46 * width + 48]

        assertTrue("paper=$paper", paper > 215)
        assertEquals(40, channelRed(ink))
        assertEquals(40, (ink shr 8) and 0xFF)
        assertEquals(40, ink and 0xFF)
    }

    @Test
    fun colorHighlightDoesNotWashOutNearWhitePaper() {
        val width = 64
        val height = 64
        val source = IntArray(width * height) { argb(240, 234, 228) }

        val out = ImageEnhancer.enhance(source, width, height, EnhancementMode.COLOR)
        val paper = out[32 * width + 32]
        val red = channelRed(paper)
        val green = (paper shr 8) and 0xFF
        val blue = paper and 0xFF

        assertTrue("red=$red green=$green blue=$blue", red < 255)
        assertTrue("red=$red green=$green blue=$blue", red > green && green > blue)
    }

    @Test
    fun blackWhiteKeepsDimPaperWhiteInShadow() {
        val width = 96
        val height = 96
        val source = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            val paper = if (x < width / 2) 225 else 80
            if (y in 44..48) argb(35, 35, 35) else argb(paper, paper, paper)
        }
        val out = ImageEnhancer.enhance(source, width, height, EnhancementMode.BLACK_WHITE)
        assertEquals(255, channelRed(out[10 * width + 80]))
        assertEquals(0, channelRed(out[46 * width + 80]))
        assertEquals(255, channelRed(out[10 * width + 20]))
        assertEquals(0, channelRed(out[46 * width + 20]))
    }

    @Test
    fun blackWhiteKeepsLargeDarkAreasDark() {
        val width = 64
        val height = 64
        val source = IntArray(width * height) { argb(225, 225, 225) }
        for (y in 20..43) {
            for (x in 10..53) source[y * width + x] = argb(40, 40, 40)
        }
        for (y in 30..34) {
            for (x in 14..49) source[y * width + x] = argb(230, 230, 230)
        }

        val out = ImageEnhancer.enhance(source, width, height, EnhancementMode.BLACK_WHITE)
        assertEquals(0, channelRed(out[22 * width + 30]))
        assertEquals(255, channelRed(out[32 * width + 30]))
        assertEquals(255, channelRed(out[5 * width + 30]))
    }

    @Test
    fun colorModeKeepsColoredInkColored() {
        val width = 32
        val height = 32
        val source = IntArray(width * height) { argb(230, 215, 195) }
        for (y in 14..18) {
            for (x in 8..20) {
                source[y * width + x] = argb(200, 30, 30)
            }
        }
        val out = ImageEnhancer.enhance(source, width, height, EnhancementMode.COLOR)
        val ink = out[16 * width + 14]
        val red = (ink shr 16) and 0xFF
        val green = (ink shr 8) and 0xFF
        val blue = ink and 0xFF
        assertTrue("red=$red green=$green blue=$blue", red > green && red > blue)
    }
}
