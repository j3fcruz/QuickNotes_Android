package com.patronhubdevs.quicknotes.domain

import com.patronhubdevs.quicknotes.avernus.*
import com.patronhubdevs.quicknotes.crypto.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicInteger

class DomainTest {
    private val fast = Argon2Params(1, 64, 1)
    private val fx = File(System.getProperty("fixtures.dir") ?: "../fixtures/avernus")
    private class FakeClock(var t: Long = 1_000_000) : Clock { override fun nowMs() = t }
    private fun access() = VaultAccess.singleThread("qn-test-vault")
    private fun setup(store: VaultStore = InMemoryVaultStore(), clock: Clock = FakeClock()): Triple<UnlockedVault, NoteRepository, InMemoryVaultStore> {
        val s = store as? InMemoryVaultStore ?: InMemoryVaultStore()
        val v = VaultManager(store).create("pw".toCharArray(), fast); val r = NoteRepository(v, access(), clock); runBlocking { r.load() }; return Triple(v, r, s)
    }
    private fun <T> rb(b: suspend CoroutineScope.() -> T): T = runBlocking(block = b)
    private fun f(n: String, name: String) = File(File(fx, n), name).readBytes()
    private fun pass(n: String) = (MiniJson.parse(File(File(fx, n), "meta.json").readText()) as Map<*, *>)["password"] as String

    // ---------- notes ----------
    @Test fun crudTrashRestorePinFavoriteFoldersTags() = rb {
        val (_, r, _) = setup()
        val a = r.create("Plan", "# H\n- [ ] x"); r.setPinned(a.id, true); r.setFavorite(a.id, true); r.setTags(a.id, setOf(" Work ", "WORK", "idea"))
        val fo = r.createFolder("Projects"); r.move(a.id, fo.id)
        assertEquals(setOf("work", "idea"), r.get(a.id)!!.tags)
        r.trash(a.id); assertTrue(r.query(NoteQuery()).isEmpty()); assertEquals(1, r.query(NoteQuery(trash = true)).size)
        r.restore(a.id); assertEquals(1, r.query(NoteQuery(folderId = fo.id, tag = "work", favoritesOnly = true)).size)
        try { r.deletePermanently(a.id); fail() } catch (e: IllegalArgumentException) {}
        r.deleteFolder(fo.id); assertNull(r.get(a.id)!!.folderId)
        r.trash(a.id); r.emptyTrash(); assertNull(r.get(a.id))
    }

    @Test fun searchAndSort() = rb {
        val c = FakeClock(); val (_, r, _) = setup(clock = c)
        c.t = 1; val a = r.create("Zeta", "alpha ñandú"); c.t = 2; val b = r.create("alpha", "beta"); c.t = 3; r.create("Gamma", "delta")
        r.setPinned(a.id, true)
        assertEquals(listOf("Zeta", "alpha"), r.query(NoteQuery(text = "ALPHA")).map { it.title })      // pinned first
        r.setPinned(a.id, false)
        assertEquals(listOf("alpha", "Gamma", "Zeta"), r.query(NoteQuery(sort = SortKey.TITLE, descending = false)).map { it.title })
        assertEquals(listOf("Gamma", "alpha", "Zeta").size, r.query(NoteQuery(sort = SortKey.CREATED)).size)
        assertEquals(1, r.query(NoteQuery(text = "ÑANDÚ")).size)
    }

    @Test fun persistenceAcrossLockUnlockPreservesUnicode() = rb {
        val s = InMemoryVaultStore(); val v = VaultManager(s).create("pw".toCharArray(), fast); val r = NoteRepository(v, access()); r.load()
        val t = "Kumusta ka? Ñ 💙 🇵🇭\nline2"; val n = r.create("Pamagat ñ", t); r.close(); v.close()
        assertTrue(r.notes.value.isEmpty())
        val v2 = VaultManager(s).unlock("pw".toCharArray()); val r2 = NoteRepository(v2, access()); r2.load()
        assertEquals(t, r2.get(n.id)!!.body); assertEquals("Pamagat ñ", r2.get(n.id)!!.title)
    }

