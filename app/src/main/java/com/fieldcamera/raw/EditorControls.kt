package com.fieldcamera.raw

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fieldcamera.app.formatExposure
import kotlin.math.roundToInt

@Composable
internal fun EditorLayout(
    toolbar: @Composable () -> Unit,
    photo: @Composable () -> Unit,
    controls: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight && maxWidth >= 520.dp) {
            val panelWidth = (maxWidth * 0.46f).coerceIn(304.dp, 408.dp)
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) { photo() }
                Column(
                    Modifier.width(panelWidth).fillMaxHeight(),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    toolbar()
                    Box(Modifier.weight(1f), contentAlignment = Alignment.BottomCenter) { controls() }
                }
            }
        } else {
            val panelHeight = maxHeight * 0.42f
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                toolbar()
                Box(Modifier.weight(1f).fillMaxWidth()) { photo() }
                Box(Modifier.widthIn(max = 500.dp).fillMaxWidth().heightIn(max = panelHeight)) {
                    controls()
                }
            }
        }
    }
}

@Composable
private fun LookOption(look: Look, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) {
        if (selected) requester.bringIntoView()
    }
    Box(
        Modifier.bringIntoViewRequester(requester).heightIn(min = 48.dp)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp)
            .background(if (selected) Amber.copy(alpha = 0.14f) else Color.Transparent, MaterialTheme.shapes.small),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            look.label, Modifier.padding(horizontal = 12.dp), maxLines = 1,
            color = if (selected) Amber else Paper, style = MaterialTheme.typography.labelLarge,
        )
    }
}

private enum class Tool(val label: String) {
    Strength("Strength"),
    ColourTone("Colour & tone"),
    Exposure("Exposure"),
}

@Composable
internal fun EditorControls(
    draft: Recipe,
    enabled: Boolean,
    comparing: Boolean,
    onCompare: (Boolean) -> Unit,
    onEdit: (Recipe) -> Unit,
) {
    var tool by rememberSaveable { mutableStateOf(Tool.Strength) }
    val editable = enabled && !comparing
    Column(
        Modifier.fillMaxWidth().heightIn(max = 244.dp).padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup()) {
                if (draft.look.legacy) {
                    LookOption(draft.look, selected = true, enabled = false) {}
                }
                Look.collection.forEach { look ->
                    LookOption(look, draft.look == look, editable) {
                        onEdit(draft.withStyle(look = look))
                    }
                }
            }
            Box(Modifier.width(76.dp), contentAlignment = Alignment.CenterEnd) {
                HoldToCompareButton(enabled, comparing, onCompare)
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f).padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
            when (tool) {
                Tool.Strength -> AdjustmentSlider(
                    label = "Look strength", value = draft.strength, range = 0f..1f,
                    reading = "${(draft.strength * 100).roundToInt()}%",
                    start = "Base", end = "Full", enabled = editable,
                ) { onEdit(draft.withStyle(strength = it)) }
                Tool.ColourTone -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (draft.strength == 0f && draft.lookVersion >= 4) {
                        Text(
                            "Raise Strength above 0% to see colour and tone",
                            color = Amber, style = MaterialTheme.typography.labelMedium,
                            textAlign = TextAlign.Center,
                        )
                    }
                    StylePad(draft, editable) { colour, tone ->
                        onEdit(draft.withStyle(colour = colour, tone = tone))
                    }
                }
                Tool.Exposure -> {
                    val locale = LocalLocale.current.platformLocale
                    val adjustment = formatExposure(draft.editingEv.toDouble(), locale)
                    AdjustmentSlider(
                        label = Tool.Exposure.label, value = draft.editingEv, range = -4f..4f,
                        reading = adjustment, start = "−4", end = "+4", enabled = editable,
                    ) { onEdit(draft.copy(editingEv = it)) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            Tool.entries.forEach { item ->
                val selected = tool == item
                Box(
                    Modifier.weight(if (item == Tool.ColourTone) 1.35f else 1f).heightIn(min = 52.dp)
                        .selectable(selected, enabled = editable, role = Role.Tab) { tool = item },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        item.label, color = if (selected) Amber else Paper.copy(alpha = 0.74f),
                        textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
                    )
                    if (selected) {
                        Box(Modifier.align(Alignment.TopCenter).width(32.dp).height(2.dp).background(Amber))
                    }
                }
            }
        }
    }
}

@Composable
private fun AdjustmentSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    reading: String,
    start: String,
    end: String,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(start, Modifier.align(Alignment.CenterStart), color = Paper.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
            Text(reading, color = Amber, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleLarge)
            Text(end, Modifier.align(Alignment.CenterEnd), color = Paper.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            enabled = enabled,
            valueRange = range,
            colors = SliderDefaults.colors(inactiveTrackColor = Paper.copy(alpha = 0.2f)),
            modifier = Modifier.semantics {
                contentDescription = label
                stateDescription = reading
            },
        )
    }
}

