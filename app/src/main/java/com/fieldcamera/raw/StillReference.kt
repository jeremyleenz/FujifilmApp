package com.fieldcamera.raw

import android.graphics.ImageFormat
import android.hardware.DataSpace
import android.media.Image
import android.os.Build
import java.nio.ByteBuffer
import kotlin.math.pow
import kotlin.math.roundToInt

internal enum class ReferenceStatus(val description: String) {
    Matched("Calibrated from the matching camera frame"),
    Unavailable("Camera reference stream unavailable"),
    Missing("Matching camera frame did not arrive"),
    Rejected("Camera could not deliver the reference frame"),
    Unusable("Matching camera frame could not be measured"),
}

/** All access is on the Camera2 handler. Only summary statistics survive image closure. */
internal class StillReference {
    private var requested = false
    private var rejected = false
    private var latest: Sample? = null

    data class Sample(val timestamp: Long, val stats: FinderStats?)

    fun request() {
        requested = true
    }

    fun reject() {
        rejected = true
        latest = null
    }

    fun offer(timestamp: Long, stats: FinderStats?) {
        if (!requested || rejected || timestamp <= 0) return
        if (timestamp >= (latest?.timestamp ?: 0L)) latest = Sample(timestamp, stats)
    }

    fun matching(timestamp: Long): Sample? = latest?.takeIf { it.timestamp == timestamp }

    fun shouldWait(timestamp: Long): Boolean =
        requested && !rejected && matching(timestamp) == null && (latest?.timestamp ?: 0L) < timestamp

    fun status(timestamp: Long): ReferenceStatus = when {
        rejected -> ReferenceStatus.Rejected
        !requested -> ReferenceStatus.Unavailable
        matching(timestamp) == null -> ReferenceStatus.Missing
        matching(timestamp)?.stats == null -> ReferenceStatus.Unusable
        else -> ReferenceStatus.Matched
    }
}

private const val SampleEdge = 64

/** A strided plane view works for both planar and interleaved 4:2:0 layouts. */
internal class YuvPlane(private val buffer: ByteBuffer, private val rowStride: Int, private val pixelStride: Int) {
    private val offset = buffer.position()
    fun at(x: Int, y: Int): Int = buffer.get(offset + y * rowStride + x * pixelStride).toInt() and 255
}

internal enum class YuvTransfer {
    SRGB, BT709, Linear;

    val toSrgb: IntArray by lazy {
        IntArray(256) { code ->
            if (this == SRGB) {
                code
            } else {
                val value = code / 255f
                val linear = if (this == BT709) {
                    if (value < 0.081f) value / 4.5f else ((value + 0.099f) / 1.099f).pow(1f / 0.45f)
                } else {
                    value
                }
                val encoded = if (linear <= 0.0031308f) {
                    linear * 12.92f
                } else {
                    1.055f * linear.pow(1f / 2.4f) - 0.055f
                }
                (255 * encoded).roundToInt().coerceIn(0, 255)
            }
        }
    }
}

internal class YuvEncoding(
    private val redWeight: Float = 0.299f,
    private val blueWeight: Float = 0.114f,
    private val limitedRange: Boolean = false,
    transfer: YuvTransfer = YuvTransfer.SRGB,
) {
    private val toSrgb = transfer.toSrgb
    private val greenWeight = 1f - redWeight - blueWeight

    fun argb(y: Int, u: Int, v: Int): Int {
        val luma = if (limitedRange) (y - 16) * (255f / 219f) else y.toFloat()
        val chromaScale = if (limitedRange) 255f / 224f else 1f
        val cb = (u - 128) * chromaScale
        val cr = (v - 128) * chromaScale
        val r = luma + 2f * (1f - redWeight) * cr
        val b = luma + 2f * (1f - blueWeight) * cb
        val g = (luma - redWeight * r - blueWeight * b) / greenWeight
        return (255 shl 24) or (r.toByteCode() shl 16) or (g.toByteCode() shl 8) or b.toByteCode()
    }

    private fun Float.toByteCode() = toSrgb[roundToInt().coerceIn(0, 255)]

    companion object {
        fun from(image: Image): YuvEncoding? {
            if (Build.VERSION.SDK_INT < 33) return YuvEncoding()
            return when (image.dataSpace) {
                // Use Android's camera JPEG convention when no dataspace is tagged.
                DataSpace.DATASPACE_UNKNOWN -> YuvEncoding()
                DataSpace.DATASPACE_JFIF -> YuvEncoding(transfer = YuvTransfer.BT709)
                DataSpace.DATASPACE_BT601_525, DataSpace.DATASPACE_BT601_625 ->
                    YuvEncoding(limitedRange = true, transfer = YuvTransfer.BT709)
                DataSpace.DATASPACE_BT709 ->
                    YuvEncoding(0.2126f, 0.0722f, limitedRange = true, transfer = YuvTransfer.BT709)
                DataSpace.DATASPACE_SRGB -> YuvEncoding(0.2126f, 0.0722f)
                DataSpace.DATASPACE_SRGB_LINEAR ->
                    YuvEncoding(0.2126f, 0.0722f, transfer = YuvTransfer.Linear)
                else -> null
            }
        }
    }
}

internal fun sampleReference(image: Image): FinderStats? {
    if (image.format != ImageFormat.YUV_420_888 || image.planes.size != 3) return null
    val crop = image.cropRect
    if (crop.isEmpty) return null
    val (y, u, v) = image.planes.map { YuvPlane(it.buffer, it.rowStride, it.pixelStride) }
    val encoding = YuvEncoding.from(image) ?: return null
    val pixels = IntArray(SampleEdge * SampleEdge) { index ->
        val x = crop.left + (2 * (index % SampleEdge) + 1) * crop.width() / (2 * SampleEdge)
        val row = crop.top + (2 * (index / SampleEdge) + 1) * crop.height() / (2 * SampleEdge)
        encoding.argb(y.at(x, row), u.at(x / 2, row / 2), v.at(x / 2, row / 2))
    }
    return finderStats(pixels)
}
