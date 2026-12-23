package com.fieldcamera.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun CaptureLayout(
    viewfinder: @Composable (Modifier) -> Unit,
    exposure: ExposureSetting?,
    enabled: Boolean,
    busy: Boolean,
    onAdjust: (Int) -> Unit,
    onReset: () -> Unit,
    shutterLabel: String,
    onCapture: () -> Unit,
    gallery: @Composable () -> Unit,
    options: @Composable () -> Unit,
) {
    val controls = @Composable {
        Column(Modifier.widthIn(max = 428.dp).fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
            ExposureDial(exposure, enabled, onAdjust, onReset, Modifier.fillMaxWidth())
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 104.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { gallery() }
                Shutter(enabled, busy, shutterLabel, onCapture)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { options() }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight && maxWidth >= 520.dp) {
            val panelWidth = (maxWidth * 0.36f).coerceIn(264.dp, 320.dp)
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                viewfinder(Modifier.weight(1f).fillMaxHeight())
                Box(Modifier.width(panelWidth)) { controls() }
            }
        } else {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                viewfinder(Modifier.weight(1f).fillMaxWidth())
                controls()
            }
        }
    }
}

@Composable
private fun Shutter(enabled: Boolean, busy: Boolean, label: String, onClick: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, label = "Shutter press")
    val color = Paper.copy(alpha = if (enabled || busy) 1f else 0.45f)
    Box(
        Modifier.size(80.dp)
            .clip(CircleShape)
            .border(2.dp, color, CircleShape)
            .semantics { contentDescription = label }
            .clickable(
                enabled = enabled, role = Role.Button, interactionSource = interactions,
                indication = null, onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(66.dp).scale(scale).background(color, CircleShape))
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp), color = Black,
                trackColor = Color.Transparent, strokeWidth = 2.dp,
            )
        }
    }
}
