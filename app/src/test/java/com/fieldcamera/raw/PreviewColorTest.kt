package com.fieldcamera.raw

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewColorTest {
    @Test
    fun switchingToMutedReducesColourSeparationAndWarmsMidGrey() {
        val natural = previewColorMatrix(Look.Natural)
        val muted = previewColorMatrix(Look.Muted)
        val naturalRed = apply(natural, 210f, 90f, 80f)
        val mutedRed = apply(muted, 210f, 90f, 80f)
        assertTrue(mutedRed[0] - mutedRed[2] < naturalRed[0] - naturalRed[2])

        val naturalGray = apply(natural, 128f, 128f, 128f)
        val mutedGray = apply(muted, 128f, 128f, 128f)
        assertTrue(abs(naturalGray[0] - naturalGray[2]) < 2f)
        assertTrue(mutedGray[0] - mutedGray[2] > naturalGray[0] - naturalGray[2])
        assertTrue(mutedGray[1] < naturalGray[1])
    }

    @Test
    fun warmSeparatesRedAndBlueAndMonochromeHasEqualChannels() {
        val warm = apply(previewColorMatrix(Look.Warm), 128f, 128f, 128f)
        val muted = apply(previewColorMatrix(Look.Muted), 128f, 128f, 128f)
        assertTrue(warm[0] > muted[0] && warm[2] < muted[2])
        val mono = previewColorMatrix(Look.Monochrome)
        val red = apply(mono, 255f, 0f, 0f)
        val blue = apply(mono, 0f, 0f, 255f)
        assertTrue(red[0] > blue[0])
        for (pixel in listOf(red, blue)) {
            assertTrue(pixel[0] == pixel[1] && pixel[1] == pixel[2])
        }
    }

    @Test
    fun finderCollectionMatchesNativeProfilesAndHasDistinctFallbacks() {
        assertEquals(Look.Daylight, Recipe().look)
        assertEquals(listOf("daylight", "marigold", "linen", "postcard", "slate", "alpine", "silver"),
            Look.collection.map { it.id })
        assertEquals((4..10).toList(), Look.collection.map { it.nativeId })
        assertEquals(7, Look.collection.map { previewColorMatrix(it).toList() }.distinct().size)
        val silver = apply(previewColorMatrix(Look.Silver), 180f, 100f, 50f)
        assertTrue(silver.all { it == silver.first() })
        val sun = apply(previewColorMatrix(Look.Marigold), 150f, 150f, 150f)
        assertTrue(sun[0] > sun[1] && sun[1] > sun[2])
        val shadow = apply(previewColorMatrix(Look.Slate), 40f, 40f, 40f)
        assertTrue(shadow[0] < shadow[2])
    }

    @Test
    fun allPreviewsPreserveAlpha() {
        for (look in Look.entries) {
            val matrix = previewColorMatrix(look)
            assertEquals(listOf(0f, 0f, 0f, 1f, 0f), matrix.slice(15..19))
        }
    }

    private fun apply(matrix: FloatArray, red: Float, green: Float, blue: Float) =
        FloatArray(3) { channel ->
            val row = channel * 5
            matrix[row] * red + matrix[row + 1] * green + matrix[row + 2] * blue + matrix[row + 4]
        }
}
