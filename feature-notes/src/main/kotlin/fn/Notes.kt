package com.patronhubdevs.quicknotes.feature.notes

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import com.patronhubdevs.quicknotes.ui.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.patronhubdevs.quicknotes.domain.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

fun NoteColor.compose(dark: Boolean): Color {
    val c = Color(android.graphics.Color.parseColor(hex)); return if (dark) Color(c.red * .28f, c.green * .3f, c.blue * .36f) else c
}

/**
 * Owns the [NotesController] for one unlocked session. All state is exposed as immutable StateFlows; operations run on
 * [viewModelScope] and the serialised vault executor, never on the main thread. Cleared (and its decrypted state dropped)
 * whenever the session locks - the host clears the ViewModelStore.
 */
class NotesViewModel(repo: NoteRepository) : ViewModel() {
    val controller = NotesController(repo, viewModelScope)
    override fun onCleared() { controller.close() }
    companion object {
        fun factory(repo: NoteRepository) = viewModelFactory { initializer { NotesViewModel(repo) } }
    }
}

/** Dashboard: sticky-note card grid with pin/favorite badges, search entry, folder + tag filters, sort and trash. State comes from [NotesController.state] (lifecycle-aware). */
@Composable
fun NotesDashboard(c: NotesController, onOpen: (String) -> Unit, onCreated: (String) -> Unit, onSearch: () -> Unit, onFolders: () -> Unit, modifier: Modifier = Modifier) {
    val ui by c.state.collectAsStateWithLifecycle()
    val f = ui.filter
    var menu by remember { mutableStateOf(false) }; var confirmPurge by remember { mutableStateOf(false) }; var confirmEmpty by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    val dark = isAppDark(); val reduced = LocalReducedMotion.current; val tick = rememberTick()
    val filtersActive = f.favoritesOnly || f.folderId != null || f.tag != null
    LaunchedEffect(ui.error) { ui.error?.let { snack.showSnackbar(it); c.dismissError() } }
    LaunchedEffect(ui.recoveredDrafts) { if (ui.recoveredDrafts > 0) { snack.showSnackbar("Recovered ${ui.recoveredDrafts} unsaved edit(s)"); c.acknowledgeRecovered() } }
    if (confirmPurge) ConfirmDialog("Remove unreadable items?", "${ui.quarantinedCount} item(s) could not be decrypted or read (damaged or from a newer app version). Removing them is permanent.",
        "Remove", onConfirm = { c.purgeQuarantined(); confirmPurge = false }, onDismiss = { confirmPurge = false }, dismissLabel = "Keep", destructive = true)
    if (confirmEmpty) ConfirmDialog("Empty trash?", "Every note in the trash will be deleted permanently.", "Empty trash",
        onConfirm = { c.emptyTrash(); confirmEmpty = false }, onDismiss = { confirmEmpty = false }, destructive = true)
    Scaffold(modifier, containerColor = MaterialTheme.colorScheme.background, contentWindowInsets = WindowInsets(0, 0, 0, 0), snackbarHost = { SnackbarHost(snack) },
        topBar = {
            QnTopBar(if (f.trash) "Trash" else "Notes", actions = {
                IconButton(onClick = onFolders) { Icon(Icons.Default.Folder, "Folders and tags") }
                Box { IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More options") }
                    DropdownMenu(menu, { menu = false }) {
                        SortKey.entries.forEach { k -> DropdownMenuItem(text = { Text("Sort: ${k.name.lowercase()}") }, onClick = { c.updateFilter { it.copy(sort = k) }; menu = false },
                            trailingIcon = { if (f.sort == k) Icon(Icons.Default.Check, "Selected") }) }
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text(if (f.trash) "Show notes" else "Show trash") }, onClick = { c.updateFilter { it.copy(trash = !it.trash) }; menu = false })
                        if (f.trash) DropdownMenuItem(text = { Text("Empty trash") }, onClick = { menu = false; confirmEmpty = true })
                    } }
            })
        },
        floatingActionButton = { if (!f.trash) ExtendedFloatingActionButton(onClick = { if (!ui.creating) { tick(); c.createNote(onCreated) } },
            icon = { Icon(Icons.Default.Add, contentDescription = null) }, text = { Text("New note") }) }) { pad ->
        Column(Modifier.padding(pad).windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
            Surface(onClick = onSearch, shape = QnShapes.medium, color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.x4, vertical = Space.x3).heightIn(min = Space.touch)) {
                Row(Modifier.padding(horizontal = Space.x4), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.x3)) {
                    Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Search notes", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (ui.quarantinedCount > 0) StatusBanner(StatusKind.Warning, "${ui.quarantinedCount} unreadable item(s). Tap to review.",
                Modifier.padding(horizontal = Space.x4).padding(bottom = Space.x2).clickable(role = Role.Button, onClickLabel = "Review unreadable items") { confirmPurge = true })
            LazyRow(contentPadding = PaddingValues(horizontal = Space.x4), horizontalArrangement = Arrangement.spacedBy(Space.x2)) {
                item { QnFilterChip("Favorites", f.favoritesOnly) { c.updateFilter { it.copy(favoritesOnly = !it.favoritesOnly) } } }
                item { QnFilterChip("All", f.folderId == null && f.tag == null) { c.updateFilter { it.copy(folderId = null, tag = null) } } }
                items(ui.folders, key = { it.id }) { fo -> QnFilterChip(fo.name, f.folderId == fo.id) { c.updateFilter { it.copy(folderId = if (it.folderId == fo.id) null else fo.id) } } }
                items(ui.tags, key = { it }) { t -> QnFilterChip("#$t", f.tag == t) { c.updateFilter { it.copy(tag = if (it.tag == t) null else t) } } }
            }
            if (ui.notes.isEmpty()) when {
                f.trash -> EmptyState(Icons.Default.Delete, "Trash is empty", "Deleted notes stay here until you empty the trash.")
                filtersActive -> EmptyState(Icons.Default.FilterList, "No matching notes", "No notes match the current filters.") {
                    QnButton("Clear filters", onClick = { c.updateFilter { it.copy(favoritesOnly = false, folderId = null, tag = null) } }, style = QnButtonStyle.Secondary, fillWidth = false)
                }
                else -> EmptyState(Icons.Default.StickyNote2, "No notes yet", "Capture a thought. Notes are encrypted on this device and never leave it.")
            } else LazyVerticalStaggeredGrid(StaggeredGridCells.Adaptive(168.dp), contentPadding = PaddingValues(start = Space.x4, end = Space.x4, top = Space.x3, bottom = 96.dp),
                verticalItemSpacing = Space.x3, horizontalArrangement = Arrangement.spacedBy(Space.x3)) {
                staggeredItems(ui.notes, key = { it.id }) { n ->
                    NoteCard(n, dark, n.id in ui.revealedIds, { onOpen(n.id) }, { c.toggleTrash(n.id) }, if (reduced) Modifier else Modifier.animateItem())
                }
            }
        }
    }
}

