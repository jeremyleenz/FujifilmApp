package com.fieldcamera.app

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

@Composable
internal fun ExposureDial(
    exposure: ExposureSetting?,
    enabled: Boolean,
    onAdjust: (Int) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scale = exposure?.scale
    val index = exposure?.index ?: 0
    val canAdjust = enabled && scale != null
    val unit = stringResource(R.string.exposure_unit)
    val reading = exposure?.let { formatExposure(it.ev) } ?: "—"
    val label = stringResource(if (scale == null) R.string.exposure_unavailable else R.string.exposure_label)
    val resetLabel = stringResource(R.string.exposure_reset)
    val increaseLabel = stringResource(R.string.exposure_increase)
    val decreaseLabel = stringResource(R.string.exposure_decrease)
    val pixelsPerStep = with(LocalDensity.current) { 18.dp.toPx() }
    var dragPosition by remember(scale) { mutableFloatStateOf(0f) }
    val drag = rememberDraggableState { delta ->
        if (scale != null) {
            val previous = dragPosition.roundToInt()
            dragPosition = (dragPosition + delta / pixelsPerStep)
                .coerceIn(scale.indices.first.toFloat(), scale.indices.last.toFloat())
            val next = dragPosition.roundToInt()
            if (next != previous) onAdjust(next)
        }
    }
    val shape = RoundedCornerShape(18.dp)
    val selectedColor = when {
        scale == null -> Paper.copy(alpha = 0.46f)
        index == 0 -> Paper
        else -> Amber
    }

    Column(
        modifier = modifier.clip(shape)
            .background(Black.copy(alpha = 0.9f))
            .border(1.dp, Paper.copy(alpha = 0.18f), shape)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                if (scale != null) {
                    stateDescription = "$reading $unit"
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = scale.evAt(index).toFloat(),
                        range = scale.evAt(scale.indices.first).toFloat()..scale.evAt(scale.indices.last).toFloat(),
                        steps = scale.indices.last - scale.indices.first - 1,
                    )
                    if (canAdjust) {
                        setProgress { requested ->
                            val next = scale.indexForEv(requested.toDouble())
                            if (next == index) {
                                false
                            } else {
                                onAdjust(next)
                                true
                            }
                        }
                        customActions = buildList {
                            if (index < scale.indices.last) {
                                add(CustomAccessibilityAction(increaseLabel) {
                                    onAdjust(index + 1)
                                    true
                                })
                            }
                            if (index > scale.indices.first) {
                                add(CustomAccessibilityAction(decreaseLabel) {
                                    onAdjust(index - 1)
                                    true
                                })
                            }
                        }
                    }
                }
            }
            .clickable(
                enabled = canAdjust,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = resetLabel,
                onClick = onReset,
            )
            .draggable(
                state = drag,
                orientation = Orientation.Horizontal,
                enabled = canAdjust,
                onDragStarted = { dragPosition = index.toFloat() },
            )
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.clearAndSetSemantics {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text(
                reading,
                color = selectedColor,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                fontSize = 22.sp,
                lineHeight = 28.sp,
                maxLines = 1,
            )
            Text(
                unit,
                color = Paper.copy(alpha = 0.64f),
                style = MaterialTheme.typography.labelMedium,
                letterSpacing = 1.sp,
            )
        }
        ExposureTicks(scale, index, selectedColor)
    }
}

@Composable
private fun ExposureTicks(scale: ExposureScale?, index: Int, selectedColor: Color) {
    val position by animateFloatAsState(
        targetValue = index.toFloat(),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "Exposure ticks",
    )
    Canvas(Modifier.fillMaxWidth().height(24.dp)) {
        val centerX = size.width / 2
        val spacing = 14.dp.toPx()
        val baseline = size.height - 4.dp.toPx()
        val first = floor(position - centerX / spacing).toInt()
        val last = ceil(position + centerX / spacing).toInt()
        val ticks = if (scale == null) first..last else
            maxOf(first, scale.indices.first)..minOf(last, scale.indices.last)
        for (tick in ticks) {
            val x = centerX + (tick - position) * spacing
            val fade = ((centerX - abs(x - centerX)) / (2 * spacing)).coerceIn(0f, 1f)
            val major = scale?.isWholeStop(tick) == true
            val height = when {
                tick == 0 -> 13.dp
                major -> 10.dp
                else -> 5.dp
            }.toPx()
            val opacity = when {
                scale == null -> 0.25f
                tick == 0 -> 0.9f
                major -> 0.65f
                else -> 0.42f
            }
            drawLine(Paper.copy(alpha = fade * opacity), Offset(x, baseline - height), Offset(x, baseline), 1.dp.toPx())
        }
        if (scale != null) {
            drawLine(
                selectedColor,
                Offset(centerX, 1.dp.toPx()),
                Offset(centerX, baseline + 2.dp.toPx()),
                strokeWidth = 2.dp.toPx(),
            )
        }
    }
}
