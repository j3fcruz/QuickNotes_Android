package com.patronhubdevs.quicknotes.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class NotesFilter(
    val folderId: String? = null, val tag: String? = null, val favoritesOnly: Boolean = false,
    val trash: Boolean = false, val sort: SortKey = SortKey.UPDATED,
)

enum class OpenDecision { ALLOWED, NEEDS_AUTH, NOT_FOUND }

/** Immutable snapshot rendered by the dashboard. Contains no blocking handles. */
data class NotesUiState(
    val notes: List<Note> = emptyList(), val folders: List<Folder> = emptyList(), val tags: List<String> = emptyList(),
    val filter: NotesFilter = NotesFilter(), val revealedIds: Set<String> = emptySet(),
    val quarantinedCount: Int = 0, val recoveredDrafts: Int = 0, val creating: Boolean = false, val error: String? = null,
)

/**
 * Presentation logic for notes (the Android NotesViewModel is a thin holder around this class so everything here is
 * unit-tested on the JVM). No method blocks: reads use the in-memory snapshot, writes are launched on [scope] and go
 * through the serialised [NoteRepository] (F-01).
 *
 * [scope] is the owner's long-lived scope (viewModelScope): operations started here complete even if the screen that
 * triggered them is disposed (e.g. leaving the editor).
 */
