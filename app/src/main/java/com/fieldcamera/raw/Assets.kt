package com.fieldcamera.raw

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties
import java.util.UUID

internal enum class Look(val id: String, val label: String, val nativeId: Int, val description: String = "") {
    Natural("natural", "Natural", 0),
    Muted("muted", "Muted", 1),
    Warm("warm", "Warm", 2),
    Monochrome("monochrome", "Monochrome", 3),

    Daylight("daylight", "Daylight", 4, "Balanced colour · Natural contrast"),
    Marigold("marigold", "Marigold", 5, "Golden light · Gentle blacks"),
    Linen("linen", "Linen", 6, "Soft colour · Creamy highlights"),
    Postcard("postcard", "Postcard", 7, "Rich reds · Deep blues"),
    Slate("slate", "Slate", 8, "Subdued colour · Cool shadows"),
    Alpine("alpine", "Alpine", 9, "Vivid greens · Clear skies"),
    Silver("silver", "Silver", 10, "Monochrome · Fine grain");

    val monochrome get() = this == Silver || this == Monochrome
    val legacy get() = nativeId < 4

    companion object {
        val collection = entries.filterNot { it.legacy }
    }
}

internal data class Recipe(
    val look: Look = Look.Daylight,
    val lookVersion: Int = if (look.legacy) 8 else CURRENT_LOOK_VERSION,
    val colour: Float = 0f,
    val tone: Float = 0f,
    val strength: Float = 1f,
    val editingEv: Float = 0f,
) {
    init {
        require(lookVersion in 1..CURRENT_LOOK_VERSION && look.legacy == (lookVersion < 9))
        require(lookVersion >= 5 || look == Look.Natural || look == Look.Muted)
        require(colour in -1f..1f && tone in -1f..1f && strength in 0f..1f && editingEv in -4f..4f)
    }

    // Compare with the same RAW exposure calibration that the saved edit uses.
    fun base() = Recipe(
        look = if (look.legacy) Look.Natural else Look.Daylight,
        lookVersion = maxOf(4, lookVersion), strength = 0f, editingEv = editingEv,
    )

    fun withStyle(
        look: Look = this.look,
        colour: Float = this.colour,
        tone: Float = this.tone,
        strength: Float = this.strength,
    ): Recipe {
        if (look == this.look && colour == this.colour && tone == this.tone && strength == this.strength) {
            return this
        }
        return copy(
            look = look, colour = colour, tone = tone, strength = strength,
            // Adjusting a slider on an old photo must not change its exposure calibration.
            lookVersion = when {
                !look.legacy -> CURRENT_LOOK_VERSION
                look != this.look -> maxOf(5, lookVersion)
                else -> maxOf(4, lookVersion)
            },
        )
    }

    fun encode() = buildString {
        appendLine("schema=1")
        appendLine("look=${look.id}")
        appendLine("lookVersion=$lookVersion")
        appendLine("colour=$colour")
        appendLine("tone=$tone")
        appendLine("strength=$strength")
        appendLine("editingEv=$editingEv")
    }

    companion object {
        const val CURRENT_LOOK_VERSION = 9

        fun read(file: File): Recipe {
            val p = properties(file)
            require(p.getProperty("schema") == "1") { "Unsupported recipe schema" }
            return Recipe(
                look = Look.entries.first { it.id == p.getProperty("look") },
                lookVersion = p.getProperty("lookVersion").toInt(),
                colour = p.getProperty("colour").toFloat(),
                tone = p.getProperty("tone").toFloat(),
                strength = p.getProperty("strength").toFloat(),
                editingEv = p.getProperty("editingEv").toFloat(),
            )
        }
    }
}

