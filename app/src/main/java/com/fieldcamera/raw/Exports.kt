package com.fieldcamera.raw

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

internal class Exports(private val resolver: ContentResolver, private val journal: File) {
    fun jpeg(asset: Asset, rendered: File, automatic: Boolean = false): Uri = save(
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
        "${Environment.DIRECTORY_PICTURES}/Field Camera RAW",
        "image/jpeg",
        "jpg",
        asset,
        rendered,
        if (automatic) asset.cameraRollPending else null,
    )

    fun dng(asset: Asset): Uri = save(
        MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
        "${Environment.DIRECTORY_DOWNLOADS}/Field Camera RAW",
        "image/x-adobe-dng",
        "dng",
        asset,
        asset.master,
    )

    // The URI is recorded before writing. If we stopped after publishing,
    // acknowledge the existing JPEG. If we stopped while writing, start afresh.
    fun cameraRollAlreadySaved(asset: Asset): Boolean {
        val record = asset.cameraRollPending
        val url = record.readText()
        if (url.isBlank()) return false
        val uri = url.toUri()
        val state = checkNotNull(resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null))
            .use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else null }
        if (state == 0) {
            record.delete()
            return true
        }
        if (state == 1) check(resolver.delete(uri, null, null) == 1) { "Could not clear the incomplete JPEG" }
        writeAtomic(record, "")
        return false
    }

    @Synchronized
    private fun save(
        collection: Uri,
        path: String,
        mime: String,
        extension: String,
        asset: Asset,
        source: File,
        automaticRecord: File? = null,
    ): Uri {
        check(journal.isDirectory || journal.mkdirs())
        recoverInterruptedExports()
        val capture = asset.metadata
        val time = TIMESTAMP.format(Instant.ofEpochMilli(capture.timeMs))
        val values = ContentValues().apply {
            val suffix = if (automaticRecord != null) "_capture" else ""
            put(MediaStore.MediaColumns.DISPLAY_NAME, "FIELD_${time}_${asset.id.take(6)}$suffix.$extension")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (mime == "image/jpeg") put(MediaStore.Images.Media.DATE_TAKEN, capture.timeMs)
        }
        val uri = checkNotNull(resolver.insert(collection, values)) { "Could not create the export" }
        val record = automaticRecord ?: File(journal, "${UUID.randomUUID()}.pending")
        try {
            writeAtomic(record, uri.toString())
            checkNotNull(resolver.openOutputStream(uri)).use { output ->
                source.inputStream().use { it.copyTo(output) }
            }
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, ready, null, null) == 1) { "Could not publish the export" }
            record.delete()
            return uri
        } catch (error: Exception) {
            runCatching {
                resolver.delete(uri, null, null)
                if (automaticRecord == null) record.delete() else writeAtomic(record, "")
            }.onFailure(error::addSuppressed)
            throw error
        }
    }

    private fun recoverInterruptedExports() {
        journal.listFiles().orEmpty().filter { it.extension == "pending" }.forEach { record ->
            runCatching {
                val uri = record.readText().toUri()
                val pending = resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)
                    ?.use { cursor -> cursor.moveToFirst() && cursor.getInt(0) == 1 } ?: false
                if (pending) resolver.delete(uri, null, null)
                record.delete()
            }
        }
    }

    companion object {
        private val TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)
            .withZone(ZoneId.systemDefault())
    }
}
