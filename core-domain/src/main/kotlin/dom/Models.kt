package com.patronhubdevs.quicknotes.domain

import com.patronhubdevs.quicknotes.crypto.MiniJson
import java.util.UUID

object Kinds { const val NOTE = 1; const val FOLDER = 2; const val DRAFT = 3 }

enum class NoteColor(val hex: String) {
    YELLOW("#fef9c3"), GREEN("#dcfce7"), BLUE("#dbeafe"), PINK("#fce7f3"), PURPLE("#ede9fe"), ORANGE("#ffedd5"), GREY("#f1f5f9");
    companion object {
        /** Maps an Avernus hex (palette in ui/sticky_note.py) to a label; unknown colours keep the raw hex in Note.colorHex. */
        fun fromHex(hex: String?): NoteColor? = entries.firstOrNull { it.hex.equals(hex, ignoreCase = true) }
    }
}

/** Every field below is encrypted at rest (whole object is the AEAD plaintext). */
data class Note(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val body: String = "",
    val createdAt: Long, val updatedAt: Long,
    val trashedAt: Long? = null,
    val pinned: Boolean = false, val favorite: Boolean = false, val locked: Boolean = false,
    val folderId: String? = null,
    val tags: Set<String> = emptySet(),
    val color: NoteColor = NoteColor.YELLOW, val colorHex: String? = null,
    /** SHA-256 of imported (title,text); makes re-imports idempotent. null for native notes. */
    val sourceHash: String? = null,
    /** Original Avernus fields we preserve but do not use (geo, font_size, icon_file, ...). */
    val sourceMeta: Map<String, Any?> = emptyMap(),
) {
    val isTrashed get() = trashedAt != null

    fun toJson(): String = MiniJson.stringify(linkedMapOf(
        "v" to 1L, "id" to id, "title" to title, "body" to body, "createdAt" to createdAt, "updatedAt" to updatedAt,
        "trashedAt" to trashedAt, "pinned" to pinned, "favorite" to favorite, "locked" to locked, "folderId" to folderId,
        "tags" to tags.sorted(), "color" to color.name, "colorHex" to colorHex, "sourceHash" to sourceHash, "sourceMeta" to sourceMeta))

    companion object {
        /** Highest note-record schema this build understands. Newer records are quarantined, never rewritten. */
        const val SCHEMA_VERSION = 1L

        /** Tolerant decoder: optional fields default; unknown fields ignored; a NEWER schema throws [UnsupportedNoteVersionException]. */
        fun fromJson(s: String): Note {
            val m = MiniJson.parse(s) as? Map<*, *> ?: throw IllegalArgumentException("note is not an object")
            val v = (m["v"] as? Number)?.toLong() ?: 1L
            if (v > SCHEMA_VERSION) throw UnsupportedNoteVersionException(v)
            fun str(k: String) = m[k] as? String
            return Note(
                id = str("id") ?: throw IllegalArgumentException("note without id"),
                title = str("title") ?: "", body = str("body") ?: "",
                createdAt = (m["createdAt"] as? Number)?.toLong() ?: throw IllegalArgumentException("note without createdAt"),
                updatedAt = (m["updatedAt"] as? Number)?.toLong() ?: throw IllegalArgumentException("note without updatedAt"),
                trashedAt = (m["trashedAt"] as? Number)?.toLong(),
                pinned = m["pinned"] as? Boolean ?: false, favorite = m["favorite"] as? Boolean ?: false, locked = m["locked"] as? Boolean ?: false,
                folderId = str("folderId"),
                tags = (m["tags"] as? List<*>)?.mapNotNull { it as? String }?.toSet() ?: emptySet(),
                color = NoteColor.entries.firstOrNull { it.name == str("color") } ?: NoteColor.YELLOW,
                colorHex = str("colorHex"), sourceHash = str("sourceHash"),
                sourceMeta = (m["sourceMeta"] as? Map<*, *>)?.entries?.mapNotNull { (k, v2) -> (k as? String)?.let { it to v2 } }?.toMap() ?: emptyMap(),
            )
        }
    }
}

class UnsupportedNoteVersionException(val version: Long) : Exception("note schema v$version is newer than supported")

data class Folder(val id: String = UUID.randomUUID().toString(), val name: String, val createdAt: Long) {
    fun toJson() = MiniJson.stringify(linkedMapOf("id" to id, "name" to name, "createdAt" to createdAt))
    companion object { fun fromJson(s: String): Folder { val m = MiniJson.parse(s) as Map<*, *>
        return Folder(m["id"] as String, m["name"] as String, m["createdAt"] as Long) } }
}

fun interface Clock { fun nowMs(): Long; companion object { val System = Clock { java.lang.System.currentTimeMillis() } } }
