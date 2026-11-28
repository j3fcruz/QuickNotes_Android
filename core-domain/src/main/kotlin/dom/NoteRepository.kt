package com.patronhubdevs.quicknotes.domain

import com.patronhubdevs.quicknotes.crypto.MiniJson
import com.patronhubdevs.quicknotes.crypto.StoredRecord
import com.patronhubdevs.quicknotes.crypto.UnlockedVault
import com.patronhubdevs.quicknotes.crypto.VaultException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class SortKey { UPDATED, CREATED, TITLE }

data class NoteQuery(
    val text: String = "", val folderId: String? = null, val tag: String? = null,
    val favoritesOnly: Boolean = false, val color: NoteColor? = null, val trash: Boolean = false,
    val sort: SortKey = SortKey.UPDATED, val descending: Boolean = true,
    /** Locked notes whose re-authentication gate has been passed this session. Others are searchable by title/tags only. */
    val revealedIds: Set<String> = emptySet(),
)

enum class QuarantineReason { UNREADABLE_OR_TAMPERED, MALFORMED, NEWER_VERSION }
/** A record that could not be decoded. It is left untouched in storage; the rest of the vault stays usable (F-03). */
data class QuarantinedRecord(val id: String, val kind: Int, val reason: QuarantineReason)
data class LoadReport(val loaded: Int, val quarantined: List<QuarantinedRecord>)
data class Draft(val title: String, val body: String, val savedAt: Long?)

class VerificationFailedException(msg: String) : Exception(msg)

/**
 * In-memory working set over an [UnlockedVault].
 *
 * THREADING (F-01): every method that touches the vault/database is `suspend` and runs inside [VaultAccess.run]
 * (serialised, off the caller's thread). Reads that only look at the in-memory snapshot ([get], [query], [allTags]) are
 * non-blocking and safe from any thread. Search/sort run on decrypted in-memory data; no plaintext index exists on disk.
 *
 * LOST-UPDATE SAFETY: mutations are expressed as transforms applied to the LATEST stored note inside the serialised
 * section ([edit], [commitContent]) - callers never write back a stale snapshot.
 */
