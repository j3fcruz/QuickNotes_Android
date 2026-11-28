package com.patronhubdevs.quicknotes.security

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.patronhubdevs.quicknotes.domain.BoundedRead
import java.io.IOException

/** Reads a Storage Access Framework document into memory with the shared 64 MiB bound. Read-only; blocking: call from Dispatchers.IO. */
object SafReader {
    fun read(resolver: ContentResolver, uri: Uri, max: Long = BoundedRead.MAX_BYTES): ByteArray {
        val declared = try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        } catch (e: Exception) { null }                       // size is only an early-reject hint
        val stream = resolver.openInputStream(uri) ?: throw IOException("provider returned no stream")
        return BoundedRead.read(stream, max, declared)
    }
}
