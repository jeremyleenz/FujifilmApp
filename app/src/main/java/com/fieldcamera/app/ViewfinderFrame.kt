package com.fieldcamera.app

import androidx.compose.ui.geometry.Rect
import kotlin.math.min

/** The visible image inside a centered, aspect-fit viewfinder. */
internal fun fittedFrame(
    viewWidth: Int,
    viewHeight: Int,
    frameWidth: Int,
    frameHeight: Int,
): Rect {
    if (viewWidth <= 0 || viewHeight <= 0 || frameWidth <= 0 || frameHeight <= 0) return Rect.Zero

    val scale = min(viewWidth.toFloat() / frameWidth, viewHeight.toFloat() / frameHeight)
    val width = frameWidth * scale
    val height = frameHeight * scale
    val left = (viewWidth - width) / 2
    val top = (viewHeight - height) / 2
    return Rect(left, top, left + width, top + height)
}
