package com.fieldcamera.raw

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fieldcamera.app.CameraAccess
import com.fieldcamera.app.JpegCameraScreen
import com.fieldcamera.app.R
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val Ink = Color(0xff101211)
internal val Paper = Color(0xfff7efdf)
internal val Amber = Color(0xffeac286)

class RawApp : Application() {
    internal val cameraAccess = CameraAccess()
    internal val assets by lazy { AssetStore(File(filesDir, "originals")) }
    internal val renderer by lazy { RawRenderer(File(cacheDir, "renders")) }
    internal val exports by lazy { Exports(contentResolver, File(filesDir, "pending-exports")) }
    internal val capturePreferences by lazy { getSharedPreferences("capture_settings", MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cameraRollQueue = Channel<Asset>(Channel.UNLIMITED)
    private val automaticExport = Mutex()

    override fun onCreate() {
        super.onCreate()
        cacheDir.listFiles().orEmpty().filter { it.name.startsWith("export-") && it.name.endsWith(".jpg") }
            .forEach { it.delete() }
        scope.launch {
            assets.list().asReversed().filter { it.cameraRollPending.isFile }.forEach(::queueCameraRollJpeg)
            for (asset in cameraRollQueue) {
                try {
                    automaticExport.withLock {
                        if (asset.cameraRollPending.isFile && !exports.cameraRollAlreadySaved(asset)) {
                            saveJpeg(asset, asset.captureRecipe, automatic = true)
                        }
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    android.util.Log.w("Velveta", "Camera roll export failed", error)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@RawApp, "RAW saved. Couldn’t save the JPEG to Photos.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    internal fun queueCameraRollJpeg(asset: Asset) {
        cameraRollQueue.trySend(asset)
    }

    internal suspend fun saveJpeg(asset: Asset, recipe: Recipe, automatic: Boolean = false): Pair<Uri, RenderedImage> {
        val temporary = File(cacheDir, "export-${UUID.randomUUID()}.jpg")
        try {
            val rendered = renderer.fullSize(asset, recipe, temporary)
            val uri = withContext(Dispatchers.IO) { exports.jpeg(asset, rendered.file, automatic) }
            return uri to rendered
        } finally {
            temporary.delete()
        }
    }

    internal suspend fun deletePhoto(asset: Asset) {
        automaticExport.withLock {
            withContext(Dispatchers.IO) { assets.delete(asset) }
            renderer.deleteCache(asset)
        }
    }
}

class MainActivity : ComponentActivity() {
    private var permitted by mutableStateOf(false)
    private var blocked by mutableStateOf(false)
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permitted = granted
        blocked = !granted && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        blocked = savedInstanceState?.getBoolean("permissionBlocked") ?: false
        enableEdgeToEdge(
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Amber, onPrimary = Ink, surface = Color(0xff202320), onSurface = Paper,
                    background = Ink, onBackground = Paper,
                ),
            ) {
                FieldScreen(application as RawApp, permitted, blocked) {
                    if (blocked) {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                    } else {
                        cameraPermission.launch(Manifest.permission.CAMERA)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        permitted = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (permitted) blocked = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("permissionBlocked", blocked)
        super.onSaveInstanceState(outState)
    }
}

@Composable
private fun FieldScreen(app: RawApp, permitted: Boolean, blocked: Boolean, requestCamera: () -> Unit) {
    var screen by rememberSaveable { mutableStateOf("camera") }
    var selected by rememberSaveable { mutableStateOf("") }
    var returnTo by rememberSaveable { mutableStateOf("camera") }
    var captureLook by rememberSaveable { mutableStateOf(Look.Daylight.name) }
    var captureEv by rememberSaveable { mutableDoubleStateOf(0.0) }
    var useJpegFallback by rememberSaveable { mutableStateOf(false) }
    var captureSettings by remember { mutableStateOf(CaptureSettings.read(app.capturePreferences)) }

    fun openEditor(asset: Asset) {
        returnTo = screen
        selected = asset.id
        screen = "editor"
    }

    Box(Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing)) {
        when (screen) {
            "gallery" -> {
                BackHandler { screen = "camera" }
                Gallery(app, onBack = { screen = "camera" }, onOpen = ::openEditor)
            }
            "editor" -> {
                val asset = remember(selected) { app.assets.list().firstOrNull { it.id == selected } }
                if (asset == null) {
                    BackHandler { screen = "gallery" }
                    Button(onClick = { screen = "gallery" }, modifier = Modifier.align(Alignment.Center)) {
                        Text("Back to gallery")
                    }
                } else {
                    Editor(app, asset, onBack = { screen = returnTo }, onDeleted = { screen = "gallery" })
                }
            }
            else -> if (permitted) {
                val context = LocalContext.current
                val manager = remember(context) { context.getSystemService(CameraManager::class.java) }
                val plan = remember(manager) { runCatching { rearRawCamera(manager) }.getOrNull() }
                if (plan != null && !useJpegFallback) {
                    var newest by remember { mutableStateOf(app.assets.list().firstOrNull()) }
                    RawCameraScreen(
                        app = app,
                        manager = manager,
                        plan = plan,
                        look = Look.collection.firstOrNull { it.name == captureLook } ?: Look.Daylight,
                        initialEv = captureEv,
                        onExposureChanged = { captureEv = it },
                        onLook = { captureLook = it.name },
                        settings = captureSettings,
                        onSettings = {
                            it.save(app.capturePreferences)
                            captureSettings = it
                        },
                        latest = newest,
                        onGallery = { screen = "gallery" },
                        onPicture = { asset ->
                            newest = asset
                            if (screen == "camera" && captureSettings.openEditor) openEditor(asset)
                        },
                        onJpegFallback = { useJpegFallback = true },
                    )
                } else {
                    JpegCameraScreen(app.cameraAccess, captureEv, { captureEv = it }) { enabled ->
                        JpegFallbackOptions(
                            enabled = enabled,
                            onGallery = { screen = "gallery" },
                            onRetryRaw = if (plan != null) ({ useJpegFallback = false }) else null,
                        )
                    }
                }
            } else {
                Column(Modifier.align(Alignment.Center).padding(24.dp)) {
                    Text(stringResource(R.string.permission_title), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.permission_description), Modifier.padding(top = 10.dp, bottom = 14.dp))
                    Button(onClick = requestCamera) {
                        Text(stringResource(if (blocked) R.string.permission_settings else R.string.permission_allow))
                    }
                    Text("Open RAW gallery", Modifier.clickable { screen = "gallery" }.padding(vertical = 12.dp), color = Amber)
                }
            }
        }
    }
}

@Composable
internal fun JpegFallbackOptions(enabled: Boolean, onGallery: () -> Unit, onRetryRaw: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, enabled = enabled, contentPadding = PaddingValues(2.dp)) {
        Text("JPEG only", style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("JPEG fallback") },
            text = { Text("JPEGs save directly to Photos. RAW editing is unavailable for these shots.") },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text("Close") }
            },
            dismissButton = {
                TextButton(onClick = { open = false; onGallery() }) { Text("RAW gallery") }
                if (onRetryRaw != null) {
                    TextButton(onClick = { open = false; onRetryRaw() }) { Text("Retry RAW") }
                }
            },
        )
    }
}
