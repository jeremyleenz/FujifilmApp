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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.fieldcamera.app.ExposureDial
import com.fieldcamera.app.ExposureSetting
import com.fieldcamera.app.FocusLock
import com.fieldcamera.app.R
import kotlin.coroutines.resume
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
    latest: Asset?,
    onGallery: () -> Unit,
    onPicture: (Asset) -> Unit,
    onJpegFallback: () -> Unit,
) {
    val callback by rememberUpdatedState(onPicture)
    val exposureChanged by rememberUpdatedState(onExposureChanged)
    val scope = rememberCoroutineScope()
    val camera = remember(plan) { RawCamera(app, manager, plan, app.assets, initialEv) { callback(it) } }
    DisposableEffect(camera) { onDispose { camera.dispose() } }
    val state by camera.state.collectAsState()
    var surface by remember { mutableStateOf<Surface?>(null) }
    var retry by remember { mutableIntStateOf(0) }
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

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight && maxWidth >= 530.dp) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Finder(
                    plan, rotation, look, camera, state,
                    onSurfaceAvailable = { surface = it },
                    onSurfaceReleased = { if (surface === it) surface = null },
                    retry = { retry++ },
                    onJpegFallback = onJpegFallback,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                ShootingControls(camera, plan, state, exposure, rotation, look, onLook, latest, app, onGallery)
            }
        } else {
            Column(
                Modifier.fillMaxSize().padding(bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Finder(
                    plan, rotation, look, camera, state,
                    onSurfaceAvailable = { surface = it },
                    onSurfaceReleased = { if (surface === it) surface = null },
                    retry = { retry++ },
                    onJpegFallback = onJpegFallback,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                ShootingControls(camera, plan, state, exposure, rotation, look, onLook, latest, app, onGallery)
            }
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
    modifier: Modifier,
) {
    val publishSurface by rememberUpdatedState(onSurfaceAvailable)
    val releaseSurface by rememberUpdatedState(onSurfaceReleased)
    val degrees = plan.rotation(displayRotation)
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
        Box(Modifier.size(width, height)) {
            AndroidView(
                factory = { context ->
                    LookPreviewView(context, plan.preview, { publishSurface(it) }, { releaseSurface(it) })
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
                    if (state.ready && !state.busy) {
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
                }.pointerInput(camera, degrees) {
                    detectTapGestures(
                        onTap = { point -> camera.focus(point.x / size.width, point.y / size.height, degrees) },
                        onLongPress = { point ->
                            camera.focus(point.x / size.width, point.y / size.height, degrees, lock = true)
                        },
                    )
                }
            )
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

@Composable
internal fun LookPicker(look: Look, onLook: (Look) -> Unit, enabled: Boolean = true) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Look.entries.forEach { item ->
            FilterChip(selected = item == look, enabled = enabled, onClick = { onLook(item) }, label = { Text(item.label) })
        }
    }
}

@Composable
private fun ShootingControls(
    camera: RawCamera, plan: CameraPlan, state: CameraState, exposure: ExposureSetting?, displayRotation: Int,
    look: Look, onLook: (Look) -> Unit, latest: Asset?, app: RawApp, onGallery: () -> Unit,
) {
    val active = state.canShoot
    val haptics = LocalHapticFeedback.current
    Column(
        Modifier.widthIn(max = 272.dp).fillMaxWidth().padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "RAW · ${plan.raw.width} × ${plan.raw.height}",
            color = Paper.copy(alpha = 0.72f), style = MaterialTheme.typography.labelMedium,
        )
        LookPicker(look, onLook, enabled = !state.busy)
        ExposureDial(exposure, active, camera::setExposure, { camera.setExposure(0) }, Modifier.fillMaxWidth())
        Box(Modifier.fillMaxWidth().height(76.dp)) {
            if (latest == null) {
                TextButton(onClick = onGallery, enabled = !state.busy, modifier = Modifier.align(Alignment.CenterStart)) { Text("Gallery") }
            } else {
                Box(
                    Modifier.align(Alignment.CenterStart).size(53.dp)
                        .clip(MaterialTheme.shapes.small)
                        .clickable(enabled = !state.busy, onClickLabel = "Open gallery", onClick = onGallery),
                ) {
                    Thumbnail(app, latest, Modifier.fillMaxSize(), description = "Latest photo")
                }
            }
            val shutterLabel = if (state.busy) "Saving original DNG" else "Capture RAW photograph"
            Box(
                Modifier.align(Alignment.Center).size(70.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, Paper, CircleShape)
                    .semantics { contentDescription = shutterLabel }
                    .clickable(enabled = active, role = Role.Button) {
                        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                        camera.capture(Recipe(look), plan.rotation(displayRotation))
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (state.busy) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                } else {
                    Box(Modifier.size(57.dp).background(Paper.copy(alpha = if (active) 1f else 0.45f), CircleShape))
                }
            }
        }
    }
}
