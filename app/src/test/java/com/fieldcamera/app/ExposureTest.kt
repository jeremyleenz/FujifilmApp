package com.fieldcamera.app

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposureTest {
    private val thirds = ExposureScale(-9..6, 1, 3)

    @Test
    fun mapsCameraIndicesToSignedStops() {
        assertEquals(-1.0 / 3.0, thirds.evAt(-1), 1e-9)
        assertEquals(2.0 / 3.0, thirds.evAt(2), 1e-9)
        assertEquals(-3.0, thirds.evAt(thirds.indices.first), 1e-9)
        assertEquals(2.0, thirds.evAt(thirds.indices.last), 1e-9)
    }

    @Test
    fun roundTripsEverySupportedIndex() {
        val scales = listOf(thirds, ExposureScale(-4..10, 1, 2), ExposureScale(-3..3, 2, 3))
        for (scale in scales) {
            for (index in scale.indices) {
                assertEquals(index, scale.indexForEv(scale.evAt(index)))
            }
        }
    }

    @Test
    fun roundsAndClampsToTheReportedAsymmetricRange() {
        val halves = ExposureScale(-4..6, 1, 2)
        assertEquals(1, halves.indexForEv(0.25))
        assertEquals(-1, halves.indexForEv(-0.25))
        assertEquals(0, halves.indexForEv(0.24))
        assertEquals(0, halves.indexForEv(-0.24))
        assertEquals(thirds.indices.first, thirds.indexForEv(-10.0))
        assertEquals(thirds.indices.last, thirds.indexForEv(10.0))
        assertEquals(6, ExposureSetting(thirds).adjustedTo(100).index)
        assertEquals(-9, ExposureSetting(thirds).adjustedTo(-100).index)
    }

    @Test
    fun resetsToZeroFromEitherDirection() {
        val neutral = ExposureSetting(thirds)
        assertEquals(neutral, neutral.adjustedTo(5).reset())
        assertEquals(neutral, neutral.adjustedTo(-7).reset())
        assertEquals(neutral, neutral.reset())
        assertEquals(0.0, neutral.reset().ev, 0.0)
    }

    @Test
    fun readoutKeepsTheSignAndShowsNonDecimalSteps() {
        assertEquals("+0.0", formatExposure(thirds.evAt(0), Locale.US))
        assertEquals("+0.33", formatExposure(thirds.evAt(1), Locale.US))
        assertEquals("−0.67", formatExposure(thirds.evAt(-2), Locale.US))
        assertEquals("+0,5", formatExposure(0.5, Locale.FRANCE))
    }

    @Test
    fun marksWholeStopsUsingTheExactCameraIncrement() {
        assertTrue(thirds.isWholeStop(0))
        assertTrue(thirds.isWholeStop(-6))
        assertTrue(thirds.isWholeStop(3))
        assertFalse(thirds.isWholeStop(4))
        assertTrue(ExposureScale(-12..12, 1, 6).isWholeStop(6))
    }
}
