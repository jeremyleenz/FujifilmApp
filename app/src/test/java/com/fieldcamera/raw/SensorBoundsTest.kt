package com.fieldcamera.raw

import org.junit.Assert.assertEquals
import org.junit.Test

class SensorBoundsTest {
    @Test
    fun finderAspectIsCenteredInsideTheReportedCrop() {
        val full = SensorBounds(20, 12, 4020, 3012)
        assertEquals(FullSensor, finderCrop(full, full, 4.0 / 3.0))
        assertEquals(SensorBounds(0, 125_000, 1_000_000, 875_000),
            finderCrop(full, full, 16.0 / 9.0))
        val zoomed = SensorBounds(420, 312, 3620, 2712)
        assertEquals(SensorBounds(100_000, 100_000, 900_000, 900_000),
            finderCrop(full, zoomed, 4.0 / 3.0))
    }

    @Test
    fun missingOrMalformedMetadataKeepsTheEntireImage() {
        assertEquals(FullSensor, SensorBounds.read(null))
        assertEquals(FullSensor, SensorBounds.read("3,4,1,0"))
        assertEquals(FullSensor, SensorBounds.read("0,0,1000001,1000000"))
    }
}
