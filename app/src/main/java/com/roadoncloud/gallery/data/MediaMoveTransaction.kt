package com.roadoncloud.gallery.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

sealed interface MoveOutcome {
    data class Moved(val destination: Uri, val finalName: String, val bytes: Long) : MoveOutcome
    data class Partial(val destination: Uri, val source: Uri, val message: String, val userAction: android.content.IntentSender? = null) : MoveOutcome
    data class Failed(val message: String) : MoveOutcome
    data class Skipped(val message: String) : MoveOutcome
}

/**
 * Copy-verify-delete move transaction for shared media.
 *
 * A destination is first inserted as IS_PENDING, copied and size-verified, then
 * published. The source is deleted only after the destination is complete.
 * If source deletion fails, both copies are retained and Partial is returned.
 */
class MediaMoveTransaction(private val context: Context) {
    private val resolver = context.contentResolver

    suspend fun move(
        source: Uri,
        displayName: String,
        mimeType: String,
        targetRelativePath: String
    ): MoveOutcome = withContext(Dispatchers.IO) {
        val cleanPath = normalizeRelativePath(targetRelativePath)
            ?: return@withContext MoveOutcome.Failed("目标路径无效")
        try {
            val sourcePath = queryRelativePath(source)
            if (sourcePath != null && normalizeRelativePath(sourcePath) == cleanPath) {
                return@withContext MoveOutcome.Skipped("文件已位于目标文件夹")
            }
            val expected = querySize(source)
            if (expected < 0L) return@withContext MoveOutcome.Failed("无法读取源文件大小，已取消移动")
            val available = StatFs(Environment.getExternalStorageDirectory().absolutePath).availableBytes
            if (available < expected) return@withContext MoveOutcome.Failed("存储空间不足")
            val collection = if (mimeType.startsWith("video/", true)) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val finalName = uniqueName(collection, cleanPath, displayName)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, finalName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                put(MediaStore.MediaColumns.RELATIVE_PATH, cleanPath)
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val destination = resolver.insert(collection, values)
                ?: return@withContext MoveOutcome.Failed("无法在目标相册创建文件")
            var copied = 0L
            try {
                val input = resolver.openInputStream(source)
                    ?: throw IOException("无法读取源文件")
                val output = resolver.openOutputStream(destination, "w")
                    ?: throw IOException("无法写入目标文件")
                input.use { src ->
                    output.use { dst ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = src.read(buffer)
                            if (count < 0) break
                            dst.write(buffer, 0, count)
                            copied += count
                        }
                        dst.flush()
                    }
                }
                if (copied != expected) throw IOException("文件校验失败：源文件 $expected 字节，目标文件 $copied 字节")
                if (Build.VERSION.SDK_INT >= 29) {
                    val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    if (resolver.update(destination, publish, null, null) <= 0) {
                        throw IOException("目标文件发布失败")
                    }
                }
            } catch (error: Exception) {
                try { resolver.delete(destination, null, null) } catch (_: Exception) { }
                throw error
            }
            val deleted = try {
                resolver.delete(source, null, null)
            } catch (error: android.app.RecoverableSecurityException) {
                return@withContext MoveOutcome.Partial(
                    destination, source,
                    "文件已复制并校验，等待 Android 系统授权删除原文件",
                    error.userAction.actionIntent.intentSender
                )
            } catch (_: SecurityException) {
                0
            }
            if (deleted <= 0) {
                MoveOutcome.Partial(destination, source, "文件已复制并校验，但系统未允许删除源文件；原文件已保留")
            } else {
                MoveOutcome.Moved(destination, finalName, copied)
            }
        } catch (error: Exception) {
            MoveOutcome.Failed(error.message ?: "移动失败，源文件未主动删除")
        }
    }

    private fun queryRelativePath(uri: Uri): String? {
        return try {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    if (index >= 0) cursor.getString(index) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun querySize(uri: Uri): Long {
        try {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) {
                        val size = cursor.getLong(index)
                        if (size >= 0L) return size
                    }
                }
            }
        } catch (_: Exception) { }
        try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) {
                        val size = cursor.getLong(index)
                        if (size >= 0L) return size
                    }
                }
            }
        } catch (_: Exception) { }
        return -1L
    }

    private fun uniqueName(collection: Uri, path: String, requested: String): String {
        val dot = requested.lastIndexOf('.')
        val stem = if (dot > 0) requested.substring(0, dot) else requested
        val ext = if (dot > 0) requested.substring(dot) else ""
        var candidate = requested
        var suffix = 1
        while (exists(collection, path, candidate)) {
            candidate = "$stem ($suffix)$ext"
            suffix++
        }
        return candidate
    }

    private fun exists(collection: Uri, path: String, name: String): Boolean {
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?"
        resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), selection, arrayOf(path, name), null)?.use {
            return it.moveToFirst()
        }
        return false
    }

    private fun normalizeRelativePath(value: String): String? {
        val normalized = value.replace('\\', '/').trim('/')
        if (normalized.isBlank()) return null
        val parts = normalized.split('/')
        if (parts.any { it == "." || it == ".." || it.isBlank() }) return null
        return normalized + "/"
    }
}
