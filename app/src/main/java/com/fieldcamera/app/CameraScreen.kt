package com.fieldcamera.app

import android.content.Intent
import android.net.Uri
import android.util.Size
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal val Black = Color(0xFF101211)
internal val Paper = Color(0xFFF7EEDD)
internal val Amber = Color(0xFFF1CA8C)

@Composable
internal fun FieldCameraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Paper,
            onPrimary = Black,
            background = Black,
            onBackground = Paper,
            surface = Color(0xFF202320),
            onSurface = Paper,
        ),
        content = content,
    )
}

@Composable
internal fun CameraPermissionScreen(blocked: Boolean, onRequest: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Black).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(
            modifier = Modifier.align(Alignment.Center).widthIn(max = 360.dp).padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.permission_title), color = Paper, style = MaterialTheme.typography.headlineMedium)
            Text(
                stringResource(R.string.permission_description),
                color = Paper.copy(alpha = 0.76f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onRequest) {
                Text(stringResource(if (blocked) R.string.permission_settings else R.string.permission_allow))
            }
        }
    }
}

@Composable
internal fun CameraScreen() {
    val context = LocalContext.current
    var savedEv by rememberSaveable { mutableDoubleStateOf(0.0) }
    val session = remember(context) {
        CameraSession(context.applicationContext, savedEv) { savedEv = it }
    }
    val preview = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }
    var retry by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LifecycleResumeEffect(preview, retry, lifecycleOwner = lifecycleOwner) {
        session.bind(preview, lifecycleOwner)
        onPauseOrDispose { session.unbind() }
    }

    val marker = session.focusMarker
    if (marker?.confirmed != null) {
        LaunchedEffect(marker) {
            delay(950)
            session.dismissFocus(marker)
        }
    }
    val notice = session.notice
    if (notice != null) {
        LaunchedEffect(notice) {
            delay(3_200)
            session.dismissNotice()
        }
    }
    var viewerError by remember { mutableStateOf(false) }
    if (viewerError) {
        LaunchedEffect(Unit) {
            delay(3_200)
            viewerError = false
        }
    }

    val message = notice ?: if (viewerError) R.string.photo_unavailable else null
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Black).windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        val landscape = maxWidth >= 540.dp && maxWidth > maxHeight
        if (landscape) {
            Row(
                modifier = Modifier.fillMaxSize().padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Viewfinder(preview, session, message, { retry++ }, Modifier.weight(1f).fillMaxHeight())
                CameraControls(session, onViewerError = { viewerError = true })
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize().padding(bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Viewfinder(preview, session, message, { retry++ }, Modifier.weight(1f).fillMaxWidth())
                CameraControls(session, onViewerError = { viewerError = true })
            }
        }
    }
}