class NoteRepository(
    private val vault: UnlockedVault,
    private val access: VaultAccess,
    private val clock: Clock = Clock.System,
) {
    private val stateLock = Any()
    private var closed = false
    private val _notes = MutableStateFlow<List<Note>>(emptyList())
    private val _folders = MutableStateFlow<List<Folder>>(emptyList())
    private val _quarantined = MutableStateFlow<List<QuarantinedRecord>>(emptyList())
    private val _recovered = MutableStateFlow(0)
    val notes: StateFlow<List<Note>> get() = _notes
    val folders: StateFlow<List<Folder>> get() = _folders
    val quarantined: StateFlow<List<QuarantinedRecord>> get() = _quarantined
    /** Number of drafts auto-applied at unlock (shown once to the user). */
    val recoveredDrafts: StateFlow<Int> get() = _recovered

    // ---- state helpers: never repopulate memory after close() (lock) ----
    private fun setNotes(v: List<Note>) = synchronized(stateLock) { if (!closed) _notes.value = v }
    private fun setFolders(v: List<Folder>) = synchronized(stateLock) { if (!closed) _folders.value = v }
    private fun setQuarantined(v: List<QuarantinedRecord>) = synchronized(stateLock) { if (!closed) _quarantined.value = v }

    // ------------------------------------------------------------------ load

    suspend fun load(): LoadReport = access.run { loadLocked() }

    private fun loadLocked(): LoadReport {
        val q = ArrayList<QuarantinedRecord>()
        val notes = vault.records(Kinds.NOTE).mapNotNull { r -> decode(r, q) { Note.fromJson(it) } }
        val folders = vault.records(Kinds.FOLDER).mapNotNull { r -> decode(r, q) { Folder.fromJson(it) } }.sortedBy { it.name.lowercase() }
        setNotes(notes); setFolders(folders); setQuarantined(q)
        return LoadReport(notes.size + folders.size, q)
    }

    /** Decrypt+parse one record; any failure quarantines THAT record only. A closed vault is not a record problem. */
    private fun <T> decode(r: StoredRecord, q: MutableList<QuarantinedRecord>, parse: (String) -> T): T? = try {
        parse(String(vault.decryptRecord(r), Charsets.UTF_8))
    } catch (e: VaultException) {
        if (!e.isRecordFailure) throw e
        q += QuarantinedRecord(r.id, r.kind, QuarantineReason.UNREADABLE_OR_TAMPERED); null
    } catch (e: UnsupportedNoteVersionException) {
        q += QuarantinedRecord(r.id, r.kind, QuarantineReason.NEWER_VERSION); null
    } catch (e: Exception) {
        q += QuarantinedRecord(r.id, r.kind, QuarantineReason.MALFORMED); null
    }

    // ------------------------------------------------------------------ reads (in-memory, non-blocking)

    fun get(id: String): Note? = _notes.value.firstOrNull { it.id == id }
    fun query(q: NoteQuery): List<Note> = Search.run(_notes.value, q)
    val allTags: Set<String> get() = _notes.value.filter { !it.isTrashed }.flatMap { it.tags }.toSortedSet()

    // ------------------------------------------------------------------ writes

    suspend fun create(title: String = "", body: String = "", folderId: String? = null, color: NoteColor = NoteColor.YELLOW): Note =
        access.run {
            val now = clock.nowMs()
            Note(title = title, body = body, createdAt = now, updatedAt = now, folderId = folderId, color = color).also { saveLocked(it) }
        }

    /** Apply [transform] to the latest version of note [id]; returns the saved note or null if it no longer exists. */
    suspend fun edit(id: String, transform: (Note) -> Note): Note? = access.run { editLocked(id, transform) }

    private fun editLocked(id: String, transform: (Note) -> Note): Note? {
        val cur = _notes.value.firstOrNull { it.id == id } ?: return null
        val next = transform(cur).copy(id = cur.id, updatedAt = clock.nowMs())
        saveLocked(next)
        return next
    }

    private fun saveLocked(n: Note) {
        vault.put(n.id, Kinds.NOTE, n.toJson().toByteArray(Charsets.UTF_8))
        setNotes(_notes.value.filter { it.id != n.id } + n)
    }

    /** Persist editor content onto the latest note (flags/colour/folder changed meanwhile are preserved) and drop its draft. */
    suspend fun commitContent(id: String, title: String, body: String, tags: Set<String>): Note? = access.run {
        val saved = editLocked(id) { it.copy(title = title, body = body, tags = normalizeTags(tags)) }
        if (saved != null) vault.delete(draftId(id))
        saved
    }

    suspend fun trash(id: String) { edit(id) { it.copy(trashedAt = clock.nowMs()) } }
    suspend fun restore(id: String) { edit(id) { it.copy(trashedAt = null) } }
    suspend fun setPinned(id: String, v: Boolean) { edit(id) { it.copy(pinned = v) } }
    suspend fun setFavorite(id: String, v: Boolean) { edit(id) { it.copy(favorite = v) } }
    suspend fun setLocked(id: String, v: Boolean) { edit(id) { it.copy(locked = v) } }
    suspend fun setColor(id: String, c: NoteColor) { edit(id) { it.copy(color = c, colorHex = null) } }
    suspend fun setTags(id: String, tags: Set<String>) { edit(id) { it.copy(tags = normalizeTags(tags)) } }
    suspend fun move(id: String, folderId: String?) { edit(id) { it.copy(folderId = folderId) } }

    /** Save many notes in ONE transaction and read every one back; any failure rolls everything back (import). */
    suspend fun saveAllVerified(list: List<Note>) = access.run {
        try {
            vault.transaction {
                list.forEach { vault.put(it.id, Kinds.NOTE, it.toJson().toByteArray(Charsets.UTF_8)) }
                list.forEach { n ->
                    val raw = vault.get(n.id) ?: throw VerificationFailedException("verification: note missing after write")
                    val back = Note.fromJson(String(raw, Charsets.UTF_8))
                    if (back.title != n.title || back.body != n.body) throw VerificationFailedException("verification: content mismatch")
                }
            }
        } catch (t: Throwable) {
            runCatching { loadLocked() }   // resync memory with the rolled-back store
            throw t
        }
        val ids = list.map { it.id }.toSet()
        setNotes(_notes.value.filter { it.id !in ids } + list)
    }

    /** Permanent delete (only trashed notes unless [force]). */
    suspend fun deletePermanently(id: String, force: Boolean = false) = access.run {
        val n = get(id) ?: return@run
        require(force || n.isTrashed) { "note is not in trash" }
        vault.transaction { vault.delete(id); vault.delete(draftId(id)) }
        setNotes(_notes.value.filter { it.id != id })
    }

    suspend fun emptyTrash() = access.run {
        val doomed = _notes.value.filter { it.isTrashed }
        vault.transaction { doomed.forEach { vault.delete(it.id); vault.delete(draftId(it.id)) } }
        val ids = doomed.map { it.id }.toSet()
        setNotes(_notes.value.filter { it.id !in ids })
    }

    suspend fun createFolder(name: String): Folder = access.run {
        val f = Folder(name = name.trim().ifEmpty { "Untitled" }, createdAt = clock.nowMs())
        vault.put(f.id, Kinds.FOLDER, f.toJson().toByteArray())
        setFolders((_folders.value + f).sortedBy { it.name.lowercase() }); f
    }

    suspend fun deleteFolder(id: String) = access.run {
        val moved = _notes.value.filter { it.folderId == id }.map { it.copy(folderId = null) }
        try {
            vault.transaction {
                moved.forEach { vault.put(it.id, Kinds.NOTE, it.toJson().toByteArray()) }
                vault.delete(id)
            }
        } catch (t: Throwable) { runCatching { loadLocked() }; throw t }
        val ids = moved.map { it.id }.toSet()
        setNotes(_notes.value.map { n -> moved.firstOrNull { it.id == n.id } ?: n })
        setFolders(_folders.value.filter { it.id != id })
    }

    /** Permanently remove records that cannot be read (explicit user action only). */
    suspend fun purgeQuarantined() = access.run {
        val doomed = _quarantined.value
        vault.transaction { doomed.forEach { vault.delete(it.id) } }
        setQuarantined(emptyList())
    }

    // ------------------------------------------------------------------ drafts (encrypted vault records, never files)

    suspend fun saveDraft(noteId: String, title: String, body: String) = access.run {
        vault.put(draftId(noteId), Kinds.DRAFT,
            MiniJson.stringify(linkedMapOf("title" to title, "body" to body, "t" to clock.nowMs())).toByteArray())
    }

    suspend fun readDraft(noteId: String): Draft? = access.run { readDraftLocked(noteId) }

    private fun readDraftLocked(noteId: String): Draft? {
        val raw = try { vault.get(draftId(noteId)) } catch (e: VaultException) { if (e.isRecordFailure) return null else throw e } ?: return null
        return try {
            val m = MiniJson.parse(String(raw)) as Map<*, *>
            Draft(m["title"] as String, m["body"] as String, (m["t"] as? Number)?.toLong())
        } catch (e: Exception) { null }
    }

    suspend fun clearDraft(noteId: String) = access.run { vault.delete(draftId(noteId)) }
    suspend fun pendingDraftIds(): List<String> = access.run { vault.records(Kinds.DRAFT).map { it.id.removePrefix("draft:") } }

    /**
     * Run once after unlock: edits that were only saved as drafts (crash / lock / process death) are applied to their
     * notes so nothing the user typed is lost. Drafts older than the note's last save, and drafts of deleted notes, are dropped.
     */
    suspend fun recoverDrafts(): Int = access.run {
        var applied = 0
        for (r in vault.records(Kinds.DRAFT)) {
            val noteId = r.id.removePrefix("draft:")
            val d = readDraftLocked(noteId)
            val note = get(noteId)
            if (d != null && note != null && !note.isTrashed && (d.savedAt == null || d.savedAt >= note.updatedAt) &&
                (d.title != note.title || d.body != note.body)) {
                editLocked(noteId) { it.copy(title = d.title, body = d.body) }; applied++
            }
            vault.delete(r.id)
        }
        synchronized(stateLock) { if (!closed) _recovered.value = applied }
        applied
    }

    fun acknowledgeRecovered() = synchronized(stateLock) { if (!closed) _recovered.value = 0 }

    /** Drop all decrypted state (called when locking). Later in-flight completions cannot repopulate it. */
    fun close() = synchronized(stateLock) {
        closed = true
        _notes.value = emptyList(); _folders.value = emptyList(); _quarantined.value = emptyList(); _recovered.value = 0
    }

    private fun draftId(noteId: String) = "draft:$noteId"
    private fun normalizeTags(t: Set<String>) = t.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
}

object Search {
    fun run(all: List<Note>, q: NoteQuery): List<Note> {
        val terms = q.text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val filtered = all.asSequence()
            .filter { it.isTrashed == q.trash }
            .filter { q.folderId == null || it.folderId == q.folderId }
            .filter { q.tag == null || q.tag.lowercase() in it.tags }
            .filter { !q.favoritesOnly || it.favorite }
            .filter { q.color == null || it.color == q.color }
            .filter { n ->
                // F-05: the body of a locked, not-yet-revealed note is never searchable (no content oracle).
                val bodyVisible = !n.locked || n.id in q.revealedIds
                terms.all { t -> n.title.lowercase().contains(t) || (bodyVisible && n.body.lowercase().contains(t)) || n.tags.any { it.contains(t) } }
            }
            .toList()
        val cmp: Comparator<Note> = when (q.sort) {
            SortKey.UPDATED -> compareBy { it.updatedAt }
            SortKey.CREATED -> compareBy { it.createdAt }
            SortKey.TITLE -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        }
        val ordered = filtered.sortedWith(if (q.descending) cmp.reversed() else cmp)
        return ordered.sortedByDescending { it.pinned && !q.trash }   // stable: pinned first
    }
}
