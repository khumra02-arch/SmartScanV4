package com.smartscan.print

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * Sharing through the native Android chooser. Files are exposed as content:// URIs of the app's FileProvider
 * (raw paths are never given out). Several files use ACTION_SEND_MULTIPLE with the full URI list in
 * EXTRA_STREAM *and* in ClipData, which is what lets the chooser grant read permission for every file.
 */
object Sharing {
    const val MAX_FILES = 150

    fun uri(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)

    fun mimeOf(f: File): String = when (f.extension.lowercase()) {
        "pdf" -> "application/pdf"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "txt" -> "text/plain"
        else -> "application/octet-stream"
    }

    /** Shares the files that exist. Returns a message for the user (problem or skipped files), or null when all went fine. */
    fun share(ctx: Context, files: List<File>, title: String = "Share"): String? {
        val ok = files.filter { it.exists() && it.canRead() }
        val skipped = files.size - ok.size
        if (ok.isEmpty()) return "The selected file(s) are missing or cannot be read."
        if (ok.size > MAX_FILES) return "Select at most $MAX_FILES files to share at once."
        return try {
            val uris = ok.map { uri(ctx, it) }
            val mimes = ok.map { mimeOf(it) }.distinct()
            val type = when {
                mimes.size == 1 -> mimes[0]
                mimes.all { it.startsWith("image/") } -> "image/*"
                else -> "*/*" // mixed PDF + pictures
            }
            val clip = ClipData.newUri(ctx.contentResolver, "Documents", uris[0])
            for (i in 1 until uris.size) clip.addItem(ClipData.Item(uris[i]))
            val send = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_STREAM, uris[0]) }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply { putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)) }
            }
            send.type = type
            send.clipData = clip
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val chooser = Intent.createChooser(send, title).apply {
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(chooser)
            if (skipped > 0) "$skipped missing file(s) were left out." else null
        } catch (e: ActivityNotFoundException) {
            "No app can receive this selection."
        } catch (e: SecurityException) {
            "The target app could not get permission to read the files."
        } catch (e: Exception) {
            "Could not share: ${e.message}"
        }
    }
}
