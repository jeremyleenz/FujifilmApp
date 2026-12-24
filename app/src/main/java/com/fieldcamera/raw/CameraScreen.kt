package com.fieldcamera.raw

import android.hardware.camera2.CameraManager
import android.view.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.fieldcamera.app.CaptureLayout
import com.fieldcamera.app.ExposureSetting
import com.fieldcamera.app.FocusLock
import com.fieldcamera.app.FocusMarker
import com.fieldcamera.app.FocusReticle
import com.fieldcamera.app.R
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

@Composable
internal fun RawCameraScreen(
    app: RawApp,
    manager: CameraManager,
    plan: CameraPlan,
    look: Look,
    initialEv: Double,
    onExposureChanged: (Double) -> Unit,
    onLook: (Look) -> Unit,
    settings: CaptureSettings,
    onSettings: (CaptureSettings) -> Unit,
    latest: Asset?,
    onGallery: () -> Unit,
    onPicture: (Asset) -> Unit,
    onJpegFallback: () -> Unit,
) {
    val callback by rememberUpdatedState(onPicture)
    val exposureChanged by rememberUpdatedState(onExposureChanged)
    val scope = rememberCoroutineScope()
    val camera = remember(plan) {
        RawCamera(app, manager, plan, app.assets, initialEv) {
            app.queueCameraRollJpeg(it)
            callback(it)
        }
    }
    DisposableEffect(camera) { onDispose { camera.dispose() } }
    val state by camera.state.collectAsState()
    var surface by remember { mutableStateOf<Surface?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    val rotation = LocalView.current.display?.rotation ?: Surface.ROTATION_0
    LifecycleResumeEffect(camera, surface, retry) {
        val binding = surface?.let { currentSurface ->
            scope.launch {
                app.cameraAccess.use(
                    open = { camera.start(currentSurface) },
                    close = { suspendCancellableCoroutine { resume -> camera.stop { resume.resume(Unit) } } },
                )
            }
        }
        onPauseOrDispose { binding?.cancel() }
    }
    val exposureScale = remember(plan) { plan.exposureScale }
    LaunchedEffect(exposureScale, state.exposureIndex, state.ready) {
        if (state.ready && exposureScale != null) exposureChanged(exposureScale.evAt(state.exposureIndex))
    }
    val exposure = exposureScale?.let { ExposureSetting(it, state.exposureIndex) }

    val meter = remember(camera) { ViewfinderMeter() }
    val haptics = LocalHapticFeedback.current
    CaptureLayout(
        viewfinder = { modifier ->
            Finder(
                plan, rotation, look, camera, state,
                onSurfaceAvailable = { surface = it },
                onSurfaceReleased = { if (surface === it) surface = null },
                retry = { retry++ },
                onJpegFallback = onJpegFallback,
                renderer = app.renderer,
                modifier = modifier,
            )
        },
        exposure = exposure,
        enabled = state.canShoot,
        busy = state.busy,
        onAdjust = {
            camera.setExposure(it)
            haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        },
        onReset = {
            camera.setExposure(0)
            if (state.exposureIndex != 0) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        },
        shutterLabel = if (state.busy) "Saving original DNG" else "Capture RAW photograph",
        onCapture = {
            surface?.let { target ->
                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                camera.capture(Recipe(look), plan.rotation(rotation), meter.shutter(target), settings.saveJpeg)
            }
        },
        gallery = {
            if (latest == null) {
                TextButton(onClick = onGallery, enabled = !state.busy, contentPadding = PaddingValues(2.dp)) {
                    Text("Gallery")
                }
            } else {
                val shape = MaterialTheme.shapes.small
                Box(
                    Modifier.size(54.dp).clip(shape).border(1.dp, Paper.copy(alpha = 0.45f), shape)
                        .clickable(enabled = !state.busy, role = Role.Button, onClickLabel = "Open gallery", onClick = onGallery),
                ) {
                    Thumbnail(app, latest, Modifier.fillMaxSize(), description = "Latest photo")
                }
            }
        },
        options = { CaptureLooks(look, !state.busy, onLook, onSettings = { showSettings = true }) },
    )
    if (showSettings) {
        CaptureSettingsDialog(settings, onSettings, onClose = { showSettings = false })
    }
}

@Composable
internal fun CaptureLooks(look: Look, enabled: Boolean, onLook: (Look) -> Unit, onSettings: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier.widthIn(max = 96.dp).fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(Amber.copy(alpha = 0.14f))
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Choose look") { open = true }
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("LOOK  ▾", color = Paper.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
            Text(look.label, color = Amber, style = MaterialTheme.typography.labelLarge)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Look.collection.forEach { item ->
                DropdownMenuItem(
                    modifier = Modifier.semantics { selected = item == look },
                    text = {
                        Column(Modifier.padding(vertical = 5.dp)) {
                            Text(item.label, color = if (item == look) Amber else Paper)
                            Text(item.description, color = Paper.copy(alpha = 0.72f), style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    onClick = {
                        open = false
                        onLook(item)
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Capture settings") },
                onClick = {
                    open = false
                    onSettings()
                },
            )
        }
    }
}

@Composable
private fun Finder(
    plan: CameraPlan,
    displayRotation: Int,
    look: Look,
    camera: RawCamera,
    state: CameraState,
    onSurfaceAvailable: (Surface) -> Unit,
    onSurfaceReleased: (Surface) -> Unit,
    retry: () -> Unit,
    onJpegFallback: () -> Unit,
    renderer: RawRenderer,
    modifier: Modifier,
) {
    val publishSurface by rememberUpdatedState(onSurfaceAvailable)
    val releaseSurface by rememberUpdatedState(onSurfaceReleased)
    val degrees = plan.rotation(displayRotation)
    val haptics = LocalHapticFeedback.current
    val canFocus = state.ready && !state.busy
    var marker by remember(camera, degrees, canFocus) { mutableStateOf<FocusMarker?>(null) }
    LaunchedEffect(marker) {
        if (marker != null) {
            delay(950)
            marker = null
        }
    }
    val focusLabel = stringResource(R.string.focus_at_center)
    val lockLabel = stringResource(R.string.focus_lock_at_center)
    val aspect = if (degrees % 180 == 0) {
        plan.preview.width.toFloat() / plan.preview.height
    } else {
        plan.preview.height.toFloat() / plan.preview.width
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth, maxHeight * aspect)
        val height = width / aspect
        Box(Modifier.size(width, height).clipToBounds()) {
            AndroidView(
                factory = { context ->
                    LookPreviewView(context, plan.preview, renderer,
                        { publishSurface(it) }, { releaseSurface(it) })
                },
                update = { preview ->
                    preview.updateAppearance(look, displayRotation)
                },
                onRelease = { it.releaseCameraSurface() },
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier.fillMaxSize().semantics {
                    contentDescription = "RAW viewfinder"
                    if (canFocus) {
                        onClick(focusLabel) {
                            camera.focus(0.5f, 0.5f, degrees)
                            true
                        }
                        if (plan.supportsFocusLock) {
                            onLongClick(lockLabel) {
                                camera.focus(0.5f, 0.5f, degrees, lock = true)
                                true
                            }
                        }
                    }
                }.pointerInput(camera, degrees, canFocus) {
                    if (canFocus) detectTapGestures(
                        onTap = { point ->
                            marker = FocusMarker(point)
                            camera.focus(point.x / size.width, point.y / size.height, degrees)
                        },
                        onLongPress = { point ->
                            if (plan.supportsFocusLock) {
                                marker = FocusMarker(point)
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                            camera.focus(point.x / size.width, point.y / size.height, degrees, lock = true)
                        },
                    )
                },
            )
            marker?.let { FocusReticle(it) }
        }
        if (state.error != null || !state.ready) {
            Column(
                Modifier.background(Ink.copy(alpha = 0.93f)).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(state.error ?: "Starting RAW camera…", color = Paper, textAlign = TextAlign.Center)
                if (state.error != null && !state.ready) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = retry) { Text("Retry RAW") }
                        TextButton(onClick = onJpegFallback) { Text("Use JPEG fallback") }
                    }
                }
            }
        }
        val focusMessage = state.focusNotice ?: when (state.focusLock) {
            FocusLock.Locking -> R.string.focus_locking
            FocusLock.Locked -> R.string.focus_locked
            else -> null
        }
        if (focusMessage != null && state.ready && state.error == null) {
            Text(
                stringResource(focusMessage),
                Modifier.align(Alignment.TopCenter).padding(8.dp)
                    .background(Ink.copy(alpha = 0.9f), MaterialTheme.shapes.small)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                color = Amber,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}