@Composable
private fun QnFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected, onClick, { Text(label) }, leadingIcon = if (selected) { { Icon(Icons.Default.Check, contentDescription = null, Modifier.size(18.dp)) } } else null)
}

@Composable
fun NoteCard(n: Note, dark: Boolean, revealed: Boolean, onClick: () -> Unit, onTrashOrRestore: () -> Unit, modifier: Modifier = Modifier) {
    val bg = n.color.compose(dark); val fg = if (dark) Color(0xFFE6EBF5) else Color(0xFF1A1A1A)
    val hidden = n.locked && !revealed
    Card(modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open note", onClick = onClick), shape = QnShapes.medium,
        colors = CardDefaults.cardColors(containerColor = bg, contentColor = fg), border = BorderStroke(1.dp, fg.copy(alpha = 0.12f))) {
        Column(Modifier.padding(start = Space.x3, end = Space.x1, top = Space.x3)) {
            Row(Modifier.padding(end = Space.x2), verticalAlignment = Alignment.Top) {
                Text(n.title.ifBlank { "Untitled" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (n.pinned) Icon(Icons.Default.PushPin, "Pinned", Modifier.padding(start = Space.x1).size(16.dp))
                if (n.favorite) Icon(Icons.Default.Star, "Favorite", Modifier.padding(start = Space.x1).size(16.dp))
                if (n.locked) Icon(Icons.Default.Lock, "Locked", Modifier.padding(start = Space.x1).size(16.dp))
            }
            Spacer(Modifier.height(Space.x1))
            Text(if (hidden) "Locked note" else n.body.take(220), Modifier.padding(end = Space.x2), style = MaterialTheme.typography.bodyMedium, maxLines = 8, overflow = TextOverflow.Ellipsis)
            if (n.tags.isNotEmpty()) Text(n.tags.joinToString(" ") { "#$it" }, Modifier.padding(top = Space.x2, end = Space.x2), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(n.updatedAt)), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                IconButton(onClick = onTrashOrRestore) { Icon(if (n.isTrashed) Icons.Default.Restore else Icons.Default.Delete, if (n.isTrashed) "Restore note" else "Move to trash", Modifier.size(20.dp)) }
            }
        }
    }
}

@Composable
private fun ColorSwatch(color: Color, name: String, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(Space.touch).selectable(selected = selected, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = "Colour $name" }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(color).border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Default.Check, contentDescription = null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * Editor. Composition is side-effect free: the controller is acquired in a DisposableEffect, typing is pushed to the
 * [EditorController] (debounced encrypted draft + single idempotent commit), and leaving the screen / stopping the Activity
 * only asks the controller to flush - the work finishes on the ViewModel scope even after this composable is gone.
 */
@Composable
fun NoteEditor(c: NotesController, noteId: String, onBack: () -> Unit, onCopy: (String) -> Unit, modifier: Modifier = Modifier) {
    var ed by remember(noteId) { mutableStateOf<EditorController?>(null) }
    // Tri-state: pending (ed == null && !denied) renders nothing for one frame; only an explicit refusal leaves the screen.
    // (Bug fixed in 1.0.2: a "resolved" flag was already true when the first-composition LaunchedEffect ran, so the editor
    // bounced straight back to the dashboard and the "+" button looked dead.)
    var denied by remember(noteId) { mutableStateOf(false) }
    DisposableEffect(noteId) {
        val acquired = c.editorFor(noteId)
        ed = acquired; denied = acquired == null
        onDispose { c.closeEditor(noteId) }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, noteId) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) c.flushEditors() }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    val e = ed
    if (e == null) { LaunchedEffect(denied) { if (denied) onBack() }; return }

    val st by e.state.collectAsStateWithLifecycle()
    val notes by c.allNotes.collectAsStateWithLifecycle()
    val note = notes.firstOrNull { it.id == noteId }
    // Local text state keeps the cursor stable while typing; it is re-seeded once if a recovered draft arrives.
    var title by remember(e) { mutableStateOf(st.title) }; var body by remember(e) { mutableStateOf(st.body) }; var tagText by remember(e) { mutableStateOf(st.tagText) }
    LaunchedEffect(st.draftRecovered) { if (st.draftRecovered) { title = st.title; body = st.body } }
    LaunchedEffect(st.missing) { if (st.missing) onBack() }
    var preview by remember { mutableStateOf(false) }; var menu by remember { mutableStateOf(false) }
    val dark = isAppDark()
    val bg = (note?.color ?: NoteColor.YELLOW).compose(dark)
    val ink = MaterialTheme.colorScheme.onBackground; val hint = MaterialTheme.colorScheme.onSurfaceVariant
    val pinned = note?.pinned ?: false; val fav = note?.favorite ?: false; val locked = note?.locked ?: false
    Scaffold(modifier, containerColor = bg, contentWindowInsets = WindowInsets(0, 0, 0, 0), topBar = {
        QnTopBar(when (st.status) {
            EditorController.SaveStatus.SAVED -> if (st.draftRecovered) "Recovered draft saved" else "Saved"
            EditorController.SaveStatus.EDITING -> "Editing…"; EditorController.SaveStatus.SAVING -> "Saving…"
            EditorController.SaveStatus.ERROR -> "Not saved — retrying" }, onBack = onBack, actions = {
            IconButton(onClick = { preview = !preview }) { Icon(if (preview) Icons.Default.Edit else Icons.Default.Visibility, if (preview) "Edit note" else "Preview Markdown") }
            IconButton(onClick = { c.setPinned(noteId, !pinned) }) {
                Icon(if (pinned) Icons.Default.PushPin else Icons.Outlined.PushPin, if (pinned) "Unpin note" else "Pin note", tint = if (pinned) MaterialTheme.colorScheme.primary else LocalContentColor.current) }
            IconButton(onClick = { c.setFavorite(noteId, !fav) }) {
                Icon(if (fav) Icons.Default.Star else Icons.Outlined.StarBorder, if (fav) "Remove from favorites" else "Add to favorites", tint = if (fav) MaterialTheme.colorScheme.primary else LocalContentColor.current) }
            Box { IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More options") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text(if (locked) "Remove lock" else "Lock note") }, leadingIcon = { Icon(if (locked) Icons.Default.LockOpen else Icons.Default.Lock, null) }, onClick = { menu = false; c.setLocked(noteId, !locked) })
                    DropdownMenuItem(text = { Text("Copy text") }, leadingIcon = { Icon(Icons.Default.ContentCopy, null) }, onClick = { menu = false; onCopy(body) })
                } }
        })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).padding(horizontal = Space.x4)) {
            Spacer(Modifier.height(Space.x3))
            BasicTextField(title, { title = it; e.onTitleChange(it) }, textStyle = MaterialTheme.typography.headlineSmall.copy(color = ink), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                decorationBox = { inner -> Box { if (title.isEmpty()) Text("Title", style = MaterialTheme.typography.headlineSmall, color = hint); inner() } }, modifier = Modifier.fillMaxWidth().heightIn(min = Space.touch))
            Spacer(Modifier.height(Space.x2))
            if (preview) MarkdownView(body, Modifier.weight(1f).fillMaxWidth())
            else BasicTextField(body, { body = it; e.onBodyChange(it) }, textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                decorationBox = { inner -> Box { if (body.isEmpty()) Text("Write in Markdown…", style = MaterialTheme.typography.bodyLarge, color = hint); inner() } }, modifier = Modifier.weight(1f).fillMaxWidth())
            QnTextField(tagText, { tagText = it; e.onTagsChange(it) }, "Tags (comma separated)", Modifier.padding(top = Space.x2))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.x1), modifier = Modifier.padding(vertical = Space.x1)) {
                items(NoteColor.entries.toList()) { col -> ColorSwatch(col.compose(dark), col.name.lowercase().replace('_', ' '), (note?.color ?: NoteColor.YELLOW) == col) { c.setColor(noteId, col) } }
            }
        }
    }
}

