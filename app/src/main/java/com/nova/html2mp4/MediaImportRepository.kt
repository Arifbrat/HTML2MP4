package com.nova.html2mp4

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale
import java.util.UUID

internal fun resolveSelectedMediaFile(context: Context, uri: Uri): File =
    resolveSelectedMediaFile(uri, File(context.filesDir, "selected-media"))

internal fun resolveSelectedMediaFile(uri: Uri, selectedMediaRoot: File): File {
    require(uri.scheme == "file") { "Yalnız file:// media URI-si selected-media faylına çevrilə bilər." }
    val candidate = File(uri.path ?: throw IllegalArgumentException("Media faylının yolu boşdur."))
    require(isCanonicalFileWithinRoot(candidate, selectedMediaRoot)) {
        "file:// media URI-si yalnız tətbiqin selected-media qovluğundakı mövcud fayla aid ola bilər."
    }
    return candidate.canonicalFile
}

/**
 * Owns selected-media import and provider metadata I/O. Call these methods from
 * the bounded media-import or media-I/O executor, never from the UI thread.
 */
internal class MediaImportRepository(context: Context) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val selectedMediaRoot = File(appContext.filesDir, "selected-media")

    fun queryDisplayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: uri.toString()
        if (uri.scheme != "file") {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && index >= 0) name = cursor.getString(index) ?: name
            }
        }
        return name
    }

    fun isBackgroundVideoSource(localUri: Uri): Boolean = runCatching {
        val file = resolveSelectedMediaFile(localUri, selectedMediaRoot)
        file.inputStream().buffered().use { stream ->
            val header = ByteArray(128)
            var read = 0
            while (read < header.size) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("Media identification was interrupted.")
                }
                val count = stream.read(header, read, header.size - read)
                if (count <= 0) break
                read += count
            }
            isVideoMagicBytes(header.copyOf(read))
        }
    }.getOrDefault(false)

    fun copyPickedUriToAppStorage(
        sourceUri: Uri,
        kind: String,
        originalName: String,
        maxBytes: Long
    ): Uri {
        if (!selectedMediaRoot.exists() && !selectedMediaRoot.mkdirs()) {
            throw IOException("Tətbiqin yaddaşında media qovluğu yaratmaq mümkün olmadı.")
        }
        val extension = originalName.substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
            .takeIf { it.length in 1..10 && it.all(Char::isLetterOrDigit) }
        val suffix = extension?.let { ".$it" } ?: ""
        val target = File(selectedMediaRoot, "$kind-${UUID.randomUUID()}$suffix")
        val temporary = File(selectedMediaRoot, target.name + ".part")
        try {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Media import was interrupted before copying.")
            }
            val reportedSize = runCatching {
                resolver.query(sourceUri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (cursor.moveToFirst() && index >= 0) cursor.getLong(index) else -1L
                } ?: -1L
            }.getOrDefault(-1L)
            if (reportedSize > maxBytes) throw IOException("Fayl ölçüsü icazə verilən həddi keçir.")
            val input = resolver.openInputStream(sourceUri)
                ?: throw IOException("Seçilmiş fayl oxunmadı. Faylı yenidən seçin.")
            var copied = 0L
            input.use { stream ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) {
                            throw InterruptedIOException("Media import was interrupted while copying.")
                        }
                        val count = stream.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > maxBytes) throw IOException("Fayl ölçüsü icazə verilən həddi keçir.")
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (copied <= 0L) throw IOException("Seçilmiş fayl boşdur.")
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Media import was interrupted before finalizing the file.")
            }
            if (!temporary.renameTo(target)) {
                throw IOException("Faylı tətbiqin yaddaşına yazmaq mümkün olmadı.")
            }
            require(isCanonicalFileWithinRoot(target, selectedMediaRoot)) {
                "Imported media target escaped selected-media."
            }
            return Uri.fromFile(target)
        } catch (error: Throwable) {
            if (target.exists()) target.delete()
            throw error
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }
}
