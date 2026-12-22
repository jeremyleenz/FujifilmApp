package com.fieldcamera.raw

import android.graphics.BitmapFactory
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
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

private data class Preview(val bitmap: ImageBitmap? = null, val error: String? = null)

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
private fun editorPreview(app: RawApp, asset: Asset, recipe: Recipe): Preview {
    val recipes = remember(asset.id) { MutableStateFlow(recipe) }
    SideEffect { recipes.value = recipe }
    val preview by produceState(Preview(), app.renderer, recipes) {
        value = Preview()
        try {
            app.renderer.streamEditorPreview(asset, recipes) { bitmap ->
                value = Preview(bitmap.asImageBitmap())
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

@Composable
internal fun Editor(app: RawApp, asset: Asset, onBack: () -> Unit, onDeleted: () -> Unit) {
    val original = remember(asset.id) { asset.captureRecipe }
    val capture = remember(asset.id) { asset.metadata }
    var draft by remember(asset.id) { mutableStateOf(asset.recipe) }
    var compare by remember { mutableStateOf(false) }
    var compareBase by remember(asset.id) { mutableStateOf(false) }
    var operation by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var lastExport by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val canCompareBase = !compare && operation == null && !confirmDelete
    val rendering = when {
        compare -> Recipe(editingEv = draft.editingEv)
        canCompareBase && compareBase -> Recipe(strength = 0f, editingEv = draft.editingEv)
        else -> draft
    }
    val preview = editorPreview(app, asset, rendering)

    LaunchedEffect(canCompareBase) {
        if (!canCompareBase) compareBase = false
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
                status = error.message ?: "Could not save the recipe."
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
            status = error.message ?: "Could not save the recipe."
        }
    }
    BackHandler { saveAndLeave() }

    fun export(jpeg: Boolean) {
        if (operation != null) return
        val recipe = draft
        scope.launch {
            operation = if (jpeg) "Developing full-resolution JPEG…" else "Copying original DNG…"
            status = null
            lastExport = null
            val temporary = File(app.cacheDir, "export-${UUID.randomUUID()}.jpg")
            try {
                if (jpeg) {
                    persist(recipe)
                    val rendered = app.renderer.fullSize(asset, recipe, temporary)
                    val uri = withContext(Dispatchers.IO) { app.exports.jpeg(asset, rendered.file) }
                    lastExport = uri to "image/jpeg"
                    status = "Saved JPEG copy · ${rendered.width} × ${rendered.height} · ${formatTime(rendered.renderMs)} render"
                } else {
                    val uri = withContext(Dispatchers.IO) { app.exports.dng(asset) }
                    lastExport = uri to "image/x-adobe-dng"
                    status = "Saved the original DNG in Download/Field Camera RAW."
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                status = error.message ?: "Export failed."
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
                            status = error.message ?: "Could not delete the photograph."
                        } finally { operation = null }
                    }
                }) { Text("Delete") }
            },
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        val previewHeight = minOf(maxHeight * 0.44f, 430.dp)
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = ::saveAndLeave, enabled = operation == null) { Text("Back") }
                TextButton(onClick = { confirmDelete = true }, enabled = operation == null) { Text("Delete") }
            }
            val image = preview.bitmap
            Box(
                Modifier.fillMaxWidth().height(previewHeight),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    image != null -> Image(image, "Developed RAW preview", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    preview.error != null -> Text(preview.error, color = Paper, textAlign = TextAlign.Center)
                    else -> CircularProgressIndicator(Modifier.size(30.dp))
                }
            }
            Text(
                "DNG · ${capture.width} × ${capture.height} · ${formatTime(capture.captureMs)} to save",
                color = Paper.copy(alpha = 0.68f), style = MaterialTheme.typography.labelMedium,
            )
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LookPicker(draft.look, { draft = draft.withStyle(look = it); compare = false }, enabled = operation == null)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { compare = !compare }, enabled = operation == null) {
                        Text(if (compare) "Back to edit" else "Compare Natural")
                    }
                    TextButton(onClick = { draft = original; compare = false }, enabled = operation == null) { Text("Restore capture") }
                }
                if (!compare) {
                    StylePad(draft, enabled = operation == null) { colour, tone ->
                        draft = draft.withStyle(colour = colour, tone = tone)
                    }
                    Column(Modifier.widthIn(max = 350.dp).fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${draft.look.label} strength ${(draft.strength * 100).toInt()}%",
                                color = Paper,
                                modifier = Modifier.weight(1f),
                            )
                            HoldToCompareButton(canCompareBase, compareBase) { compareBase = it }
                        }
                        Slider(draft.strength, { draft = draft.withStyle(strength = it) }, enabled = operation == null)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            val baseLabel = if (draft.lookVersion == Recipe.CURRENT_LOOK_VERSION) "Base · exposure only" else "Base"
                            Text(baseLabel, style = MaterialTheme.typography.labelSmall, color = Paper)
                            Text("${draft.look.label} + Colour/Tone", style = MaterialTheme.typography.labelSmall, color = Paper)
                        }
                        Text("Editing exposure ${String.format(locale, "%+.1f EV", draft.editingEv)}", color = Paper)
                        Slider(draft.editingEv, { draft = draft.copy(editingEv = it) }, enabled = operation == null, valueRange = -2f..2f)
                    }
                    TextButton(onClick = { draft = Recipe(draft.look) }, enabled = operation == null) { Text("Reset adjustments") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { export(true) }, enabled = operation == null && preview.error == null) { Text("Export JPEG") }
                    TextButton(onClick = { export(false) }, enabled = operation == null) { Text("Export DNG") }
                }
                (operation ?: status)?.let { Text(it, color = Amber, textAlign = TextAlign.Center) }
                lastExport?.let { (uri, mime) ->
                    TextButton(onClick = {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = mime
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newRawUri("Field Camera export", uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(share, "Share export"))
                    }) { Text("Share export") }
                }
            }
        }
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
                stateDescription = if (active) "Showing base" else "Showing edit"
                if (enabled) {
                    onClick(label = if (active) "Show edit" else "Show base") {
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
            .padding(horizontal = 4.dp, vertical = 4.dp)
            .background(if (active) Amber.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surface, shape)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("Hold to compare", color = tint, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun StylePad(recipe: Recipe, enabled: Boolean, onAdjust: (Float, Float) -> Unit) {
    val adjust by rememberUpdatedState(onAdjust)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Tone", color = Paper, style = MaterialTheme.typography.labelMedium)
        Canvas(
            Modifier.size(width = 192.dp, height = 104.dp)
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, Paper.copy(alpha = 0.24f))
                .semantics {
                    contentDescription = "Colour and tone"
                    stateDescription = String.format(Locale.getDefault(), "Colour %.1f, tone %.1f", recipe.colour, recipe.tone)
                    if (enabled) customActions = listOf(
                        CustomAccessibilityAction("Warmer") { adjust((recipe.colour + 0.1f).coerceAtMost(1f), recipe.tone); true },
                        CustomAccessibilityAction("Cooler") { adjust((recipe.colour - 0.1f).coerceAtLeast(-1f), recipe.tone); true },
                        CustomAccessibilityAction("More contrast") { adjust(recipe.colour, (recipe.tone + 0.1f).coerceAtMost(1f)); true },
                        CustomAccessibilityAction("Less contrast") { adjust(recipe.colour, (recipe.tone - 0.1f).coerceAtLeast(-1f)); true },
                    )
                }
                .pointerInput(enabled) {
                    if (enabled) detectTapGestures { point ->
                        adjust((2f * point.x / size.width - 1f).coerceIn(-1f, 1f),
                            (1f - 2f * point.y / size.height).coerceIn(-1f, 1f))
                    }
                }
                .pointerInput(enabled) {
                    if (enabled) detectDragGestures { change, _ ->
                        adjust((2f * change.position.x / size.width - 1f).coerceIn(-1f, 1f),
                            (1f - 2f * change.position.y / size.height).coerceIn(-1f, 1f))
                    }
                },
        ) {
            val lines = Paper.copy(alpha = 0.27f)
            drawLine(lines, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height))
            drawLine(lines, Offset(0f, size.height / 2), Offset(size.width, size.height / 2))
            val inset = 4.dp.toPx()
            val center = Offset(
                inset + (size.width - 2 * inset) * (recipe.colour + 1f) / 2f,
                inset + (size.height - 2 * inset) * (1f - recipe.tone) / 2f,
            )
            drawCircle(Amber, radius = inset, center = center)
        }
        Text("Colour", color = Paper, style = MaterialTheme.typography.labelMedium)
    }
}

private fun formatTime(ms: Long) = String.format(Locale.getDefault(), "%.2fs", ms / 1000.0)
