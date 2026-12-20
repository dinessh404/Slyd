package com.slyd.companion

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream
import java.io.OutputStream

data class SavedFileResult(
    val displayPath: String,
    val contentUri: Uri,
    val mimeType: String
)

object DownloadSaver {
    fun copyTextToClipboard(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Slyd", text))
    }

    private fun guessMimeType(filename: String): String {
        val ext = filename.substringAfterLast('.', "").lowercase()
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    fun saveIncomingFile(
        context: Context,
        filename: String,
        streamProvider: (OutputStream) -> Long
    ): SavedFileResult {
        val safeName = filename.replace(Regex("[<>:\"/\\\\|?*]"), "_").ifBlank { "slyd-file.bin" }
        val mime = guessMimeType(safeName)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Slyd")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Failed to create MediaStore download entry")
            resolver.openOutputStream(uri)?.use { out ->
                streamProvider(out)
            } ?: error("Failed to open download output stream")
            return SavedFileResult("Downloads/Slyd/$safeName", uri, mime)
        }

        @Suppress("DEPRECATION")
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Slyd"
        )
        if (!dir.exists()) dir.mkdirs()
        val dest = File(dir, safeName)
        dest.outputStream().use { out ->
            streamProvider(out)
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
        return SavedFileResult(dest.absolutePath, uri, mime)
    }

    fun finalizePartFile(
        context: Context,
        partFile: File,
        filename: String
    ): SavedFileResult {
        val safeName = filename.replace(Regex("[<>:\"/\\\\|?*]"), "_").ifBlank { "slyd-file.bin" }
        val mime = guessMimeType(safeName)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/SLYD")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }

                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("Failed to create MediaStore Downloads entry for $safeName")
                var written = 0L
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        partFile.inputStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                written += n
                            }
                            out.flush()
                        }
                    } ?: error("Failed to open MediaStore output stream for $safeName")

                    val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    val updated = resolver.update(uri, done, null, null)
                    if (updated <= 0) {
                        android.util.Log.w("SLYD_NET", "MediaStore IS_PENDING=0 update returned $updated for $uri")
                    }

                    val expectedLen = partFile.length()
                    val verifiedSize = runCatching {
                        resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                    }.getOrDefault(-1L)
                    if (expectedLen > 0L && verifiedSize >= 0L && verifiedSize != expectedLen) {
                        error("Saved file size mismatch for $safeName: mediaStore=$verifiedSize expected=$expectedLen")
                    }
                    if (expectedLen > 0L && written != expectedLen) {
                        error("Incomplete write for $safeName: written=$written expected=$expectedLen")
                    }
                } catch (err: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw err
                }

                android.util.Log.d(
                    "SLYD_NET",
                    "MediaStore saved Downloads/SLYD/$safeName ($written bytes, mime=$mime, uri=$uri)"
                )
                return SavedFileResult("Downloads/SLYD/$safeName", uri, mime)
            }

            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "SLYD"
            )
            if (!dir.exists()) dir.mkdirs()
            val dest = File(dir, safeName)
            var written = 0L
            dest.outputStream().use { out ->
                partFile.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        written += n
                    }
                    out.flush()
                }
            }
            android.util.Log.d(
                "SLYD_NET",
                "Legacy saved ${dest.absolutePath} ($written bytes, mime=$mime)"
            )
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
            return SavedFileResult(dest.absolutePath, uri, mime)
        } catch (err: Throwable) {
            android.util.Log.e("SLYD_NET", "finalizePartFile failed for '$filename': ${err.javaClass.simpleName}: ${err.message}", err)
            throw err
        } finally {
            runCatching { if (partFile.exists()) partFile.delete() }
        }
    }

    fun copyLimited(input: InputStream, output: OutputStream, maxBytes: Long): Long {
        val buf = ByteArray(32 * 1024)
        var remaining = maxBytes
        var total = 0L
        while (remaining > 0) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val n = input.read(buf, 0, toRead)
            if (n <= 0) break
            output.write(buf, 0, n)
            remaining -= n
            total += n
        }
        output.flush()
        return total
    }
}
