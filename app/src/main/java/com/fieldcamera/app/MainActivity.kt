package com.fieldcamera.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    private var cameraAllowed by mutableStateOf(false)
    private var permissionBlocked by mutableStateOf(false)

    private val requestCamera = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        cameraAllowed = granted
        permissionBlocked = !granted && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionBlocked = savedInstanceState?.getBoolean("permissionBlocked") ?: false
        cameraAllowed = hasCameraPermission()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            FieldCameraTheme {
                if (cameraAllowed) {
                    CameraScreen()
                } else {
                    CameraPermissionScreen(permissionBlocked) {
                        if (permissionBlocked) {
                            startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", packageName, null),
                                ),
                            )
                        } else {
                            requestCamera.launch(Manifest.permission.CAMERA)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        cameraAllowed = hasCameraPermission()
        if (cameraAllowed) permissionBlocked = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("permissionBlocked", permissionBlocked)
        super.onSaveInstanceState(outState)
    }

    private fun hasCameraPermission() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
}