class NotesController(
    internal val repo: NoteRepository,
    private val scope: CoroutineScope,
    private val draftDebounceMs: Long = 600,
    private val createCooldownMs: Long = 300,
) {
    private data class Local(
        val filter: NotesFilter = NotesFilter(), val revealed: Set<String> = emptySet(),
        val creating: Boolean = false, val error: String? = null,
    )

    private val local = MutableStateFlow(Local())
    private val creating = AtomicBoolean(false)
    private val editors = ConcurrentHashMap<String, EditorController>()
    private val newNotes: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val uiJob = SupervisorJob()
    private val uiScope = CoroutineScope(scope.coroutineContext + uiJob)

    val allNotes: StateFlow<List<Note>> get() = repo.notes
    val revealedIds: StateFlow<Set<String>> get() = revealedFlow

    private val revealedFlow: StateFlow<Set<String>> =
        kotlinx.coroutines.flow.combine(local, local) { l, _ -> l.revealed }.stateIn(uiScope, SharingStarted.Eagerly, emptySet())

    val state: StateFlow<NotesUiState> =
        combine(repo.notes, repo.folders, repo.quarantined, repo.recoveredDrafts, local) { notes, folders, q, rec, l ->
            val f = l.filter
            NotesUiState(
                notes = Search.run(notes, NoteQuery(folderId = f.folderId, tag = f.tag, favoritesOnly = f.favoritesOnly,
                    trash = f.trash, sort = f.sort, revealedIds = l.revealed)),
                folders = folders,
                tags = notes.filter { !it.isTrashed }.flatMap { it.tags }.toSortedSet().toList(),
                filter = f, revealedIds = l.revealed, quarantinedCount = q.size, recoveredDrafts = rec,
                creating = l.creating, error = l.error,
            )
        }.stateIn(uiScope, SharingStarted.Eagerly, NotesUiState())

    fun updateFilter(f: (NotesFilter) -> NotesFilter) = local.update { it.copy(filter = f(it.filter)) }
    fun dismissError() = local.update { it.copy(error = null) }
    fun acknowledgeRecovered() = repo.acknowledgeRecovered()
    private fun fail(msg: String) = local.update { it.copy(error = msg) }

    private fun launchOp(what: String, block: suspend () -> Unit): Job = scope.launch {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { fail("$what failed") }
    }

    // ---------------------------------------------------------------- create (single-flight: repeated taps are ignored)

    /** @return the launched job, or null when a creation is already in flight (duplicate tap ignored). */
    fun createNote(onCreated: (String) -> Unit): Job? {
        if (!creating.compareAndSet(false, true)) return null
        local.update { it.copy(creating = true) }
        return scope.launch {
            try {
                val f = local.value.filter.folderId?.takeIf { id -> repo.folders.value.any { it.id == id } }
                val n = repo.create(folderId = f)
                newNotes += n.id
                onCreated(n.id)
                if (createCooldownMs > 0) delay(createCooldownMs)   // swallow taps that land before the screen switches
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail("Could not create the note") }
            finally { creating.set(false); local.update { it.copy(creating = false) } }
        }
    }

    // ---------------------------------------------------------------- organise

    fun setPinned(id: String, v: Boolean) = launchOp("Pin") { repo.setPinned(id, v) }
    fun setFavorite(id: String, v: Boolean) = launchOp("Favorite") { repo.setFavorite(id, v) }
    fun setColor(id: String, c: NoteColor) = launchOp("Colour") { repo.setColor(id, c) }
    fun setTags(id: String, tags: Set<String>) = launchOp("Tags") { repo.setTags(id, tags) }
    fun moveToFolder(id: String, folderId: String?) = launchOp("Move") { repo.move(id, folderId) }
    fun toggleTrash(id: String) = launchOp("Trash") {
        val n = repo.get(id) ?: return@launchOp
        if (n.isTrashed) repo.restore(id) else repo.trash(id)
    }
    fun deletePermanently(id: String) = launchOp("Delete") { editors.remove(id); repo.deletePermanently(id) }
    fun emptyTrash() = launchOp("Empty trash") { repo.emptyTrash() }
    fun createFolder(name: String) = launchOp("Create folder") { repo.createFolder(name) }
    fun deleteFolder(id: String) = launchOp("Delete folder") {
        if (local.value.filter.folderId == id) updateFilter { it.copy(folderId = null) }
        repo.deleteFolder(id)
    }
    fun purgeQuarantined() = launchOp("Remove unreadable notes") { repo.purgeQuarantined() }

    /**
     * Locking a note keeps it open for this session. Removing the lock requires the re-authentication gate
     * to have been passed (otherwise anyone holding the unlocked phone could simply unlock it).
     * @return false if refused
     */
    fun setLocked(id: String, locked: Boolean): Boolean {
        if (!locked && requestOpen(id) != OpenDecision.ALLOWED) { fail("Unlock the note first"); return false }
        if (locked) markRevealed(id)
        launchOp("Lock") { repo.setLocked(id, locked) }
        return true
    }

    // ---------------------------------------------------------------- locked-note gate (F-05)

    /** The ONLY way into a note: dashboard, search, deep paths all go through this decision. */
    fun requestOpen(id: String): OpenDecision {
        val n = repo.get(id) ?: return OpenDecision.NOT_FOUND
        return if (n.locked && id !in local.value.revealed) OpenDecision.NEEDS_AUTH else OpenDecision.ALLOWED
    }
    fun markRevealed(id: String) = local.update { it.copy(revealed = it.revealed + id) }

    /** Search never matches the body of a locked, unrevealed note. */
    fun search(text: String): List<Note> =
        Search.run(repo.notes.value, NoteQuery(text = text, revealedIds = local.value.revealed))

    // ---------------------------------------------------------------- editors

    /** Returns the (cached) editor for [id], or null when the note is missing or still behind its lock. Non-blocking. */
    fun editorFor(id: String): EditorController? {
        if (requestOpen(id) != OpenDecision.ALLOWED) return null
        val note = repo.get(id) ?: return null
        val ed = editors.computeIfAbsent(id) { EditorController(repo, scope, id, note, draftDebounceMs).also { it.start() } }
        ed.generation.incrementAndGet()
        return ed
    }

    /**
     * Commit pending edits (exactly once) and release the editor. Safe to call repeatedly and from onDispose: the work
     * runs on [scope], and re-opening the same note meanwhile keeps the editor alive. A brand-new note that was
     * never written to is discarded instead of leaving an empty note behind.
     */
    fun closeEditor(id: String): Job? {
        val ed = editors[id] ?: return null
        val gen = ed.generation.get()
        return scope.launch {
            ed.commit()
            if (ed.generation.get() != gen) return@launch          // re-opened in the meantime
            editors.remove(id, ed)
            if (newNotes.remove(id)) {
                val n = repo.get(id)
                if (n != null && n.title.isBlank() && n.body.isBlank() && n.tags.isEmpty() && !n.pinned && !n.favorite && !n.locked) {
                    try { repo.deletePermanently(id, force = true) } catch (e: CancellationException) { throw e } catch (e: Exception) { /* keep it */ }
                }
            }
        }
    }

    fun flushEditors() { editors.values.forEach { it.flush() } }

    /** Called when the session locks / the owner goes away. Pending commits still finish on [scope]. */
    fun close() {
        flushEditors()
        editors.clear()
        newNotes.clear()
        local.value = Local()
        uiJob.cancel()
    }
}

