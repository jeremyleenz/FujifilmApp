package com.fieldcamera.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewfinderMeterTest {
    @Test
    fun decilesIgnoreOrientationAndOutliers() {
        val ramp = IntArray(100) { (255 shl 24) or (it * 0x010101) }
        ramp[99] = -1
        assertEquals((10..90 step 10).toList(), brightnessDeciles(ramp.reversedArray()))
        assertEquals(listOf(76, 76, 127, 127, 127, 220, 220, 220, 220),
            brightnessDeciles(IntArray(10) {
                (255 shl 24) or when (it) {
                    in 0..2 -> 0x0000ff
                    in 3..5 -> 0xff0000
                    else -> 0x00ff00
                }
            }))
    }

    @Test
    fun neutralBalanceRequiresEnoughNeutralMidtones() {
        val gray = IntArray(100) { i -> (255 shl 24) or ((60 + i) * 0x010101) }
        assertEquals(listOf(1000, 1000), finderStats(gray)?.neutralBalance)
        val saturated = IntArray(100) { i -> (255 shl 24) or ((110 + i) shl 16) }
        assertTrue(finderStats(saturated)?.neutralBalance.orEmpty().isEmpty())
    }

    @Test
    fun referenceMeasuresRedGreenAndBlueIndependentlyIncludingShadows() {
        val pixels = IntArray(100) { (255 shl 24) or (it shl 16) or ((it + 10) shl 8) or (199 - it) }
        val stats = requireNotNull(finderStats(pixels))
        val ranks = listOf(1, 3, 5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 97, 99)
        assertEquals(ranks + ranks.map { it + 10 } + ranks.map { it + 100 }, stats.channelLevels)
        assertEquals(stats, finderStats(pixels.reversedArray()))
        assertTrue(validChannelLevels(stats.channelLevels.drop(1)).isEmpty())
        assertTrue(validChannelLevels(stats.channelLevels.reversed()).isEmpty())
        assertTrue(validChannelLevels(stats.channelLevels.dropLast(1) + 256).isEmpty())
    }

    @Test
    fun prefersSettledLiveTextureUnlessTheSceneChanged() {
        val before = requireNotNull(finderStats(IntArray(100) { (255 shl 24) or (it * 0x010101) }))
        val paired = requireNotNull(finderStats(IntArray(100) { (255 shl 24) or ((it + 20) * 0x010101) }))
        val changed = requireNotNull(finderStats(IntArray(100) { (255 shl 24) or ((it + 80) * 0x010101) }))
        assertEquals(before, chooseReference(before, paired, true))
        assertEquals(paired, chooseReference(before, paired, false))
        assertEquals(changed, chooseReference(before, changed, true))
        assertEquals(paired, chooseReference(null, paired, true))
        assertEquals(null, chooseReference(before, null, false))
    }

    @Test
    fun regionMeansRetainPositionAndRejectMalformedData() {
        for (edge in listOf(64, 128)) {
            val step = edge / 32
            val pixels = IntArray(edge * edge) { i ->
                val x = i % edge
                val y = i / edge
                (255 shl 24) or ((x / step) shl 16) or ((y / step) shl 8) or (if (x % 2 == 0) 10 else 50)
            }
            val regions = requireNotNull(finderStats(pixels)).regions
            assertEquals(1024, regions.size)
            assertEquals(0x03051e, regions[5 * 32 + 3])
            assertEquals(0x1f1f1e, regions.last())
        }
        assertTrue(readRegions("abcdef").isEmpty())
        assertTrue(readRegions("abcdef".repeat(1023) + "abcdeg").isEmpty())
        assertTrue(readRegions(null).isEmpty())
    }

    @Test
    fun blankOrInvalidMeasurementsAreDiscarded() {
        assertTrue(brightnessDeciles(IntArray(100)).isEmpty())
        assertTrue(brightnessDeciles(IntArray(100) { -1 }).isEmpty())
        assertTrue(validDeciles((1..9).toList()).isEmpty())
        assertTrue(validDeciles(listOf(2, 4, 30, 21, 60, 80, 100, 125, 140)).isEmpty())
        assertTrue(validDeciles(listOf(2, 4, 6, 8, 60, 80, 100, 125, 256)).isEmpty())
    }
}