@Composable
fun MarkdownView(src: String, modifier: Modifier = Modifier) {
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(Markdown.parse(src)) { b ->
            when (b) {
                is MdBlock.Heading -> Text(styled(b.spans), fontSize = (28 - b.level * 3).sp, fontWeight = FontWeight.Bold)
                is MdBlock.Bullet -> Text((when (b.checked) { true -> "☑ "; false -> "☐ "; null -> "• " }).let { p -> buildAnnotatedString { append(p); append(styled(b.spans)) } })
                is MdBlock.Quote -> Text(styled(b.spans), fontStyle = FontStyle.Italic, modifier = Modifier.padding(start = 12.dp))
                is MdBlock.Code -> Text(b.text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().background(Color(0x22000000)).padding(8.dp))
                is MdBlock.Paragraph -> Text(styled(b.spans))
            }
        }
    }
}
private fun styled(spans: List<MdSpan>) = buildAnnotatedString {
    spans.forEach { s -> withStyle(SpanStyle(fontWeight = if (s.bold) FontWeight.Bold else null, fontStyle = if (s.italic) FontStyle.Italic else null,
        fontFamily = if (s.code) FontFamily.Monospace else null, background = if (s.code) Color(0x22000000) else Color.Unspecified)) { append(s.text) } }
}