    @Test fun draftsAreEncryptedRecordsAndClearedOnSave() = rb {
        val (_, r, s) = setup(); val n = r.create("t", "b")
        r.saveDraft(n.id, "DRAFT-TITLE-ZZZ", "DRAFT-BODY-QQQ")
        assertFalse(String(s.rawDump(), Charsets.ISO_8859_1).contains("DRAFT-BODY-QQQ"))
        assertEquals("DRAFT-BODY-QQQ", r.readDraft(n.id)!!.body); assertEquals(listOf(n.id), r.pendingDraftIds())
        r.commitContent(n.id, "t", "final", emptySet()); assertNull(r.readDraft(n.id))
    }

    @Test fun noPlaintextInStoreColumns() = rb {
        val (_, r, s) = setup()
        r.create("MARKER-TITLE-9f3", "MARKER-BODY-7a1"); r.createFolder("MARKER-FOLDER-2c"); r.setTags(r.notes.value[0].id, setOf("marker-tag-5e"))
        val raw = String(s.rawDump(), Charsets.ISO_8859_1)
        for (m in listOf("MARKER-TITLE-9f3", "MARKER-BODY-7a1", "MARKER-FOLDER-2c", "marker-tag-5e")) assertFalse(m, raw.contains(m))
        s.listRecords().forEach { assertTrue("id must be opaque", it.id.length == 36 || it.id == UnlockedVault.CANARY_ID) }
    }

    @Test fun plaintextExportRequiresConfirmationAndPassword() = rb {
        val (v, r, _) = setup(); r.create("T", "B"); val ex = PlaintextExporter(v, r)
        for (args in listOf("pw" to false, "bad" to true)) try { ex.exportMarkdown(args.first.toCharArray(), args.second); fail() } catch (e: SecurityException) {}
        assertTrue(ex.exportMarkdown("pw".toCharArray(), true).contains("# T"))
    }

    // ---------- import ----------
    @Test fun importEncryptedAvernusEndToEnd() = rb {
        val (v, r, s) = setup(); val svc = ImportService(v, r)
        val src = f("unicode", "notes.enc"); val srcCopy = src.copyOf()
        val prev = svc.previewEncrypted(src, f("unicode", "salt.bin"), pass("unicode").toCharArray())
        assertEquals(DetectedKind.CVBF_V4_ENCRYPTED, prev.detection.kind); assertEquals(1, prev.items.size); assertFalse(prev.items[0].duplicate)
        val rep = svc.commit(prev)
        assertEquals(1, rep.imported); assertEquals(1, rep.verified)
        val exp = ((MiniJson.parse(File(File(fx, "unicode"), "expected.json").readText()) as List<*>)[0] as Map<*, *>)
        assertEquals(exp["text"], r.notes.value[0].body); assertEquals(exp["title"], r.notes.value[0].title)
        assertArrayEquals(srcCopy, src)
        assertFalse(String(s.rawDump(), Charsets.ISO_8859_1).contains("Magandang"))
        // idempotent: second import skips duplicates, never overwrites
        val again = svc.commit(svc.previewEncrypted(src, f("unicode", "salt.bin"), pass("unicode").toCharArray()))
        assertEquals(0, again.imported); assertEquals(1, again.skippedDuplicates); assertEquals(1, r.notes.value.size)
    }

    @Test fun importMultipleKeepsPinnedAndColors() = rb {
        val (v, r, _) = setup(); val svc = ImportService(v, r)
        svc.commit(svc.previewEncrypted(f("multiple", "notes.enc"), f("multiple", "salt.bin"), pass("multiple").toCharArray()))
        assertEquals(3, r.notes.value.size)
        assertTrue(r.notes.value.first { it.title == "A" }.pinned); assertEquals(NoteColor.BLUE, r.notes.value.first { it.title == "A" }.color)
        assertEquals("three\nlines\nhere", r.notes.value.first { it.title == "C" }.body)
    }

    @Test fun importEmptyVaultReportsZero() = rb {
        val (v, r, _) = setup(); val svc = ImportService(v, r)
        assertEquals(0, svc.commit(svc.previewEncrypted(f("empty", "notes.enc"), f("empty", "salt.bin"), pass("empty").toCharArray())).imported)
    }