@Composable
private fun Viewfinder(
    preview: PreviewView,
    session: CameraSession,
    message: Int?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val viewfinderLabel = stringResource(R.string.viewfinder)
    val focusLabel = stringResource(R.string.focus_at_center)
    val lockLabel = stringResource(R.string.focus_lock_at_center)
    val lockStatus = when (session.focusLock) {
        FocusLock.Unlocked -> null
        FocusLock.Locking -> R.string.focus_locking
        FocusLock.Locked -> R.string.focus_locked
        FocusLock.Releasing -> R.string.focus_releasing
        FocusLock.ReleaseFailed -> R.string.focus_release_failed
    }
    Box(modifier.clipToBounds()) {
        AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
        Box(
            Modifier.fillMaxSize().semantics {
                contentDescription = viewfinderLabel
                if (session.ready) {
                    onClick(focusLabel) {
                        session.focusAt(Offset(preview.width / 2f, preview.height / 2f))
                    }
                    onLongClick(lockLabel) {
                        session.focusAt(Offset(preview.width / 2f, preview.height / 2f), lock = true)
                    }
                }
            }.pointerInput(session, haptics) {
                detectTapGestures(
                    onTap = { position -> session.focusAt(position) },
                    onLongPress = { position ->
                        if (session.focusAt(position, lock = true)) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    },
                )
            },
        )
        session.focusMarker?.let { FocusReticle(it) }
        if (lockStatus != null) {
            ViewfinderStatus(
                text = stringResource(lockStatus),
                modifier = Modifier.align(Alignment.TopCenter).padding(12.dp),
                color = if (session.focusLock == FocusLock.Locked) Amber else Paper,
            )
        }
        if (message != null) {
            ViewfinderStatus(
                text = stringResource(message),
                modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
            )
        }
        if (!session.ready) {
            CameraStatus(
                unavailable = session.cameraUnavailable,
                onRetry = onRetry,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

@Composable
private fun ViewfinderStatus(text: String, modifier: Modifier, color: Color = Paper) {
    Surface(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp),
        color = Black.copy(alpha = 0.9f),
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            color = color,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun CameraStatus(unavailable: Boolean, onRetry: () -> Unit, modifier: Modifier) {
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = Black.copy(alpha = 0.94f)) {
        Column(
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!unavailable) {
                CircularProgressIndicator(Modifier.size(23.dp), strokeWidth = 2.dp)
            }
            Text(
                stringResource(if (unavailable) R.string.camera_unavailable else R.string.camera_starting),
                color = Paper,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (unavailable) Button(onClick = onRetry) { Text(stringResource(R.string.camera_retry)) }
        }
    }
}

@Composable
private fun CameraControls(session: CameraSession, onViewerError: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val exposure = session.exposure
    Column(
        modifier = Modifier.widthIn(max = 252.dp).fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ExposureDial(
            exposure = exposure,
            enabled = session.shootingControlsEnabled,
            onAdjust = {
                if (session.setExposureIndex(it)) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
            },
            onReset = {
                if (session.resetExposure()) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Box(Modifier.fillMaxWidth().height(82.dp)) {
            val uri = session.latestPhoto
            if (uri != null) {
                LatestPhoto(uri, Modifier.align(Alignment.CenterStart).padding(start = 4.dp)) {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "image/jpeg")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    if (runCatching { context.startActivity(intent) }.isFailure) onViewerError()
                }
            }

            Shutter(
                enabled = session.shootingControlsEnabled,
                busy = session.shutterBusy,
                modifier = Modifier.align(Alignment.Center),
            ) {
                if (session.capture()) haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
            }
        }
    }
}

@Composable
private fun Shutter(enabled: Boolean, busy: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val label = stringResource(if (busy) R.string.capturing else R.string.capture)
    val alpha by animateFloatAsState(if (enabled) 1f else 0.55f, label = "Shutter availability")
    Box(
        modifier.size(78.dp)
            .clip(CircleShape)
            .border(1.5.dp, Paper.copy(alpha = alpha), CircleShape)
            .semantics { contentDescription = label }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(65.dp).background(Paper.copy(alpha = alpha), CircleShape))
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = Black,
                trackColor = Color.Transparent,
                strokeWidth = 2.dp,
            )
        }
    }
}

@Composable
private fun LatestPhoto(uri: Uri, modifier: Modifier, onClick: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val thumbnail by produceState<ImageBitmap?>(initialValue = null, uri, resolver) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching { resolver.loadThumbnail(uri, Size(180, 180), null).asImageBitmap() }.getOrNull()
        }
    }
    val bitmap = thumbnail ?: return
    val shape = RoundedCornerShape(10.dp)
    Image(
        bitmap = bitmap,
        contentDescription = stringResource(R.string.latest_photo),
        contentScale = ContentScale.Crop,
        modifier = modifier.size(54.dp).clip(shape).border(1.dp, Paper.copy(alpha = 0.45f), shape)
            .clickable(role = Role.Button, onClick = onClick),
    )
}

@Composable
private fun FocusReticle(marker: FocusMarker) {
    val color = when (marker.confirmed) {
        true -> Amber
        false -> Paper.copy(alpha = 0.58f)
        null -> Paper
    }
    Canvas(Modifier.fillMaxSize()) {
        val radius = 22.dp.toPx()
        val arm = 9.dp.toPx()
        val stroke = 1.5.dp.toPx()
        for (horizontal in listOf(-1, 1)) {
            for (vertical in listOf(-1, 1)) {
                val corner = marker.position + Offset(horizontal * radius, vertical * radius)
                val endX = corner - Offset(horizontal * arm, 0f)
                val endY = corner - Offset(0f, vertical * arm)
                drawLine(Color.Black.copy(alpha = 0.6f), corner, endX, stroke + 2.dp.toPx())
                drawLine(Color.Black.copy(alpha = 0.6f), corner, endY, stroke + 2.dp.toPx())
                drawLine(color, corner, endX, stroke)
                drawLine(color, corner, endY, stroke)
            }
        }
    }
}
