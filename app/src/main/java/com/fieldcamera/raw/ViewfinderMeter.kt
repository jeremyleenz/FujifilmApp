package com.fieldcamera.raw

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import androidx.core.graphics.createBitmap
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class FinderStats(
    val levels: List<Int>,
    val neutralBalance: List<Int>,
    val channelLevels: List<Int> = emptyList(),
    val regions: List<Int> = emptyList(),
)

// Match the ungraded texture the user composed with. A still YUV stream can have
// a different transfer function and tone map even for the same sensor exposure.
internal fun chooseReference(before: FinderStats?, paired: FinderStats?, settled: Boolean): FinderStats? {
    if (!settled || before == null) return paired
    // Ignore stale pre-shutter measurements after a large scene/exposure change.
    if (paired != null && kotlin.math.abs(before.levels[4] - paired.levels[4]) > 40) return paired
    return before
}

// Channel-major sRGB quantiles. Keep in sync with FinderCurve in the native renderer.
private val percentiles = intArrayOf(1, 3, 5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 97, 99)

internal fun validChannelLevels(values: List<Int>): List<Int> = values.takeIf {
    it.size == 3 * percentiles.size && it.all { code -> code in 0..255 } &&
        it.chunked(percentiles.size).all { channel -> channel.zipWithNext().all { (a, b) -> a <= b } }
}.orEmpty()

private fun channelLevels(pixels: IntArray): List<Int> = buildList {
    for (shift in intArrayOf(16, 8, 0)) {
        val channel = IntArray(pixels.size) { (pixels[it] ushr shift) and 255 }
        channel.sort()
        for (p in percentiles) add(channel[p * channel.size / 100])
    }
}

/** Copy only around the shutter. The repeating preview stays on the GPU. */
internal class ViewfinderMeter {
    private val main = Handler(Looper.getMainLooper())
    class Shot internal constructor() {
        @Volatile var before: FinderStats? = null
            internal set
    }

    fun shutter(target: Surface): Shot = Shot().also { shot ->
        copy(target) { shot.before = it }
    }

    private fun copy(target: Surface, onReading: (FinderStats?) -> Unit) {
        if (!target.isValid) return
        val size = 128
        val bitmap = createBitmap(size, size)
        try {
            PixelCopy.request(target, bitmap, { status ->
                try {
                    if (status == PixelCopy.SUCCESS) {
                        val pixels = IntArray(size * size)
                        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
                        onReading(finderStats(pixels))
                    }
                } finally {
                    bitmap.recycle()
                }
            }, main)
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
        }
    }
}

private val linearSrgb = FloatArray(256) { code ->
    val channel = code / 255f
    if (channel <= 0.04045f) channel / 12.92f else ((channel + 0.055f) / 1.055f).pow(2.4f)
}

internal fun finderStats(pixels: IntArray): FinderStats? {
    val levels = brightnessDeciles(pixels)
    if (levels.isEmpty()) return null
    var red = 0.0
    var blue = 0.0
    var count = 0
    for (pixel in pixels) {
        val g = linearSrgb[pixel ushr 8 and 255]
        if (g !in 0.07f..0.55f) continue
        val r = linearSrgb[pixel ushr 16 and 255] / g
        val b = linearSrgb[pixel and 255] / g
        if (r !in 0.80f..1.25f || b !in 0.80f..1.25f) continue
        red += r
        blue += b
        count++
    }
    val balance = if (count > 0 && count * 16 >= pixels.size) {
        listOf((1000 * red / count).roundToInt(), (1000 * blue / count).roundToInt())
    } else emptyList()
    return FinderStats(levels, balance, channelLevels(pixels), regionalMeans(pixels))
}

// Store one packed RGB mean per region, never the full camera buffer.
// Keep coordinates in stream order. The renderer checks orientation against the DNG.
private const val RegionEdge = 32

internal fun regionalMeans(pixels: IntArray): List<Int> {
    val size = when (pixels.size) {
        64 * 64 -> 64
        128 * 128 -> 128
        else -> return emptyList()
    }
    val step = size / RegionEdge
    val count = step * step
    return List(RegionEdge * RegionEdge) { index ->
        val start = (index / RegionEdge * size + index % RegionEdge) * step
        var r = 0
        var g = 0
        var b = 0
        for (y in 0 until step) for (x in 0 until step) {
            val pixel = pixels[start + y * size + x]
            r += pixel ushr 16 and 255
            g += pixel ushr 8 and 255
            b += pixel and 255
        }
        (((r + count / 2) / count) shl 16) or (((g + count / 2) / count) shl 8) or ((b + count / 2) / count)
    }
}

internal fun readRegions(value: String?): List<Int> {
    if (value == null || value.length != RegionEdge * RegionEdge * 6) return emptyList()
    return value.chunked(6).map { it.toIntOrNull(16) ?: -1 }
        .takeIf { regions -> regions.all { it in 0..0xffffff } }.orEmpty()
}

internal fun brightnessDeciles(pixels: IntArray): List<Int> {
    if (pixels.size < 10) return emptyList()
    val luma = IntArray(pixels.size)
    pixels.forEachIndexed { i, argb ->
        if (argb ushr 24 != 255) return emptyList()
        val r = linearSrgb[argb ushr 16 and 255]
        val g = linearSrgb[argb ushr 8 and 255]
        val b = linearSrgb[argb and 255]
        val linear = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val encoded = if (linear <= 0.0031308f) 12.92f * linear else
            1.055f * linear.pow(1f / 2.4f) - 0.055f
        luma[i] = (255 * encoded).roundToInt()
    }
    luma.sort()
    return validDeciles((1..9).map { luma[it * luma.size / 10] })
}

internal fun validDeciles(levels: List<Int>): List<Int> =
    levels.takeIf {
        it.size == 9 && it.first() >= 0 && it.last() <= 255 &&
            it.zipWithNext().all { (low, high) -> low <= high } && it.last() - it.first() >= 12
    }.orEmpty()
