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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File

internal val Ink = Color(0xff101211)
internal val Paper = Color(0xfff7efdf)
internal val Amber = Color(0xffeac286)

class RawApp : Application() {
    internal val assets by lazy { AssetStore(File(filesDir, "originals")) }
    internal val renderer by lazy { RawRenderer(File(cacheDir, "renders")) }
    internal val exports by lazy { Exports(contentResolver, File(filesDir, "pending-exports")) }

    override fun onCreate() {
        super.onCreate()
        cacheDir.listFiles().orEmpty().filter { it.name.startsWith("export-") && it.name.endsWith(".jpg") }
            .forEach { it.delete() }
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
    var captureLook by rememberSaveable { mutableStateOf(Look.Natural.name) }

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
                if (plan != null) {
                    val newest = remember { app.assets.list().firstOrNull() }
                    CameraScreen(
                        app, manager, plan, Look.valueOf(captureLook), { captureLook = it.name },
                        newest, { screen = "gallery" }, ::openEditor,
                    )
                } else {
                    Column(Modifier.align(Alignment.Center).padding(24.dp)) {
                        Text("RAW capture unavailable", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Android did not expose a compatible rear RAW sensor. You can still open saved photographs.",
                            Modifier.padding(top = 10.dp, bottom = 14.dp), color = Paper,
                        )
                        Button(onClick = { screen = "gallery" }) { Text("Open gallery") }
                    }
                }
            } else {
                Column(Modifier.align(Alignment.Center).padding(24.dp)) {
                    Text("Camera access", style = MaterialTheme.typography.titleLarge)
                    Text("Allow camera access to take RAW photos.", Modifier.padding(top = 10.dp, bottom = 14.dp))
                    Button(onClick = requestCamera) { Text(if (blocked) "Open settings" else "Allow camera") }
                    Text("Open gallery", Modifier.clickable { screen = "gallery" }.padding(vertical = 12.dp), color = Amber)
                }
            }
        }
    }
}