/**
 * One open note editor. All persistence is asynchronous on the owner's scope; state is an immutable [State] flow.
 *  - [commit] is single-flight and idempotent: it writes only when content differs from what is already persisted, so
 *    back + onStop + onDispose firing together produce exactly one write.
 *  - commits are applied to the LATEST note ([NoteRepository.commitContent]), so pin/favourite/colour changed meanwhile
 *    are never overwritten by a stale snapshot.
 *  - while editing, a debounced encrypted draft is stored in the vault; it is cleared by a successful commit and
 *    applied automatically after the next unlock if the app died before the commit.
 */
class EditorController internal constructor(
    private val repo: NoteRepository, private val scope: CoroutineScope, val noteId: String,
    initial: Note, private val debounceMs: Long,
) {
    enum class SaveStatus { SAVED, EDITING, SAVING, ERROR }
    data class State(
        val title: String, val body: String, val tagText: String,
        val status: SaveStatus = SaveStatus.SAVED, val draftRecovered: Boolean = false, val missing: Boolean = false,
    )
    private data class Content(val title: String, val body: String, val tags: Set<String>)

    internal val generation = AtomicInteger(0)
    private val commitMutex = Mutex()
    @Volatile private var baseline = Content(initial.title, initial.body, initial.tags)
    @Volatile private var draftJob: Job? = null
    @Volatile private var touched = false
    private val _state = MutableStateFlow(State(initial.title, initial.body, initial.tags.sorted().joinToString(", ")))
    val state: StateFlow<State> get() = _state

    private fun content(s: State) = Content(s.title, s.body, parseTags(s.tagText))
    private fun parseTags(t: String) = t.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    /** Recover a draft left by an interrupted session, unless the user already started typing. */
    internal fun start() {
        scope.launch {
            val d = try { repo.readDraft(noteId) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            val note = repo.get(noteId)
            if (d != null && note != null && (d.savedAt == null || d.savedAt >= note.updatedAt) && (d.title != note.title || d.body != note.body)) {
                _state.update { cur ->
                    if (touched) cur else cur.copy(title = d.title, body = d.body, draftRecovered = true, status = SaveStatus.EDITING)
                }
            }
        }
    }

    fun onTitleChange(v: String) = edit { it.copy(title = v) }
    fun onBodyChange(v: String) = edit { it.copy(body = v) }
    fun onTagsChange(v: String) = edit { it.copy(tagText = v) }

    private fun edit(f: (State) -> State) {
        touched = true
        _state.update { s -> val n = f(s); n.copy(status = if (content(n) == baseline) SaveStatus.SAVED else SaveStatus.EDITING) }
        scheduleDraft()
    }

    private fun scheduleDraft() {
        draftJob?.cancel()
        if (content(_state.value) == baseline) { draftJob = null; return }
        draftJob = scope.launch {
            delay(debounceMs)
            val s = _state.value
            if (content(s) == baseline) return@launch                      // already committed: never resurrect a draft
            try { repo.saveDraft(noteId, s.title, s.body) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { /* status stays EDITING; commit will retry */ }
        }
    }

    /** Fire-and-forget commit on the owner's scope (survives composition disposal). */
    fun flush(): Job = scope.launch { commit() }

    /** @return true if something was written */
    suspend fun commit(): Boolean = commitMutex.withLock {
        draftJob?.cancelAndJoin(); draftJob = null
        val s = _state.value
        val cur = content(s)
        if (cur == baseline) {
            if (s.status != SaveStatus.SAVED) _state.update { it.copy(status = SaveStatus.SAVED) }
            return@withLock false
        }
        _state.update { it.copy(status = SaveStatus.SAVING) }
        try {
            val saved = repo.commitContent(noteId, cur.title, cur.body, cur.tags)
            if (saved == null) { _state.update { it.copy(missing = true, status = SaveStatus.ERROR) }; return@withLock false }
            baseline = cur
            var typedMeanwhile = false
            _state.update { st ->
                if (content(st) == cur) st.copy(status = SaveStatus.SAVED) else { typedMeanwhile = true; st.copy(status = SaveStatus.EDITING) }
            }
            if (typedMeanwhile) scheduleDraft()
            true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { _state.update { it.copy(status = SaveStatus.ERROR) }; false }
    }
}
