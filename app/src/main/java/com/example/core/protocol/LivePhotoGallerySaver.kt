package com.example.core.protocol

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Writes JPEG / Motion Photo files into the system gallery with a consistent, standards
 * compliant display name and MediaStore pending lifecycle.
 */
object LivePhotoGallerySaver {
    private const val TAG = "LivePhotoGallerySaver"
    private const val DEFAULT_SUBDIR = "LivePhotos"
    private const val MAX_COLLISION_INDEX = 999

    fun saveJpegToGallery(
        context: Context,
        sourceFile: File,
        displayTitle: String,
        suffix: String? = null,
        motionPhoto: Boolean = true,
        relativeDirName: String = DEFAULT_SUBDIR,
    ): String? {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) return null
        return try {
            saveToGallery(context, displayTitle, suffix, motionPhoto, relativeDirName) { out ->
                sourceFile.inputStream().buffered(64 * 1024).use { input ->
                    input.copyTo(out, 64 * 1024)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed saving JPEG to MediaStore: ${e.message}")
            null
        }
    }

    fun saveBytesToGallery(
        context: Context,
        bytes: ByteArray,
        displayTitle: String,
        suffix: String? = null,
        motionPhoto: Boolean = true,
        relativeDirName: String = DEFAULT_SUBDIR,
    ): String? {
        if (bytes.isEmpty()) return null
        return try {
            saveToGallery(context, displayTitle, suffix, motionPhoto, relativeDirName) { out ->
                out.write(bytes)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed saving JPEG bytes to MediaStore: ${e.message}")
            null
        }
    }

    private fun saveToGallery(
        context: Context,
        displayTitle: String,
        suffix: String?,
        motionPhoto: Boolean,
        relativeDirName: String,
        writer: (OutputStream) -> Unit,
    ): String? {
        val resolver = context.contentResolver
        val subDir = relativeDirName.trim('/').ifBlank { DEFAULT_SUBDIR }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var candidate = ""
            var index = 0
            while (index <= MAX_COLLISION_INDEX) {
                candidate = buildFileName(displayTitle, suffix, index, motionPhoto)
                if (!existsInMediaStore(context, candidate, subDir)) break
                index++
            }
            val relativePath = Environment.DIRECTORY_PICTURES + "/" + subDir
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, candidate)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            try {
                val out = resolver.openOutputStream(uri)
                    ?: throw IOException("MediaStore returned no output stream")
                out.buffered(64 * 1024).use { stream -> writer(stream) }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return candidate
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        }

        @Suppress("DEPRECATION")
        val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        val targetDir = File(picturesDir, subDir)
        if (!targetDir.exists() && !targetDir.mkdirs()) return null
        var candidate = ""
        var index = 0
        while (index <= MAX_COLLISION_INDEX) {
            candidate = buildFileName(displayTitle, suffix, index, motionPhoto)
            if (!File(targetDir, candidate).exists()) break
            index++
        }
        val target = File(targetDir, candidate)
        target.outputStream().buffered(64 * 1024).use { stream -> writer(stream) }
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf("image/jpeg"), null)
        return candidate
    }

    private fun buildFileName(
        displayTitle: String,
        suffix: String?,
        collisionIndex: Int,
        motionPhoto: Boolean,
    ): String {
        return if (motionPhoto) {
            LivePhotoFileName.buildMotionPhotoFileName(displayTitle, suffix, collisionIndex)
        } else {
            LivePhotoFileName.buildStaticPhotoFileName(displayTitle, suffix, collisionIndex)
        }
    }

    private fun existsInMediaStore(context: Context, fileName: String, subDir: String): Boolean {
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(
            fileName,
            Environment.DIRECTORY_PICTURES + "/" + subDir + "%",
        )
        return try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                null,
            )?.use { cursor -> cursor.moveToFirst() } ?: false
        } catch (_: Exception) {
            false
        }
    }
}
