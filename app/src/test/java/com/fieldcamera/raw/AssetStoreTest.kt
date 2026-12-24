package com.fieldcamera.raw

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AssetStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val metadata = CaptureMetadata(123456, 240, "test-sensor", 4000, 3000, -2, 1.0 / 3.0)

    @Test
    fun pendingCameraRollJpegSurvivesReopenAndUsesTheCaptureRecipe() {
        val folder = temporary.newFolder()
        val store = AssetStore(folder)
        val original = byteArrayOf(73, 73, 42, 0)
        val warmCapture = Recipe(Look.Marigold)
        val pending = store.begin().also { it.master.writeBytes(original) }
        val photo = store.commit(pending, warmCapture, metadata, saveJpeg = true)
        store.saveRecipe(photo, Recipe(Look.Silver, editingEv = 2f))

        val reopened = AssetStore(folder).list().single()
        assertTrue(reopened.cameraRollPending.isFile)
        assertEquals("", reopened.cameraRollPending.readText())
        assertEquals(warmCapture, reopened.captureRecipe)
        assertEquals(0f, reopened.captureRecipe.editingEv)
        assertEquals(metadata.captureEv, reopened.metadata.captureEv, 0.0)
        assertArrayEquals(original, reopened.master.readBytes())

        val rawOnly = store.begin().also { it.master.writeBytes(original) }
        val uncopied = store.commit(rawOnly, warmCapture, metadata, saveJpeg = false)
        assertFalse(uncopied.cameraRollPending.exists())
    }

    @Test
    fun repeatedEditsSurviveReopenWithoutChangingTheOriginalOrCaptureRecipe() {
        val folder = temporary.newFolder()
        val store = AssetStore(folder)
        val pending = store.begin()
        val master = byteArrayOf(73, 73, 42, 0, 8, 0, 0, 0, 23)
        pending.master.writeBytes(master)
        assertTrue(store.list().isEmpty())
        val captureRecipe = Recipe(Look.Muted)
        val asset = store.commit(pending, captureRecipe, metadata)
        val edits = Look.entries.map { Recipe(it, colour = -0.4f, tone = 0.7f, editingEv = 0.5f) }
        for (recipe in edits) {
            store.saveRecipe(asset, recipe)
            val reopened = AssetStore(folder).list().single()
            assertArrayEquals(master, reopened.master.readBytes())
            assertEquals(captureRecipe, reopened.captureRecipe)
            assertEquals(recipe, reopened.recipe)
            assertEquals(metadata, reopened.metadata)
        }
        store.saveRecipe(asset, asset.captureRecipe)
        assertEquals(captureRecipe, asset.recipe)
    }

    @Test
    fun captureLightSurvivesLookAndExposureChangesWithLegacyDefaults() {
        val file = temporary.newFile()
        file.writeText(metadata.encode().substringBefore("postRawBoost"))
        assertEquals(metadata, CaptureMetadata.read(file))
        file.appendText("finderLevels=2,3,x,5,6,7,8,9,120\npostRawBoost=bad\n")
        assertEquals(metadata, CaptureMetadata.read(file))

        val measured = metadata.copy(
            finderLevels = (10..90 step 10).toList(), postRawBoost = 200, pairedReference = true,
            finderCrop = SensorBounds(0, 125_000, 1_000_000, 875_000), neutralBalance = listOf(1010, 990),
            referenceStatus = ReferenceStatus.Matched,
            channelLevels = List(45) { (it % 15) * 16 },
            regions = List(1024) { it * 1031 },
        )
        val store = AssetStore(temporary.newFolder())
        val pending = store.begin()
        pending.master.writeBytes(byteArrayOf(1))
        val capture = Recipe(Look.Monochrome)
        val asset = store.commit(pending, capture, measured)
        for (ev in listOf(-4f, 4f)) {
            val edit = Recipe(Look.Warm, editingEv = ev)
            store.saveRecipe(asset, edit)
            val reopened = store.list().single()
            assertEquals(measured, reopened.metadata)
            assertEquals(capture, reopened.captureRecipe)
            assertEquals(edit, reopened.recipe)
        }
    }

    @Test
    fun interruptedCaptureIsNeverListedAndIsCleanedOnStartup() {
        val folder = temporary.newFolder()
        val store = AssetStore(folder)
        val pending = store.begin()
        pending.master.writeBytes(byteArrayOf(1, 2))
        assertTrue(store.list().isEmpty())
        assertTrue(AssetStore(folder).list().isEmpty())
        assertFalse(pending.directory.exists())
    }

    @Test
    fun styleEditsUpgradeTheRecipeWhileKeepingTheLegacyCaptureRecipe() {
        val folder = temporary.newFolder()
        val store = AssetStore(folder)
        val pending = store.begin()
        val source = byteArrayOf(42)
        pending.master.writeBytes(source)
        val legacy = Recipe(Look.Natural, lookVersion = 3, colour = 0.2f, tone = -0.3f, strength = 0.6f, editingEv = 0.2f)
        val asset = store.commit(pending, legacy, metadata)
        assertEquals(legacy, asset.recipe.withStyle(strength = 0.6f))
        assertEquals(
            legacy.copy(lookVersion = 4, colour = -0.9f, tone = 0.8f),
            asset.recipe.withStyle(colour = -0.9f, tone = 0.8f),
        )
        assertEquals(legacy.copy(lookVersion = 5, look = Look.Muted), asset.recipe.withStyle(look = Look.Muted))
        val edited = asset.recipe.withStyle(strength = 0f)
        assertEquals(legacy.copy(lookVersion = 4, strength = 0f), edited)
        store.saveRecipe(asset, edited)
        val reopened = AssetStore(folder).list().single()
        assertEquals(edited, reopened.recipe)
        assertEquals(legacy, reopened.captureRecipe)
        assertArrayEquals(source, reopened.master.readBytes())
    }

    @Test
    fun comparisonAndSlidersKeepTheExposureCalibrationOfOlderPhotos() {
        val old = Recipe(Look.Muted, lookVersion = 4, colour = 0.4f, editingEv = 1.6f)
        assertEquals(old.copy(strength = 0.1f), old.withStyle(strength = 0.1f))
        assertEquals(Recipe(Look.Natural, lookVersion = 4, strength = 0f, editingEv = 1.6f), old.base())
        for (look in listOf(Look.Warm, Look.Monochrome)) {
            val current = old.withStyle(look = look)
            assertEquals(Recipe(look, lookVersion = 5, colour = 0.4f, editingEv = 1.6f), current)
            assertEquals(Recipe(Look.Natural, lookVersion = 5, strength = 0f, editingEv = 1.6f), current.base())
        }
    }

    @Test
    fun newLooksOnOlderPhotosKeepTheOriginalRecoverable() {
        val folder = temporary.newFolder()
        val store = AssetStore(folder)
        val staged = store.begin()
        val source = byteArrayOf(25, 38, 11)
        staged.master.writeBytes(source)
        val old = Recipe(Look.Warm, 8, colour = .2f, tone = -.4f, strength = .47f, editingEv = .8f)
        val asset = store.commit(staged, old, metadata)
        for (look in Look.collection) {
            val changed = old.withStyle(look = look)
            assertEquals(Recipe(look, 9, .2f, -.4f, .47f, .8f), changed)
            assertEquals(Recipe(strength = 0f, editingEv = .8f), changed.base())
            store.saveRecipe(asset, changed)
            val reopened = AssetStore(folder).list().single()
            assertEquals(changed, reopened.recipe)
            assertEquals(old, reopened.captureRecipe)
        }
        store.saveRecipe(asset, asset.captureRecipe)
        assertEquals(old, asset.recipe)
        assertArrayEquals(source, asset.master.readBytes())
    }

    @Test
    fun deletingAnAssetKeepsAnIndependentExport() {
        val folder = temporary.newFolder()
        val store = AssetStore(folder)
        val pending = store.begin()
        pending.master.writeBytes(byteArrayOf(7))
        val asset = store.commit(pending, Recipe(), metadata)
        val exported = File(temporary.root, "baked.jpg").apply { writeBytes(byteArrayOf(8)) }
        store.delete(asset)
        assertTrue(store.list().isEmpty())
        assertArrayEquals(byteArrayOf(8), exported.readBytes())
    }
}
