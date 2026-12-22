package com.fieldcamera.app

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class ExposureScale(
    val indices: IntRange,
    val numerator: Int,
    val denominator: Int,
) {
    init {
        require(0 in indices && numerator > 0 && denominator > 0)
    }

    fun evAt(index: Int): Double = index.toDouble() * numerator / denominator

    fun indexForEv(ev: Double): Int {
        val position = (ev * denominator / numerator).coerceIn(
            indices.first.toDouble(),
            indices.last.toDouble(),
        )
        // Round half steps away from zero on both sides of the dial.
        val magnitude = abs(position).roundToInt()
        return if (position < 0) -magnitude else magnitude
    }

    fun isWholeStop(index: Int): Boolean = index.toLong() * numerator % denominator == 0L
}

internal data class ExposureSetting(
    val scale: ExposureScale,
    val index: Int = 0,
) {
    val ev: Double get() = scale.evAt(index)

    fun adjustedTo(index: Int) = copy(index = index.coerceIn(scale.indices))

    fun reset() = adjustedTo(0)
}

internal fun formatExposure(ev: Double, locale: Locale = Locale.getDefault()): String {
    val magnitude = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 2
    }.format(abs(ev))
    val sign = if (ev < 0) "−" else "+"
    return sign + magnitude
}
