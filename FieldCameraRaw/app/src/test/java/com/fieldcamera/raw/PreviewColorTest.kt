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
    fun bothPreviewsPreserveAlpha() {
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
