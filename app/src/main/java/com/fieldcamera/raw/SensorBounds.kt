package com.fieldcamera.raw

import kotlin.math.roundToInt

private const val FrameUnits = 1_000_000

internal data class SensorBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val values get() = listOf(left, top, right, bottom)

    companion object {
        fun read(value: String?): SensorBounds {
            val coordinates = value?.split(',')?.map { it.toIntOrNull() ?: -1 } ?: return FullSensor
            if (coordinates.size != 4 || coordinates.any { it !in 0..FrameUnits }) return FullSensor
            val bounds = SensorBounds(coordinates[0], coordinates[1], coordinates[2], coordinates[3])
            return bounds.takeIf { it.width > 0 && it.height > 0 } ?: FullSensor
        }
    }
}

internal val FullSensor = SensorBounds(0, 0, FrameUnits, FrameUnits)

/** The output stream takes a centered slice of Camera2's reported sensor crop. */
internal fun finderCrop(raw: SensorBounds, reported: SensorBounds, aspect: Double): SensorBounds {
    if (raw.width <= 0 || raw.height <= 0 || !aspect.isFinite() || aspect <= 0) return FullSensor
    val left = maxOf(reported.left, raw.left)
    val right = minOf(reported.right, raw.right)
    val top = maxOf(reported.top, raw.top)
    val bottom = minOf(reported.bottom, raw.bottom)
    val width = right - left
    val height = bottom - top
    if (width <= 0 || height <= 0) return FullSensor
    val cropWidth = minOf(width.toDouble(), height * aspect)
    val cropHeight = minOf(height.toDouble(), width / aspect)
    val x = left - raw.left + (width - cropWidth) * 0.5
    val y = top - raw.top + (height - cropHeight) * 0.5
    return SensorBounds(
        (FrameUnits * x / raw.width).roundToInt(),
        (FrameUnits * y / raw.height).roundToInt(),
        (FrameUnits * (x + cropWidth) / raw.width).roundToInt(),
        (FrameUnits * (y + cropHeight) / raw.height).roundToInt(),
    )
}
