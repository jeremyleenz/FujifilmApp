package com.fieldcamera.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewfinderFrameTest {
    @Test
    fun portraitFrameIgnoresTouchesAboveAndBelowTheImage() {
        val frame = fittedFrame(360, 720, 3000, 4000)

        assertEquals(Rect(0f, 120f, 360f, 600f), frame)
        assertTrue(Offset(2f, 122f) in frame)
        assertFalse(Offset(180f, 119f) in frame)
        assertFalse(Offset(180f, 601f) in frame)
    }

    @Test
    fun landscapeFrameIgnoresTouchesToEitherSideOfTheImage() {
        val frame = fittedFrame(720, 360, 4000, 3000)

        assertEquals(Rect(120f, 0f, 600f, 360f), frame)
        assertTrue(Offset(599f, 2f) in frame)
        assertFalse(Offset(119f, 180f) in frame)
        assertFalse(Offset(601f, 180f) in frame)
    }

    @Test
    fun missingDimensionsLeaveNoMeteringArea() {
        val frame = fittedFrame(360, 720, 0, 4000)

        assertEquals(Rect.Zero, frame)
        assertFalse(Offset.Zero in frame)
    }
}