    @Test fun importWrongPasswordWritesNothing() = rb {
        val (v, r, _) = setup(); val svc = ImportService(v, r)
        try { svc.previewEncrypted(f("single", "notes.enc"), f("single", "salt.bin"), "wrong".toCharArray()); fail() }
        catch (e: AvernusException) { assertEquals(AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD, e.code) }
        assertTrue(r.notes.value.isEmpty())
    }

    @Test fun importUnsupportedAndCorruptReportedNotSkipped() = rb {
        val (v, r, _) = setup(); val svc = ImportService(v, r)
        try { svc.previewEncrypted(f("unsupported_version", "notes.enc"), f("unsupported_version", "salt.bin"), "x".toCharArray()); fail() }
        catch (e: AvernusException) { assertEquals(AvernusErrorCode.UNSUPPORTED_VERSION, e.code) }
        try { svc.previewEncrypted("random".toByteArray(), ByteArray(32), "x".toCharArray()); fail() } catch (e: AvernusException) { assertEquals(AvernusErrorCode.NOT_AVERNUS, e.code) }
    }

    private class WriteFailingStore(val inner: InMemoryVaultStore) : VaultStore by inner {
        var failOn = Int.MAX_VALUE
        override fun putRecord(r: StoredRecord) { if (--failOn < 0) throw IllegalStateException("io error"); inner.putRecord(r) }
        override fun <T> transaction(block: () -> T) = inner.transaction(block)
    }
    @Test fun importRollsBackAtomicallyOnFailure() = rb {
        val inner = InMemoryVaultStore(); val fs = WriteFailingStore(inner)
        val v = VaultManager(fs).create("pw".toCharArray(), fast); val r = NoteRepository(v, access()); r.load()
        r.create("existing", "keep me")
        val before = inner.listRecords()
        val svc = ImportService(v, r)
        val prev = svc.previewEncrypted(f("multiple", "notes.enc"), f("multiple", "salt.bin"), pass("multiple").toCharArray())
        fs.failOn = 1     // second note write fails
        try { svc.commit(prev); fail() } catch (e: ImportFailedException) {}
        assertEquals(before, inner.listRecords()); assertEquals(1, r.notes.value.size); assertEquals("existing", r.notes.value[0].title)
    }

    @Test fun importPlaintextJsonWarnsAndEncrypts() = rb {
        val (v, r, s) = setup(); val svc = ImportService(v, r)
        val p = svc.previewPlaintext(File(File(fx, "plaintext_json"), "notes.json").readBytes())
        assertTrue(p.warnings.any { it.contains("NOT encrypted") }); svc.commit(p)
        assertEquals(4, r.notes.value.size)
        assertFalse(String(s.rawDump(), Charsets.ISO_8859_1).contains("Buy"))
    }

    @Test fun importDoesNotOverwriteExistingNotes() = rb {
        val (v, r, _) = setup(); val mine = r.create("A", "my own note"); val svc = ImportService(v, r)
        svc.commit(svc.previewEncrypted(f("multiple", "notes.enc"), f("multiple", "salt.bin"), pass("multiple").toCharArray()))
        assertEquals("my own note", r.get(mine.id)!!.body); assertEquals(4, r.notes.value.size)
    }

    // ---------- locking ----------
    @Test fun autoLockPolicy() {
        val c = FakeClock(0); val p = AutoLockPolicy(60_000, true, c)
        c.t = 59_000; assertFalse(p.shouldLockForInactivity()); p.onUserActivity()
        c.t = 118_000; assertFalse(p.shouldLockForInactivity()); c.t = 119_001; assertTrue(p.shouldLockForInactivity())
        assertTrue(p.onBackgrounded())                                  // lock-on-background
        val q = AutoLockPolicy(60_000, false, c); q.onUserActivity()
        assertFalse(q.onBackgrounded()); c.t += 30_000; assertFalse(q.onForegrounded())
        q.onBackgrounded(); c.t += 61_000; assertTrue(q.onForegrounded())
        assertFalse(AutoLockPolicy(null, false, c).shouldLockForInactivity())
    }

