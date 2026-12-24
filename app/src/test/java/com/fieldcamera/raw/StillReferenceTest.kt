package com.fieldcamera.raw

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StillReferenceTest {
    private val stats = FinderStats((20..180 step 20).toList(), listOf(1020, 980))

    @Test
    fun acceptsOnlyTheSameExposureWhenReferenceArrivesLate() {
        val reference = StillReference()
        reference.request()
        reference.offer(100, stats)
        assertTrue(reference.shouldWait(200))
        assertNull(reference.matching(200))
        reference.offer(200, stats)
        reference.offer(100, null)
        assertFalse(reference.shouldWait(200))
        assertEquals(stats, reference.matching(200)?.stats)
        assertEquals(ReferenceStatus.Matched, reference.status(200))
    }

    @Test
    fun reportsReferenceFailuresWithoutMakingTheRawCaptureWaitIndefinitely() {
        val reference = StillReference()
        assertFalse(reference.shouldWait(200))
        assertEquals(ReferenceStatus.Unavailable, reference.status(200))
        reference.request()
        assertEquals(ReferenceStatus.Missing, reference.status(200))
        reference.offer(200, null)
        assertFalse(reference.shouldWait(200))
        assertEquals(ReferenceStatus.Unusable, reference.status(200))
        reference.reject()
        reference.offer(200, stats)
        assertFalse(reference.shouldWait(200))
        assertNull(reference.matching(200))
        assertEquals(ReferenceStatus.Rejected, reference.status(200))
    }

    @Test
    fun samplesPaddedAndInterleavedPlanesUsingTheirStrides() {
        val buffer = ByteBuffer.wrap(byteArrayOf(27, 10, 3, 20, 4, 50, 30, 5, 40, 6))
        buffer.position(1)
        val plane = YuvPlane(buffer, rowStride = 5, pixelStride = 2)
        assertEquals(10, plane.at(0, 0))
        assertEquals(20, plane.at(1, 0))
        assertEquals(30, plane.at(0, 1))
        assertEquals(40, plane.at(1, 1))
        assertEquals(1, buffer.position())
    }

    @Test
    fun convertsTaggedVideoTransferToSrgbBeforeMeasuringBrightness() {
        val video = YuvEncoding(transfer = YuvTransfer.BT709)
        val srgb = YuvEncoding()
        assertTrue((video.argb(64, 128, 128) and 255) > (srgb.argb(64, 128, 128) and 255))
    }

    @Test
    fun decodesFullAndLimitedRangeWithoutTintingNeutralValues() {
        val full = YuvEncoding()
        val limited = YuvEncoding(limitedRange = true)
        assertEquals(0xff000000.toInt(), full.argb(0, 128, 128))
        assertEquals(0xff000000.toInt(), limited.argb(16, 128, 128))
        assertEquals(0xffffffff.toInt(), limited.argb(235, 128, 128))
        assertEquals(0xff808080.toInt(), full.argb(128, 128, 128))
        assertEquals(0xfffe0000.toInt(), full.argb(76, 85, 255))
    }
}
