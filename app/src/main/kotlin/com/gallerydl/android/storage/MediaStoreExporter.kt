package com.gallerydl.android.storage

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

class MediaStoreExporter(private val context: Context) {

    fun detectMimeType(file: File): String {
        val ext = file.extension.lowercase()
        return KNOWN_MIME_TYPES[ext]
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    /**
     * Copies a downloaded file into Android's public Pictures/Movies/Download GalleryDL folder
     * so it appears in the system Photos / Gallery / Files apps using Scoped Storage.
     */
    fun exportToPublicStorage(sourceFile: File, category: String): String {
        if (!sourceFile.exists() || !sourceFile.isFile) return ""
        val safeCategory = sanitizePathSegment(category.ifBlank { "general" })
        val mimeType = detectMimeType(sourceFile)

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                exportViaMediaStore(sourceFile, safeCategory, mimeType)
            } else {
                exportLegacy(sourceFile, safeCategory, mimeType)
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to export ${sourceFile.name} to public storage", err)
        }.getOrDefault("")
    }

    private fun exportViaMediaStore(sourceFile: File, safeCategory: String, mimeType: String): String {
        val (collection, baseDir) = when {
            mimeType.startsWith("image/") ->
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_PICTURES
            mimeType.startsWith("video/") ->
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MOVIES
            else ->
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_DOWNLOADS
        }

        val relativePath = "$baseDir/GalleryDL/$safeCategory"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, sourceFile.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri: Uri = resolver.insert(collection, values) ?: return ""

        try {
            val out = resolver.openOutputStream(uri)
                ?: throw IOException("ContentResolver returned null OutputStream for $uri")
            out.use { stream ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(stream)
                }
            }
            val doneValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            return uri.toString()
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun exportLegacy(sourceFile: File, safeCategory: String, mimeType: String): String {
        val baseDir = when {
            mimeType.startsWith("image/") -> Environment.DIRECTORY_PICTURES
            mimeType.startsWith("video/") -> Environment.DIRECTORY_MOVIES
            else -> Environment.DIRECTORY_DOWNLOADS
        }
        val targetDir = File(Environment.getExternalStoragePublicDirectory(baseDir), "GalleryDL/$safeCategory")
        if (!targetDir.exists()) targetDir.mkdirs()

        val destFile = uniqueFile(targetDir, sourceFile.name)
        FileInputStream(sourceFile).use { input ->
            FileOutputStream(destFile).use { out ->
                input.copyTo(out)
            }
        }
        MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf(mimeType), null)
        return Uri.fromFile(destFile).toString()
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val base = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "")
        var idx = 1
        while (candidate.exists()) {
            val nextName = if (ext.isNotEmpty()) "${base}_$idx.$ext" else "${base}_$idx"
            candidate = File(dir, nextName)
            idx++
        }
        return candidate
    }

    companion object {
        private const val TAG = "MediaStoreExporter"
        private val KNOWN_MIME_TYPES = mapOf(
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "png" to "image/png",
            "gif" to "image/gif",
            "webp" to "image/webp",
            "avif" to "image/avif",
            "bmp" to "image/bmp",
            "heic" to "image/heic",
            "mp4" to "video/mp4",
            "webm" to "video/webm",
            "mkv" to "video/x-matroska",
            "mov" to "video/quicktime",
            "mp3" to "audio/mpeg",
            "ogg" to "audio/ogg",
            "flac" to "audio/flac",
            "zip" to "application/zip",
            "cbz" to "application/vnd.comicbook+zip",
            "pdf" to "application/pdf",
            "txt" to "text/plain",
            "json" to "application/json",
        )

        fun sanitizePathSegment(raw: String): String {
            return raw
                .replace(Regex("[^a-zA-Z0-9_-]"), "_")
                .replace(Regex("_+"), "_")
                .trim('_')
                .take(64)
                .ifBlank { "general" }
        }
    }
}
