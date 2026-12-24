package com.fieldcamera.raw

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

internal data class CaptureSettings(
    val saveJpeg: Boolean = true,
    val openEditor: Boolean = false,
) {
    fun save(preferences: SharedPreferences) = preferences.edit {
        putBoolean("save_jpeg", saveJpeg)
        putBoolean("open_editor", openEditor)
    }

    companion object {
        fun read(preferences: SharedPreferences) = CaptureSettings(
            saveJpeg = preferences.getBoolean("save_jpeg", true),
            openEditor = preferences.getBoolean("open_editor", false),
        )
    }
}

@Composable
internal fun CaptureSettingsDialog(
    settings: CaptureSettings,
    onSettings: (CaptureSettings) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Capture settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CaptureSwitch("Save JPEG to Photos", settings.saveJpeg) {
                    onSettings(settings.copy(saveJpeg = it))
                }
                CaptureSwitch("Open editor after capture", settings.openEditor) {
                    onSettings(settings.copy(openEditor = it))
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
    )
}

@Composable
private fun CaptureSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}