internal data class CaptureMetadata(
    val timeMs: Long,
    val captureMs: Long,
    val cameraId: String,
    val width: Int,
    val height: Int,
    val exposureIndex: Int,
    val exposureStep: Double,
    val finderLevels: List<Int> = emptyList(),
    val postRawBoost: Int = 100,
    val pairedReference: Boolean = false,
    val finderCrop: SensorBounds = FullSensor,
    val neutralBalance: List<Int> = emptyList(),
    val referenceStatus: ReferenceStatus? = null,
    val channelLevels: List<Int> = emptyList(),
    val regions: List<Int> = emptyList(),
) {
    val captureEv: Double get() = exposureIndex * exposureStep
    fun encode() = buildString {
        appendLine("timeMs=$timeMs")
        appendLine("captureMs=$captureMs")
        appendLine("cameraId=$cameraId")
        appendLine("width=$width")
        appendLine("height=$height")
        appendLine("exposureIndex=$exposureIndex")
        appendLine("exposureStep=$exposureStep")
        if (finderLevels.isNotEmpty()) appendLine("finderLevels=" + finderLevels.joinToString(","))
        appendLine("postRawBoost=$postRawBoost")
        if (channelLevels.isNotEmpty()) appendLine("channelLevels=" + channelLevels.joinToString(","))
        if (regions.isNotEmpty()) appendLine("regions=" + regions.joinToString("") { it.toString(16).padStart(6, '0') })
        if (pairedReference) appendLine("pairedReference=true")
        referenceStatus?.let { appendLine("referenceStatus=${it.name}") }
        if (finderCrop != FullSensor) appendLine("finderCrop=" + finderCrop.values.joinToString(","))
        if (neutralBalance.isNotEmpty()) appendLine("neutralBalance=" + neutralBalance.joinToString(","))
    }

    companion object {
        fun read(file: File): CaptureMetadata {
            val p = properties(file)
            return CaptureMetadata(
                p.getProperty("timeMs").toLong(),
                p.getProperty("captureMs").toLong(),
                p.getProperty("cameraId"),
                p.getProperty("width").toInt(),
                p.getProperty("height").toInt(),
                p.getProperty("exposureIndex").toInt(),
                p.getProperty("exposureStep").toDouble(),
                validDeciles(p.getProperty("finderLevels", "").split(',').map { it.toIntOrNull() ?: -1 }),
                p.getProperty("postRawBoost")?.toIntOrNull() ?: 100,
                p.getProperty("pairedReference") == "true",
                SensorBounds.read(p.getProperty("finderCrop")),
                p.getProperty("neutralBalance", "").split(',').mapNotNull(String::toIntOrNull)
                    .takeIf { it.size == 2 && it.all { ratio -> ratio in 800..1250 } }.orEmpty(),
                ReferenceStatus.entries.firstOrNull { it.name == p.getProperty("referenceStatus") },
                validChannelLevels(p.getProperty("channelLevels", "").split(',').map { it.toIntOrNull() ?: -1 }),
                readRegions(p.getProperty("regions")),
            )
        }
    }
}

internal class Asset(val directory: File) {
    val id: String get() = directory.name
    val master: File get() = File(directory, "original.dng")
    val cameraRollPending: File get() = File(directory, "camera-roll.pending")
    val captureRecipe: Recipe get() = Recipe.read(File(directory, "capture.recipe"))
    val recipe: Recipe get() = Recipe.read(File(directory, "edit.recipe"))
    val metadata: CaptureMetadata get() = CaptureMetadata.read(File(directory, "capture.properties"))
}

/** The capture directory becomes visible only after the DNG and both recipes are durable. */
internal class AssetStore(private val directory: File) {
    init {
        check(directory.isDirectory || directory.mkdirs())
        directory.listFiles().orEmpty().filter { it.name.startsWith(".pending-") || it.name.startsWith(".delete-") }
            .forEach { it.deleteRecursively() }
    }

    fun begin(): Asset {
        val pending = File(directory, ".pending-${UUID.randomUUID()}")
        check(pending.mkdir()) { "Could not create a capture directory" }
        return Asset(pending)
    }

    fun commit(pending: Asset, recipe: Recipe, metadata: CaptureMetadata, saveJpeg: Boolean = false): Asset {
        check(pending.directory.parentFile == directory && pending.id.startsWith(".pending-"))
        check(pending.master.isFile && pending.master.length() > 0) { "DNG is missing" }
        writeAtomic(File(pending.directory, "capture.recipe"), recipe.encode())
        writeAtomic(File(pending.directory, "edit.recipe"), recipe.encode())
        writeAtomic(File(pending.directory, "capture.properties"), metadata.encode())
        if (saveJpeg) writeAtomic(pending.cameraRollPending, "")
        check(pending.master.setReadOnly()) { "Could not protect the original DNG" }
        val asset = Asset(File(directory, pending.id.removePrefix(".pending-")))
        Files.move(pending.directory.toPath(), asset.directory.toPath(), ATOMIC_MOVE)
        return asset
    }

    fun discard(pending: Asset) {
        check(pending.directory.parentFile == directory && pending.id.startsWith(".pending-"))
        pending.directory.deleteRecursively()
    }

    fun list(): List<Asset> = directory.listFiles().orEmpty()
        .filter { it.isDirectory && !it.name.startsWith(".") }
        .map(::Asset)
        .filter { it.master.isFile && File(it.directory, "edit.recipe").isFile }
        .sortedByDescending { runCatching { it.metadata.timeMs }.getOrDefault(0L) }

    @Synchronized
    fun saveRecipe(asset: Asset, recipe: Recipe) {
        check(asset.directory.parentFile == directory && asset.master.isFile)
        writeAtomic(File(asset.directory, "edit.recipe"), recipe.encode())
    }

    @Synchronized
    fun delete(asset: Asset) {
        check(asset.directory.parentFile == directory && !asset.id.startsWith("."))
        val tombstone = File(directory, ".delete-${asset.id}")
        Files.move(asset.directory.toPath(), tombstone.toPath(), ATOMIC_MOVE)
        tombstone.deleteRecursively()
    }
}

internal fun writeAtomic(destination: File, text: String) {
    val temporary = File(destination.parentFile, ".${destination.name}-${UUID.randomUUID()}")
    try {
        FileOutputStream(temporary).use {
            it.write(text.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        Files.move(temporary.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        temporary.delete()
    }
}

private fun properties(file: File) = Properties().apply {
    file.inputStream().use(::load)
}
