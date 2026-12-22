package com.fieldcamera.raw

import android.graphics.Bitmap
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class RenderedImage(val file: File, val width: Int, val height: Int, val renderMs: Long)

internal class RawRenderer(private val cache: File) {
    suspend fun preview(asset: Asset, recipe: Recipe, maxEdge: Int): File = withContext(Dispatchers.IO) {
        gate.withLock {
            val folder = File(cache, asset.id)
            check(folder.isDirectory || folder.mkdirs())
            val key = MessageDigest.getInstance("SHA-256").digest(recipe.encode().toByteArray())
                .joinToString("") { "%02x".format(it) }
            val result = File(folder, "engine1-${maxEdge}-$key.jpg")
            if (!result.isFile) {
                val temporary = File(folder, ".${UUID.randomUUID()}.jpg")
                try {
                    render(asset, recipe, temporary, maxEdge)
                    Files.move(temporary.toPath(), result.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                } finally {
                    temporary.delete()
                }
                folder.listFiles().orEmpty().filter { it.name.startsWith("engine1-$maxEdge-") && it != result }
                    .sortedByDescending { it.lastModified() }.drop(2).forEach { it.delete() }
            }
            result
        }
    }

    suspend fun fullSize(asset: Asset, recipe: Recipe, destination: File): RenderedImage =
        withContext(Dispatchers.IO) { gate.withLock { render(asset, recipe, destination, 0) } }

    /** Keep one RAW decode open for the edit session and skip queued intermediate slider values. */
    suspend fun streamEditorPreview(asset: Asset, recipes: Flow<Recipe>, onFrame: (Bitmap) -> Unit) =
        withContext(Dispatchers.Default) {
            val preview = gate.withLock { openEditorPreview(asset.master.absolutePath, 960) }
            val handle = preview[0]
            try {
                val width = preview[1].toInt()
                val height = preview[2].toInt()
                // Keep the edit and base frames handy when the user compares them.
                val recentFrames = LinkedHashMap<Recipe, Bitmap>(2, 0.75f, true)
                recipes.conflate().collect { recipe ->
                    val bitmap = recentFrames.getOrPut(recipe) {
                        val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        drawEditorPreview(
                            handle, frame, recipe.look.nativeId, recipe.lookVersion, recipe.colour,
                            recipe.tone, recipe.strength, recipe.editingEv,
                        )
                        frame
                    }
                    if (recentFrames.size > 2) recentFrames.remove(recentFrames.keys.first())
                    withContext(Dispatchers.Main.immediate) { onFrame(bitmap) }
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
        val stats = develop(
            asset.master.absolutePath, destination.absolutePath, recipe.look.nativeId, recipe.lookVersion,
            recipe.colour, recipe.tone, recipe.strength, recipe.editingEv, maxEdge,
        )
        return RenderedImage(destination, stats[0].toInt(), stats[1].toInt(), stats[2])
    }

    private external fun develop(
        source: String, destination: String, look: Int, version: Int, colour: Float,
        tone: Float, strength: Float, exposure: Float, maxEdge: Int,
    ): LongArray

    private external fun openEditorPreview(source: String, maxEdge: Int): LongArray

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
