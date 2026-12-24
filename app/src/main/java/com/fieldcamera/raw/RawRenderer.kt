package com.fieldcamera.raw

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Physical pixels of the photo pane. The native buffer holds linear RGB
// plus two RGBA previews, so bound the long edge even on large screens.
internal fun editorPreviewEdge(width: Int, height: Int): Int =
    if (width <= 0 || height <= 0) 0 else maxOf(width, height).coerceIn(960, 1728)

internal data class PreviewRequest(val recipe: Recipe, val quick: Boolean = false)

// Preserve live feedback during continuous changes, then redraw the final
// value from the same linear samples. A new edit cancels the pending redraw.
@OptIn(ExperimentalCoroutinesApi::class)
internal fun editorRequests(recipes: Flow<Recipe>, edge: Int): Flow<PreviewRequest> {
    var previous: Recipe? = null
    return recipes.transformLatest { recipe ->
        val last = previous
        previous = recipe
        if (edge > 1100 && last != null && last.look == recipe.look &&
            last.strength > 0f && recipe.strength > 0f
        ) {
            emit(PreviewRequest(recipe, quick = true))
            delay(120)
        }
        emit(PreviewRequest(recipe))
    }
}

internal data class RenderedImage(val file: File, val width: Int, val height: Int, val renderMs: Long)

internal class RawRenderer(private val cache: File) {
    suspend fun preview(asset: Asset, recipe: Recipe, maxEdge: Int): File = withContext(Dispatchers.IO) {
        gate.withLock {
            val folder = File(cache, asset.id)
            check(folder.isDirectory || folder.mkdirs())
            val key = MessageDigest.getInstance("SHA-256").digest(recipe.encode().toByteArray())
                .joinToString("") { "%02x".format(it) }
            val result = File(folder, "engine2-${maxEdge}-$key.jpg")
            if (!result.isFile) {
                val temporary = File(folder, ".${UUID.randomUUID()}.jpg")
                try {
                    render(asset, recipe, temporary, maxEdge)
                    Files.move(temporary.toPath(), result.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                } finally {
                    temporary.delete()
                }
                folder.listFiles().orEmpty().filter { it.name.startsWith("engine2-$maxEdge-") && it != result }
                    .sortedByDescending { it.lastModified() }.drop(2).forEach { it.delete() }
            }
            result
        }
    }

    suspend fun fullSize(asset: Asset, recipe: Recipe, destination: File): RenderedImage =
        withContext(Dispatchers.IO) { gate.withLock { render(asset, recipe, destination, 0) } }

    /** Keep one RAW decode open for the edit session and skip queued intermediate slider values. */
    suspend fun streamEditorPreview(
        asset: Asset,
        maxEdge: Int,
        recipes: Flow<Recipe>,
        onFrame: (Bitmap, Int) -> Unit,
    ) =
        withContext(Dispatchers.Default) {
            val preview = gate.withLock {
                val metadata = asset.metadata
                val capture = asset.captureRecipe
                openEditorPreview(asset.master.absolutePath, maxEdge, capture.look.nativeId,
                    metadata.postRawBoost, metadata.finderLevels.toIntArray(), metadata.reference(capture))
            }
            val handle = preview[0]
            try {
                val width = preview[1].toInt()
                val height = preview[2].toInt()
                // Keep the edit and base frames handy when the user compares them.
                val recentFrames = LinkedHashMap<Recipe, Bitmap>(2, 0.75f, true)
                val edge = maxOf(width, height)
                editorRequests(recipes, edge).conflate().collect { (recipe, quick) ->
                    val bitmap = recentFrames[recipe] ?: run {
                        val scale = if (quick) 960f / edge else 1f
                        val frame = createBitmap(
                            (width * scale).roundToInt().coerceAtLeast(1),
                            (height * scale).roundToInt().coerceAtLeast(1),
                        )
                        drawEditorPreview(
                            handle, frame, recipe.look.nativeId, recipe.lookVersion, recipe.colour,
                            recipe.tone, recipe.strength, recipe.editingEv,
                        )
                        if (!quick) recentFrames[recipe] = frame
                        frame
                    }
                    if (recentFrames.size > 2) recentFrames.remove(recentFrames.keys.first())
                    withContext(Dispatchers.Main.immediate) { onFrame(bitmap, preview[3].toInt()) }
                }
            } finally {
                closeEditorPreview(handle)
            }
        }

    suspend fun deleteCache(asset: Asset) = withContext(Dispatchers.IO) {
        gate.withLock { File(cache, asset.id).deleteRecursively() }
    }

    private fun render(asset: Asset, recipe: Recipe, destination: File, maxEdge: Int): RenderedImage {
        check(asset.master.isFile && !destination.exists())
        val metadata = asset.metadata
        val capture = asset.captureRecipe
        val stats = develop(
            asset.master.absolutePath, destination.absolutePath, recipe.look.nativeId, recipe.lookVersion,
            recipe.colour, recipe.tone, recipe.strength, recipe.editingEv, maxEdge,
            capture.look.nativeId, metadata.postRawBoost, metadata.finderLevels.toIntArray(),
            metadata.reference(capture),
        )
        return RenderedImage(destination, stats[0].toInt(), stats[1].toInt(), stats[2])
    }

    private fun CaptureMetadata.reference(recipe: Recipe): IntArray {
        val balance = neutralBalance.takeIf { pairedReference && it.size == 2 } ?: listOf(0, 0)
        val levels = if (recipe.lookVersion >= 7) channelLevels else emptyList()
        val grid = if (recipe.lookVersion >= 8 && levels.isNotEmpty()) regions else emptyList()
        return (listOf(if (recipe.lookVersion >= 6) 1 else 0) + finderCrop.values + balance + levels + grid).toIntArray()
    }

    external fun displayLook(look: Int): FloatArray

    private external fun develop(
        source: String, destination: String, look: Int, version: Int, colour: Float,
        tone: Float, strength: Float, exposure: Float, maxEdge: Int,
        captureLook: Int, boost: Int, levels: IntArray, reference: IntArray,
    ): LongArray

    private external fun openEditorPreview(
        source: String, maxEdge: Int, captureLook: Int, boost: Int, levels: IntArray, reference: IntArray,
    ): LongArray

    private external fun drawEditorPreview(
        handle: Long, bitmap: Bitmap, look: Int, version: Int, colour: Float,
        tone: Float, strength: Float, exposure: Float,
    )

    private external fun closeEditorPreview(handle: Long)

    companion object {
        private val gate = Mutex()
        init { System.loadLibrary("fieldraw") }
    }
}