@Composable
fun SearchScreen(c: NotesController, onOpen: (String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    var q by remember { mutableStateOf("") }
    val notes by c.allNotes.collectAsStateWithLifecycle(); val revealed by c.revealedIds.collectAsStateWithLifecycle()
    // Matching runs off the main thread on the in-memory snapshot; bodies of locked, un-revealed notes are never matched (F-05).
    // (LaunchedEffect + state instead of produceState: lint's ProduceStateDoesNotAssignValue rejected every produceState form here.)
    var results by remember { mutableStateOf(emptyList<Note>()) }
    LaunchedEffect(q, notes, revealed) {
        results = if (q.isBlank()) emptyList() else withContext(Dispatchers.Default) { c.search(q) }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column {
                Row(Modifier.windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(horizontal = Space.x1, vertical = Space.x2),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    OutlinedTextField(q, { q = it }, Modifier.weight(1f).padding(end = Space.x3).focusRequester(focus), placeholder = { Text("Search titles, text, tags") }, singleLine = true, shape = QnShapes.medium,
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = if (q.isNotEmpty()) { { IconButton(onClick = { q = "" }) { Icon(Icons.Default.Close, "Clear search") } } } else null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        when {
            q.isBlank() -> EmptyState(Icons.Default.Search, "Search your notes", "Find notes by title, text or tag. The text of locked notes is searched only after you open them.")
            results.isEmpty() -> EmptyState(Icons.Default.SearchOff, "No results", "Nothing matches “$q”.")
            else -> LazyColumn(Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
                items(results, key = { it.id }) { n -> ListItem(headlineContent = { Text(n.title.ifBlank { "Untitled" }) },
                    supportingContent = { Text(if (n.locked && n.id !in revealed) "Locked note" else n.body.take(80), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = if (n.locked) { { Icon(Icons.Default.Lock, "Locked") } } else null,
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(role = Role.Button, onClickLabel = "Open note") { onOpen(n.id) }) }   // onOpen = the single gate in the host (re-auth for locked notes)
            }
        }
    }
}

@Composable
fun FoldersAndTagsScreen(c: NotesController, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ui by c.state.collectAsStateWithLifecycle(); val notes by c.allNotes.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf("") }; var deleting by remember { mutableStateOf<Folder?>(null) }
    deleting?.let { fo -> ConfirmDialog("Delete folder “${fo.name}”?", "The notes inside are kept; they just no longer belong to a folder.", "Delete",
        onConfirm = { c.deleteFolder(fo.id); deleting = null }, onDismiss = { deleting = null }, destructive = true) }
    fun add() { if (name.isNotBlank()) { c.createFolder(name); name = "" } }
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        QnTopBar("Folders & tags", onBack = onBack)
        ContentColumn(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.x2), verticalAlignment = Alignment.Top) {
                QnTextField(name, { name = it }, "New folder", Modifier.weight(1f), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }))
                QnButton("Add", onClick = ::add, enabled = name.isNotBlank(), fillWidth = false, modifier = Modifier.padding(top = Space.x1))
            }
            QnSection("Folders") {
                if (ui.folders.isEmpty()) Text("No folders yet.", Modifier.padding(Space.x4), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ui.folders.forEachIndexed { i, f ->
                    if (i > 0) RowDivider()
                    ListItem(headlineContent = { Text(f.name) }, supportingContent = { Text("${notes.count { it.folderId == f.id && !it.isTrashed }} notes") },
                        leadingContent = { Icon(Icons.Default.Folder, null) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        trailingContent = { IconButton(onClick = { deleting = f }) { Icon(Icons.Default.Delete, "Delete folder ${f.name}") } })
                }
            }
            QnSection("Tags") {
                Text(ui.tags.joinToString("  ") { "#$it" }.ifEmpty { "No tags yet. Add tags in the note editor." }, Modifier.padding(Space.x4), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