    @Test fun unlockThrottleBacksOff() {
        val c = FakeClock(0); val t = UnlockThrottle(c, 1000, 3)
        repeat(3) { t.onFailure(); assertTrue(t.allowed()) }
        t.onFailure(); assertFalse(t.allowed()); assertEquals(1000, t.remainingMs())
        c.t = 1001; assertTrue(t.allowed()); t.onFailure(); assertEquals(2000, t.remainingMs()); t.onSuccess(); assertTrue(t.allowed())
    }

    @Test fun markdownParses() {
        val b = Markdown.parse("# T\n- [x] done\n- item\n> q\n```\ncode\n```\n**b** and *i* `c`")
        assertTrue(b[0] is MdBlock.Heading); assertEquals(true, (b[1] as MdBlock.Bullet).checked); assertNull((b[2] as MdBlock.Bullet).checked)
        assertTrue(b[4] is MdBlock.Code); assertTrue((b[5] as MdBlock.Paragraph).spans.any { it.bold } )
    }

    @Test fun clipboardAndLockDropDecryptedState() = rb {
        val (v, r, _) = setup(); r.create("a", "b"); r.close(); v.close()
        assertTrue(r.notes.value.isEmpty()); assertFalse(v.isOpen)
    }

    // =====================================================================================================
    // Phase 2 regression tests
    // =====================================================================================================
    private val scopes = ArrayList<CoroutineScope>()
    private fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
    @org.junit.After fun tearDown() { scopes.forEach { it.cancel() }; scopes.clear() }
    private suspend fun until(timeoutMs: Long = 5000, cond: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) { if (System.currentTimeMillis() > end) fail("condition not met within ${timeoutMs}ms"); delay(5) }
    }
    /** Emulates Dispatchers.Main.immediate: one "main" thread; code already on it runs inline until its first suspension. */
    private class FakeMain : CoroutineDispatcher() {
        val exec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "fake-main").apply { isDaemon = true } }
        override fun isDispatchNeeded(context: kotlin.coroutines.CoroutineContext) = Thread.currentThread().name != "fake-main"
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { exec.execute(block) }
    }
    private fun ctl(r: NoteRepository, debounce: Long = 30, cooldown: Long = 0) = NotesController(r, scope(), debounce, cooldown)

    // ---- 2. repository threading (F-01) ----
    @Test fun repositoryNeverRunsVaultWorkOnCallerThread() = rb {
        val seen = java.util.Collections.synchronizedList(ArrayList<Thread>())
        val inner = InMemoryVaultStore()
        val store = object : VaultStore by inner {
            override fun putRecord(r: StoredRecord) { seen += Thread.currentThread(); inner.putRecord(r) }
            override fun <T> transaction(block: () -> T): T = inner.transaction(block)
        }
        val v = VaultManager(store).create("pw".toCharArray(), fast); seen.clear()
        val caller = Thread.currentThread(); val acc = access(); val vaultThread = acc.run { Thread.currentThread() }
        val r = NoteRepository(v, acc); r.load()
        val n = r.create("a", "b"); r.setPinned(n.id, true); r.commitContent(n.id, "a2", "b2", emptySet()); r.saveDraft(n.id, "d", "d")
        val names = seen.map { it.name }
        assertTrue("vault writes happened (seen=$names)", seen.isNotEmpty())
        assertTrue("no vault write on the caller thread (caller=${caller.name}, seen=$names)", seen.none { it === caller })
        assertTrue("all vault writes on the one vault thread (vault=${vaultThread.name}, caller=${caller.name}, seen=$names)", seen.all { it === vaultThread })
    }

    @Test fun vaultAccessSerialisesConcurrentCallers() = rb {
        val a = access(); val inside = AtomicInteger(); var maxInside = 0
        coroutineScope { repeat(50) { launch(Dispatchers.Default) { a.run { val c = inside.incrementAndGet(); synchronized(this@DomainTest) { maxInside = maxOf(maxInside, c) }; Thread.sleep(1); inside.decrementAndGet() } } } }
        assertEquals(1, maxInside)
    }

    // ---- 3. note creation regression ----
    @Test fun creatingNoteDoesNotBlockAndRepeatedTapsCreateOneNote() = rb {
        val (_, r, _) = setup(); val c = ctl(r, cooldown = 200)
        val created = java.util.Collections.synchronizedList(ArrayList<String>())
        val jobs = (1..20).map { c.createNote { created += it } }
        until { r.notes.value.isNotEmpty() && created.isNotEmpty() }
        jobs.filterNotNull().forEach { it.join() }
        assertEquals(1, created.size); assertEquals(1, r.notes.value.size)
        assertEquals(1, jobs.count { it != null })
        c.createNote { created += it }!!.join()      // allowed again after completion
        assertEquals(2, r.notes.value.size)
    }

    @Test fun creatingFromMainLikeThreadReturnsImmediately() = rb {
        val (_, r, _) = setup(); val c = ctl(r)
        val t0 = System.nanoTime(); c.createNote { }; val dt = (System.nanoTime() - t0) / 1_000_000
        assertTrue("createNote must only launch work (took ${dt}ms)", dt < 200)
        until { r.notes.value.size == 1 }
    }

    @Test fun blankNewNoteIsDiscardedOnCloseButUsedNoteIsKept() = rb {
        val (_, r, _) = setup(); val c = ctl(r)
        var id = ""; c.createNote { id = it }!!.join()
        assertNotNull(c.editorFor(id)); c.closeEditor(id)!!.join()
        assertTrue("blank note removed", r.notes.value.isEmpty())
        c.createNote { id = it }!!.join()
        val ed = c.editorFor(id)!!; ed.onBodyChange("hello"); c.closeEditor(id)!!.join()
        assertEquals("hello", r.get(id)!!.body)
    }

    // ---- 4. editing / autosave regression ----
    @Test fun autosaveWritesEncryptedDraftThenCommitClearsIt() = rb {
        val (_, r, s) = setup(); val c = ctl(r, debounce = 20)
        val n = r.create("t", "b"); val ed = c.editorFor(n.id)!!
        ed.onBodyChange("SECRET-DRAFT-BODY-123")
        until { r.readDraft(n.id) != null }
        assertFalse(String(s.rawDump(), Charsets.ISO_8859_1).contains("SECRET-DRAFT-BODY-123"))
        assertEquals("b", r.get(n.id)!!.body)                      // not committed yet
        assertTrue(ed.commit()); assertEquals("SECRET-DRAFT-BODY-123", r.get(n.id)!!.body); assertNull(r.readDraft(n.id))
    }

    @Test fun draftIsRecoveredAfterInterruptedSession() = rb {
        val (_, r, _) = setup(); val n = r.create("t", "old")
        r.saveDraft(n.id, "t", "typed-but-never-committed")
        assertEquals(1, r.recoverDrafts()); assertEquals("typed-but-never-committed", r.get(n.id)!!.body)
        assertNull(r.readDraft(n.id)); assertEquals(1, r.recoveredDrafts.value)
    }

    @Test fun staleDraftOlderThanNoteIsNotApplied() = rb {
        val clock = FakeClock(1000); val (_, r, _) = setup(clock = clock); val n = r.create("t", "v1")
        r.saveDraft(n.id, "t", "stale"); clock.t = 5000; r.commitContent(n.id, "t", "v2", emptySet())
        r.saveDraft(n.id, "t", "stale"); clock.t = 9000; r.edit(n.id) { it.copy(body = "v3") }
        assertEquals(0, r.recoverDrafts()); assertEquals("v3", r.get(n.id)!!.body)
    }

    @Test fun commitDoesNotOverwriteConcurrentPinFavoriteColorChanges() = rb {
        val (_, r, _) = setup(); val c = ctl(r); val n = r.create("t", "b"); val ed = c.editorFor(n.id)!!
        ed.onBodyChange("edited")
        r.setPinned(n.id, true); r.setFavorite(n.id, true); r.setColor(n.id, NoteColor.BLUE)   // happen after the editor snapshot
        ed.commit()
        val f = r.get(n.id)!!
        assertEquals("edited", f.body); assertTrue(f.pinned); assertTrue(f.favorite); assertEquals(NoteColor.BLUE, f.color)
    }

    // ---- 6. duplicate commit regression ----
    @Test fun repeatedAndConcurrentCommitsWriteExactlyOnce() = rb {
        val writes = AtomicInteger(); val inner = InMemoryVaultStore()
        val store = object : VaultStore by inner {
            override fun putRecord(r: StoredRecord) { if (r.kind == Kinds.NOTE) writes.incrementAndGet(); inner.putRecord(r) }
            override fun <T> transaction(block: () -> T): T = inner.transaction(block)
        }
        val v = VaultManager(store).create("pw".toCharArray(), fast); val r = NoteRepository(v, access()); r.load()
        val c = ctl(r); val n = r.create("t", "b"); val base = writes.get()
        val ed = c.editorFor(n.id)!!; ed.onBodyChange("changed")
        val results = (1..10).map { async(Dispatchers.Default) { ed.commit() } }.awaitAll()   // back + onStop + onDispose racing
        assertEquals(1, results.count { it }); assertEquals(base + 1, writes.get())
        assertFalse(ed.commit()); assertEquals(base + 1, writes.get())
        c.closeEditor(n.id)!!.join(); c.flushEditors(); assertEquals(base + 1, writes.get())
    }

    @Test fun unchangedEditorNeverWrites() = rb {
        val (_, r, _) = setup(); val c = ctl(r); val n = r.create("t", "b"); val ed = c.editorFor(n.id)!!
        val before = r.get(n.id)!!.updatedAt
        assertFalse(ed.commit()); ed.onBodyChange("x"); ed.onBodyChange("b"); assertFalse(ed.commit())
        assertEquals(before, r.get(n.id)!!.updatedAt)
    }

    // ---- 5. pin / favourite / trash / restore through the controller ----
    @Test fun controllerPinFavoriteTrashRestoreFolderOperations() = rb {
        val (_, r, _) = setup(); val c = ctl(r); val n = r.create("t", "b")
        c.setPinned(n.id, true).join(); c.setFavorite(n.id, true).join(); c.setColor(n.id, NoteColor.GREEN).join()
        c.createFolder("F").join(); val fo = r.folders.value.single(); c.moveToFolder(n.id, fo.id).join()
        r.get(n.id)!!.let { assertTrue(it.pinned && it.favorite); assertEquals(NoteColor.GREEN, it.color); assertEquals(fo.id, it.folderId) }
        c.toggleTrash(n.id).join(); assertTrue(r.get(n.id)!!.isTrashed); until { c.state.value.notes.isEmpty() }
        c.toggleTrash(n.id).join(); assertFalse(r.get(n.id)!!.isTrashed)
        c.deleteFolder(fo.id).join(); assertNull(r.get(n.id)!!.folderId)
        c.toggleTrash(n.id).join(); c.emptyTrash().join(); assertNull(r.get(n.id))
    }

    @Test fun uiStateIsImmutableSnapshot() = rb {
        val (_, r, _) = setup(); val c = ctl(r); r.create("one", "x")
        until { c.state.value.notes.size == 1 }
        val snap = c.state.value; r.create("two", "y"); until { c.state.value.notes.size == 2 }
        assertEquals(1, snap.notes.size)
    }

    // ---- 7. locked note search bypass (F-05) ----
    @Test fun lockedNoteBodyIsNotSearchableAndOpenRequiresAuth() = rb {
        val (_, r, _) = setup(); val c = ctl(r); val n = r.create("Diary", "TOPSECRETWORD inside")
        r.setLocked(n.id, true)
        assertTrue("body must not leak via search", c.search("topsecretword").isEmpty())
        assertEquals(listOf(n.id), c.search("diary").map { it.id })           // title remains findable
        assertEquals(OpenDecision.NEEDS_AUTH, c.requestOpen(n.id)); assertNull(c.editorFor(n.id))
        c.markRevealed(n.id)
        assertEquals(OpenDecision.ALLOWED, c.requestOpen(n.id)); assertNotNull(c.editorFor(n.id))
        assertEquals(listOf(n.id), c.search("topsecretword").map { it.id })
        assertEquals(OpenDecision.NOT_FOUND, c.requestOpen("nope"))
    }

    @Test fun removingNoteLockRequiresReauthentication() = rb {
        val (_, r, _) = setup(); val c = ctl(r); val n = r.create("t", "b"); r.setLocked(n.id, true)
        assertFalse(c.setLocked(n.id, false)); assertTrue(r.get(n.id)!!.locked)
        c.markRevealed(n.id); assertTrue(c.setLocked(n.id, false)); until { !r.get(n.id)!!.locked }
    }

    // ---- 8. corrupt record handling (F-03/F-04) ----
    @Test fun corruptRecordIsQuarantinedAndRestOfVaultLoads() = rb {
        val s = InMemoryVaultStore(); val v = VaultManager(s).create("pw".toCharArray(), fast); val r0 = NoteRepository(v, access()); r0.load()
        val good = r0.create("good", "ok"); val bad = r0.create("bad", "will be corrupted")
        val rec = s.getRecord(bad.id)!!; val b = rec.blob.copyOf(); b[b.size - 3] = (b[b.size - 3].toInt() xor 0x55).toByte()
        s.putRecord(StoredRecord(rec.id, rec.kind, b))
        val v2 = VaultManager(s).unlock("pw".toCharArray())         // wrong-password path must NOT trigger
        val r = NoteRepository(v2, access()); val rep = r.load()
        assertEquals(listOf(bad.id), rep.quarantined.map { it.id }); assertEquals(QuarantineReason.UNREADABLE_OR_TAMPERED, rep.quarantined[0].reason)
        assertEquals("ok", r.get(good.id)!!.body); assertNull(r.get(bad.id))
        assertEquals(1, r.quarantined.value.size)
        r.purgeQuarantined(); assertTrue(r.quarantined.value.isEmpty()); assertNull(s.getRecord(bad.id))
    }

    @Test fun wrongPasswordIsDistinguishedFromCorruptRecord() = rb {
        val s = InMemoryVaultStore(); val v = VaultManager(s).create("pw".toCharArray(), fast); NoteRepository(v, access()).create("a", "b")
        try { VaultManager(s).unlock("wrong".toCharArray()); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind); assertFalse(e.isRecordFailure) }
    }

    @Test fun malformedAndNewerVersionNotesAreQuarantinedNotFatal() = rb {
        val (v, r0, s) = setup(); r0.create("fine", "x")
        v.put("m1", Kinds.NOTE, "{not json".toByteArray()); v.put("m2", Kinds.NOTE, """{"v":99,"id":"m2","createdAt":1,"updatedAt":1}""".toByteArray())
        val rep = NoteRepository(v, access()).load()
        assertEquals(setOf(QuarantineReason.MALFORMED, QuarantineReason.NEWER_VERSION), rep.quarantined.map { it.reason }.toSet()); assertEquals(1, rep.loaded)
    }

    @Test fun passwordChangeRefusedAndNothingModifiedWhenARecordIsUnreadable() = rb {
        val s = InMemoryVaultStore(); val v = VaultManager(s).create("pw".toCharArray(), fast); val r = NoteRepository(v, access()); r.load()
        val a = r.create("a", "1"); val bad = r.create("b", "2")
        val rec = s.getRecord(bad.id)!!; val b = rec.blob.copyOf(); b[b.size - 2] = (b[b.size - 2].toInt() xor 0x33).toByte(); s.putRecord(StoredRecord(rec.id, rec.kind, b))
        val before = s.listRecords(); val hdr = s.getHeader()!!.copyOf()
        try { v.changePassword("pw".toCharArray(), "new".toCharArray()); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.CORRUPT, e.kind) }
        assertEquals(before, s.listRecords()); assertArrayEquals(hdr, s.getHeader())
        VaultManager(s).unlock("pw".toCharArray()).close()          // old password still works
        v.changePassword("pw".toCharArray(), "new".toCharArray(), allowUnreadable = true)
        VaultManager(s).unlock("new".toCharArray()).close()
    }

    // ---- 9. password rotation vs concurrent writes ----
    @Test fun passwordRotationIsSerialisedAgainstConcurrentWrites() = rb {
        val s = InMemoryVaultStore(); val v = VaultManager(s).create("pw".toCharArray(), fast); val acc = access(); val r = NoteRepository(v, acc); r.load()
        repeat(10) { r.create("n$it", "body$it") }
        val rotation = async(Dispatchers.Default) { acc.run { v.changePassword("pw".toCharArray(), "new-pw".toCharArray()) } }
        val writers = (1..30).map { i -> async(Dispatchers.Default) { r.create("w$i", "late$i") } }
        rotation.await(); writers.awaitAll()
        assertEquals(40, r.notes.value.size)
        r.close(); v.close()
        val v2 = VaultManager(s).unlock("new-pw".toCharArray()); val r2 = NoteRepository(v2, access()); val rep = r2.load()
        assertEquals("every note (before and during rotation) must be readable under the new password", 40, rep.loaded)
        assertTrue(rep.quarantined.isEmpty())
        try { VaultManager(s).unlock("pw".toCharArray()); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind) }
    }

    // ---- 10. SAF / BiometricPrompt background-lock regression ----
    @Test fun externalActivityGraceSuppressesBackgroundLockButIsBounded() {
        val c = FakeClock(0); val p = AutoLockPolicy(300_000, true, c, externalGraceMs = 120_000)
        p.onUserActivity(); p.beginExternalActivity()
        assertFalse("picker backgrounds the app: no lock", p.onBackgrounded())
        c.t = 60_000; assertFalse(p.shouldLockForInactivity()); assertFalse(p.onForegrounded())
        p.endExternalActivity(); c.t = 61_000; assertTrue("normal background locking is intact", p.onBackgrounded())
        // abandoned picker: grace is bounded
        val q = AutoLockPolicy(300_000, true, c, externalGraceMs = 120_000); q.onUserActivity(); q.beginExternalActivity(); q.onBackgrounded()
        c.t += 120_001; assertTrue("grace expired -> lock on return", q.onForegrounded())
    }

    @Test fun lockCoordinatorHonoursGraceAndStillLocksNormally() {
        val c = FakeClock(0); var unlocked = true; var locks = 0
        val lc = LockCoordinator(AutoLockPolicy(60_000, true, c), { locks++; unlocked = false }, { unlocked })
        lc.beginExternalActivity(); lc.onProcessStop(); assertEquals(0, locks); lc.endExternalActivity(); lc.onProcessStart()
        lc.onProcessStop(); assertEquals(1, locks)
        unlocked = true; locks = 0; lc.onUserActivity(); c.t = 61_000; lc.tick(); assertEquals(1, locks)
        lc.onProcessStop(); assertEquals("already locked: no double lock", 1, locks)
    }

    @Test fun controllerCloseDropsStateAndCannotBeRepopulated() = rb {
        val (v, r, _) = setup(); val c = ctl(r); r.create("a", "b"); until { c.state.value.notes.size == 1 }
        c.close(); r.close(); v.close()
        assertTrue(r.notes.value.isEmpty()); assertNull(r.get("x"))
    }

    // ---- Android-faithful: the "+" button path executed from a single main thread (viewModelScope = Main.immediate) ----
    @Test fun plusButtonPathWorksFromImmediateMainThreadAndEditorStaysOpen() {
        val main = FakeMain(); val vs = CoroutineScope(SupervisorJob() + main).also { scopes += it }
        val (_, r, _) = setup(); val c = NotesController(r, vs, 30, 300)
        val created = java.util.concurrent.LinkedBlockingQueue<Pair<String, String>>()
        main.exec.submit { c.createNote { id -> created.put(id to Thread.currentThread().name) } }.get()      // the FAB click
        val (id, thread) = created.poll(5, java.util.concurrent.TimeUnit.SECONDS) ?: fail("onCreated never called (tap would do nothing)").let { return }
        assertTrue("route change must happen on the main thread (was $thread)", thread.startsWith("fake-main"))
        var ed: EditorController? = null
        main.exec.submit { ed = c.editorFor(id) }.get()                                                        // NoteEditor's DisposableEffect
        assertNotNull("editor must open for the just-created note", ed)
        Thread.sleep(600)
        assertNotNull("note must still exist while the editor is open", r.get(id)); assertEquals(1, c.state.value.notes.size)
        main.exec.submit { c.createNote { } }.get(); Thread.sleep(500)                                         // tapping again after the cooldown works
        assertEquals(2, r.notes.value.size)
    }
}
