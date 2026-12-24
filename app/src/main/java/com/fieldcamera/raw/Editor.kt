package com.fieldcamera.raw

import android.graphics.BitmapFactory
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Preview(val bitmap: ImageBitmap? = null, val error: String? = null, val calibration: Int = 0)

@Composable
private fun rawPreview(app: RawApp, asset: Asset, recipe: Recipe, edge: Int): Preview {
    val preview by produceState(Preview(), asset.id, recipe, edge) {
        try {
            val file = app.renderer.preview(asset, recipe, edge)
            val bitmap = withContext(Dispatchers.IO) {
                checkNotNull(BitmapFactory.decodeFile(file.absolutePath)).asImageBitmap()
            }
            value = Preview(bitmap)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            value = Preview(error = error.message ?: "Could not develop this DNG.")
        }
    }
    return preview
}

@Composable
private fun editorPreview(app: RawApp, asset: Asset, recipe: Recipe, edge: Int): Preview {
    if (edge == 0) return Preview()
    val recipes = remember(asset.id) { MutableStateFlow(recipe) }
    SideEffect { recipes.value = recipe }
    val preview by produceState(Preview(), app.renderer, recipes, edge) {
        try {
            app.renderer.streamEditorPreview(asset, edge, recipes) { bitmap, calibration ->
                value = Preview(bitmap.asImageBitmap(), calibration = calibration)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            value = Preview(error = error.message ?: "Could not develop this DNG.")
        }
    }
    return preview
}

@Composable
internal fun Thumbnail(app: RawApp, asset: Asset, modifier: Modifier, description: String?) {
    val recipe = remember(asset.id) { runCatching { asset.recipe }.getOrDefault(Recipe()) }
    val preview = rawPreview(app, asset, recipe, 192)
    val bitmap = preview.bitmap
    if (bitmap != null) {
        Image(bitmap, description, modifier, contentScale = ContentScale.Crop)
    } else {
        Box(modifier.background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
            Text("DNG", color = Amber, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun Gallery(app: RawApp, onBack: () -> Unit, onOpen: (Asset) -> Unit) {
    val assets = remember { app.assets.list() }
    val locale = LocalLocale.current.platformLocale
    val dateFormat = remember(locale) {
        DateTimeFormatter.ofPattern("d MMM · HH:mm", locale).withZone(ZoneId.systemDefault())
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Camera") }
            Text("Gallery", color = Paper, style = MaterialTheme.typography.titleLarge)
        }
        if (assets.isEmpty()) {
            Text("Your RAW captures will appear here.", color = Paper.copy(alpha = 0.74f), modifier = Modifier.padding(12.dp))
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(assets, key = { it.id }) { asset ->
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(asset) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(15.dp),
                ) {
                    Thumbnail(app, asset, Modifier.size(68.dp), description = "RAW photograph")
                    Column {
                        Text(runCatching { asset.recipe.look.label }.getOrDefault("RAW"), color = Paper)
                        val day = runCatching { dateFormat.format(Instant.ofEpochMilli(asset.metadata.timeMs)) }
                            .getOrDefault("Capture date unavailable")
                        Text(day, color = Paper.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

private val recipeSaver = listSaver<Recipe, Any>(
    save = { listOf(it.look.name, it.lookVersion, it.colour, it.tone, it.strength, it.editingEv) },
    restore = {
        Recipe(Look.valueOf(it[0] as String), it[1] as Int, it[2] as Float, it[3] as Float, it[4] as Float, it[5] as Float)
    },
)

@Composable
internal fun Editor(app: RawApp, asset: Asset, onBack: () -> Unit, onDeleted: () -> Unit) {
    val original = remember(asset.id) { asset.captureRecipe }
    val capture = remember(asset.id) { asset.metadata }
    var draft by rememberSaveable(asset.id, stateSaver = recipeSaver) { mutableStateOf(asset.recipe) }
    var comparing by remember(asset.id) { mutableStateOf(false) }
    var operation by remember { mutableStateOf<String?>(null) }
    val messages = remember(asset.id) { SnackbarHostState() }
    var lastExport by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    var showInfo by remember { mutableStateOf(false) }
    val canCompare = operation == null && !confirmDelete && !showInfo
    val rendering = if (canCompare && comparing) {
        draft.base()
    } else {
        draft
    }
    var previewEdge by remember(asset.id) { mutableIntStateOf(0) }
    val preview = editorPreview(app, asset, rendering, previewEdge)

    LaunchedEffect(canCompare) {
        if (!canCompare) comparing = false
    }

    fun shareExport() {
        val (uri, mime) = lastExport ?: return
        val share = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("Field Camera export", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(share, "Share export"))
    }

    fun notify(message: String, share: Boolean = false) {
        messages.currentSnackbarData?.dismiss()
        scope.launch {
            val result = messages.showSnackbar(message, actionLabel = if (share) "Share" else null)
            if (result == SnackbarResult.ActionPerformed) shareExport()
        }
    }

    suspend fun persist(value: Recipe) {
        withContext(Dispatchers.IO) { app.assets.saveRecipe(asset, value) }
    }

    fun saveAndLeave() {
        if (operation != null) return
        scope.launch {
            operation = "Saving recipe…"
            try {
                persist(draft)
                onBack()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                notify(error.message ?: "Could not save the recipe.")
            } finally {
                operation = null
            }
        }
    }

    LaunchedEffect(draft) {
        delay(220)
        try {
            persist(draft)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            notify(error.message ?: "Could not save the recipe.")
        }
    }
    BackHandler { saveAndLeave() }

    fun export(jpeg: Boolean) {
        if (operation != null) return
        val recipe = draft
        scope.launch {
            operation = if (jpeg) "Developing full-resolution JPEG…" else "Copying original DNG…"
            messages.currentSnackbarData?.dismiss()
            lastExport = null
            val temporary = File(app.cacheDir, "export-${UUID.randomUUID()}.jpg")
            try {
                if (jpeg) {
                    persist(recipe)
                    val rendered = app.renderer.fullSize(asset, recipe, temporary)
                    val uri = withContext(Dispatchers.IO) { app.exports.jpeg(asset, rendered.file) }
                    lastExport = uri to "image/jpeg"
                    notify("JPEG saved · ${rendered.width} × ${rendered.height} · ${formatTime(rendered.renderMs, locale)}", share = true)
                } else {
                    val uri = withContext(Dispatchers.IO) { app.exports.dng(asset) }
                    lastExport = uri to "image/x-adobe-dng"
                    notify("DNG saved to Downloads", share = true)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                notify(error.message ?: "Export failed.")
            } finally {
                temporary.delete()
                operation = null
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the original?") },
            text = { Text("This removes the source DNG and its recipes from Field Camera. Exported copies remain available.") },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    confirmDelete = false
                    operation = "Deleting…"
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { app.assets.delete(asset) }
                            app.renderer.deleteCache(asset)
                            onDeleted()
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            notify(error.message ?: "Could not delete the photograph.")
                        } finally { operation = null }
                    }
                }) { Text("Delete") }
            },
        )
    }

    if (showInfo) {
        AlertDialog(
            onDismissRequest = { showInfo = false },
            title = { Text("Photo details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("DNG · ${capture.width} × ${capture.height}")
                    Text("Captured with ${original.look.label}")
                    Text("Capture EV  ${String.format(locale, "%+.2f", capture.captureEv)}")
                    Text("Edit EV  ${String.format(locale, "%+.1f", draft.editingEv)}")
                    Text(when {
                        capture.channelLevels.isNotEmpty() && capture.pairedReference -> "Colour and tone from still frame"
                        capture.channelLevels.isNotEmpty() -> "Colour and tone from viewfinder"
                        capture.pairedReference -> "Calibrated from the matching camera frame"
                        capture.finderLevels.isNotEmpty() -> "Brightness from viewfinder"
                        capture.postRawBoost > 100 -> "Brightness from camera metadata"
                        else -> "Standard RAW brightness"
                    })
                    if (capture.regions.isNotEmpty() && preview.bitmap != null) {
                        Text(when (preview.calibration) {
                            2 -> "Regional correction applied"
                            1 -> "Global correction only"
                            else -> "Brightness correction only"
                        }, style = MaterialTheme.typography.bodySmall)
                    }
                    capture.referenceStatus?.takeIf { it != ReferenceStatus.Matched && capture.channelLevels.isEmpty() }?.let {
                        Text(it.description, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("Saved in ${formatTime(capture.captureMs, locale)}")
                }
            },
            confirmButton = { TextButton(onClick = { showInfo = false }) { Text("Close") } },
        )
    }

    val enabled = operation == null && !comparing
    EditorLayout(
        toolbar = {
            EditorToolbar(
                enabled = enabled,
                canRender = preview.error == null,
                onDone = ::saveAndLeave,
                onExport = ::export,
                onShare = if (lastExport != null) ::shareExport else null,
                onInfo = { showInfo = true },
                onDelete = { confirmDelete = true },
                onRestore = if (draft != original) ({ draft = original }) else null,
                onResetLook = if (draft.look != original.look && draft != Recipe(draft.look)) {
                    { draft = Recipe(draft.look) }
                } else null,
            )
        },
        photo = {
            Box(
                Modifier.fillMaxSize().onSizeChanged { size ->
                    previewEdge = editorPreviewEdge(size.width, size.height)
                },
                contentAlignment = Alignment.Center,
            ) {
                val image = preview.bitmap
                when {
                    image != null -> Image(image, "Developed RAW preview", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    preview.error != null -> Text(preview.error, color = Paper, textAlign = TextAlign.Center)
                    else -> CircularProgressIndicator(Modifier.size(30.dp))
                }
                val label = if (canCompare && comparing) "Base" else operation
                if (label != null) {
                    Text(
                        label, color = Paper, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.align(Alignment.TopCenter).padding(8.dp)
                            .background(Ink.copy(alpha = 0.88f), MaterialTheme.shapes.large)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                }
                SnackbarHost(messages, Modifier.align(Alignment.BottomCenter))
            }
        },
        controls = {
            EditorControls(
                draft = draft,
                enabled = canCompare,
                comparing = comparing,
                onCompare = { comparing = it },
                onEdit = { draft = it },
                captureEv = capture.captureEv,
            )
        },
    )
}

@Composable
internal fun EditorToolbar(
    enabled: Boolean,
    canRender: Boolean,
    onDone: () -> Unit,
    onExport: (Boolean) -> Unit,
    onShare: (() -> Unit)?,
    onInfo: () -> Unit,
    onDelete: () -> Unit,
    onRestore: (() -> Unit)?,
    onResetLook: (() -> Unit)?,
) {
    var exporting by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onDone, enabled = enabled) { Text("Done") }
        Spacer(Modifier.weight(1f))
        Box {
            Button(onClick = { exporting = true }, enabled = enabled) { Text("Export") }
            DropdownMenu(expanded = exporting, onDismissRequest = { exporting = false }) {
                DropdownMenuItem(
                    text = { Text("Save JPEG copy") },
                    enabled = canRender,
                    onClick = { exporting = false; onExport(true) },
                )
                DropdownMenuItem(
                    text = { Text("Save original DNG") },
                    onClick = { exporting = false; onExport(false) },
                )
                if (onShare != null) {
                    DropdownMenuItem(text = { Text("Share last export") }, onClick = { exporting = false; onShare() })
                }
            }
        }
        Box {
            IconButton(onClick = { more = true }, enabled = enabled) {
                Canvas(Modifier.size(24.dp).semantics { contentDescription = "More options" }) {
                    for (index in -1..1) {
                        drawCircle(Paper, 2.dp.toPx(), center + Offset(0f, index * 7.dp.toPx()))
                    }
                }
            }
            DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                DropdownMenuItem(text = { Text("Photo details") }, onClick = { more = false; onInfo() })
                if (onResetLook != null) {
                    DropdownMenuItem(text = { Text("Reset current look") }, onClick = { more = false; onResetLook() })
                }
                DropdownMenuItem(
                    text = { Text("Restore capture") },
                    enabled = onRestore != null,
                    onClick = { more = false; onRestore?.invoke() },
                )
                DropdownMenuItem(
                    text = { Text("Delete photo", color = MaterialTheme.colorScheme.error) },
                    onClick = { more = false; onDelete() },
                )
            }
        }
    }
}

private fun formatTime(ms: Long, locale: Locale) = String.format(locale, "%.2fs", ms / 1000.0)