@Composable
private fun HoldToCompareButton(enabled: Boolean, active: Boolean, onActiveChange: (Boolean) -> Unit) {
    val change by rememberUpdatedState(onActiveChange)
    var keyboardHeld by remember { mutableStateOf(false) }
    val tint = if (enabled) Amber else Paper.copy(alpha = 0.38f)
    val shape = MaterialTheme.shapes.extraLarge
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                stateDescription = if (active) "Showing Base" else "Showing edit"
                if (enabled) {
                    onClick(label = if (active) "Show edit" else "Show Base") {
                        change(!active)
                        true
                    }
                } else {
                    disabled()
                }
            }
            .onFocusChanged {
                if (!it.isFocused && keyboardHeld) {
                    keyboardHeld = false
                    change(false)
                }
            }
            .onKeyEvent { event ->
                if (!enabled || (event.key != Key.Enter && event.key != Key.Spacebar)) {
                    false
                } else {
                    keyboardHeld = event.type == KeyEventType.KeyDown
                    change(keyboardHeld)
                    true
                }
            }
            .focusable(enabled)
            .pointerInput(enabled) {
                if (enabled) detectTapGestures(onPress = {
                    change(true)
                    try {
                        tryAwaitRelease()
                    } finally {
                        change(false)
                    }
                })
            }
            .padding(vertical = 4.dp)
            .background(if (active) Amber.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surface, shape)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("Hold to compare", color = tint, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
    }
}

@Composable
private fun StylePad(recipe: Recipe, enabled: Boolean, onAdjust: (Float, Float) -> Unit) {
    val adjust by rememberUpdatedState(onAdjust)
    val locale = LocalLocale.current.platformLocale
    val shape = MaterialTheme.shapes.medium
    val mono = recipe.look.monochrome
    val gradient = Brush.horizontalGradient(
        if (mono) listOf(Color(0xFF1C2635), Color(0xFF242424), Color(0xFF422827))
        else listOf(Color(0xFF22313E), Color(0xFF242624), Color(0xFF403125)),
    )
    Box(
        Modifier.fillMaxSize().clip(shape).background(gradient)
            .border(1.dp, Paper.copy(alpha = 0.14f), shape)
            .semantics(mergeDescendants = true) {
                contentDescription = "Colour and tone"
                stateDescription = String.format(locale, "Colour %+.1f, tone %+.1f", recipe.colour, recipe.tone)
                if (enabled) customActions = listOf(
                    CustomAccessibilityAction(if (mono) "Lighten reds" else "Warmer") { adjust((recipe.colour + 0.1f).coerceAtMost(1f), recipe.tone); true },
                    CustomAccessibilityAction(if (mono) "Lighten blues" else "Cooler") { adjust((recipe.colour - 0.1f).coerceAtLeast(-1f), recipe.tone); true },
                    CustomAccessibilityAction("More contrast") { adjust(recipe.colour, (recipe.tone + 0.1f).coerceAtMost(1f)); true },
                    CustomAccessibilityAction("Less contrast") { adjust(recipe.colour, (recipe.tone - 0.1f).coerceAtLeast(-1f)); true },
                )
            },
    ) {
        val labelStyle = MaterialTheme.typography.labelSmall
        val labelColor = Paper.copy(alpha = 0.75f)
        Text(if (mono) "Blue" else "Cooler", Modifier.align(Alignment.CenterStart).padding(start = 10.dp), color = labelColor, style = labelStyle)
        Text(if (mono) "Red" else "Warmer", Modifier.align(Alignment.CenterEnd).padding(end = 10.dp), color = labelColor, style = labelStyle)
        Text("Contrast", Modifier.align(Alignment.TopCenter).padding(top = 4.dp), color = labelColor, style = labelStyle)
        Text("Soft", Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp), color = labelColor, style = labelStyle)
        Canvas(
            Modifier.fillMaxSize()
                .pointerInput(enabled) {
                    if (enabled) awaitEachGesture {
                        val inset = 10.dp.toPx()
                        var change = awaitFirstDown()
                        val pointer = change.id
                        while (change.pressed && !change.isConsumed) {
                            val x = (change.position.x - inset) / (size.width - 2 * inset).coerceAtLeast(1f)
                            val y = (change.position.y - inset) / (size.height - 2 * inset).coerceAtLeast(1f)
                            adjust((2 * x - 1).coerceIn(-1f, 1f), (1 - 2 * y).coerceIn(-1f, 1f))
                            change.consume()
                            change = awaitPointerEvent().changes.firstOrNull { it.id == pointer } ?: break
                        }
                    }
                },
        ) {
            val lines = Paper.copy(alpha = 0.25f)
            drawLine(lines, Offset(center.x, 22.dp.toPx()), Offset(center.x, size.height - 22.dp.toPx()))
            drawLine(lines, Offset(54.dp.toPx(), center.y), Offset(size.width - 54.dp.toPx(), center.y))
            val inset = 10.dp.toPx()
            val point = Offset(
                inset + (size.width - 2 * inset) * (recipe.colour + 1f) / 2f,
                inset + (size.height - 2 * inset) * (1f - recipe.tone) / 2f,
            )
            drawCircle(Ink, radius = 9.dp.toPx(), center = point)
            drawCircle(Amber, radius = 7.dp.toPx(), center = point, style = Stroke(3.dp.toPx()))
        }
    }
}
