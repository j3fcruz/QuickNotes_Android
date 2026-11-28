package com.patronhubdevs.quicknotes.domain

import com.patronhubdevs.quicknotes.crypto.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/** v1.0.4: F-08 (unlock/restore exception safety) and F-10 (bounded backup restoration). */
class ReliabilityTest {
    private val fast = Argon2Params(1, 64, 1)
    private class FakeClock(var t: Long = 1_000_000) : Clock { override fun nowMs() = t }
    private fun throttle(c: Clock = FakeClock()) = UnlockThrottle(c)
    private fun <T> rb(b: suspend () -> T): T = runBlocking { b() }

    /** Store whose every operation can be made to fail. */
    private class FlakyStore(val inner: InMemoryVaultStore = InMemoryVaultStore(), var failure: () -> Throwable? = { null }) : VaultStore by inner {
        private fun chk() { failure()?.let { throw it } }
        override fun getHeader(): ByteArray? { chk(); return inner.getHeader() }
        override fun listRecords(): List<StoredRecord> { chk(); return inner.listRecords() }
        override fun putRecord(r: StoredRecord) { chk(); inner.putRecord(r) }
        override fun <T> transaction(block: () -> T): T = inner.transaction(block)
    }

    // ------------------------------------------------------------------ F-08 classification
    @Test fun classificationNeverTurnsStorageOrUnknownErrorsIntoWrongPassword() {
        assertEquals(VaultFailure.WRONG_PASSWORD, Failures.classify(VaultException(VaultException.Kind.AUTH_FAILED, "x")))
        assertEquals(VaultFailure.VAULT_CORRUPT, Failures.classify(VaultException(VaultException.Kind.CORRUPT, "x")))
        assertEquals(VaultFailure.UNSUPPORTED, Failures.classify(VaultException(VaultException.Kind.UNSUPPORTED, "x")))
        assertEquals(VaultFailure.THROTTLED, Failures.classify(VaultException(VaultException.Kind.THROTTLED, "x")))
        assertEquals(VaultFailure.UNEXPECTED, Failures.classify(VaultException(VaultException.Kind.LOCKED, "x")))
        assertEquals(VaultFailure.STORAGE, Failures.classify(IOException("disk")))
        assertEquals(VaultFailure.STORAGE, Failures.classify(java.sql.SQLException("db")))
        assertEquals(VaultFailure.FILE_TOO_LARGE, Failures.classify(FileTooLargeException(10)))
        assertEquals(VaultFailure.UNEXPECTED, Failures.classify(IllegalStateException("boom")))
        assertEquals(VaultFailure.UNEXPECTED, Failures.classify(NullPointerException()))
        for (t in listOf(OutOfMemoryError(), StackOverflowError(), NoClassDefFoundError())) assertTrue(Failures.isFatal(t))
        assertFalse(Failures.isFatal(IOException())); assertFalse(Failures.isFatal(RuntimeException()))
    }

    @Test fun userMessagesNeverContainInternalDetails() {
        for (f in VaultFailure.entries) for (m in listOf(UserMessages.unlock(f), UserMessages.restore(f), UserMessages.changePassword(f))) {
            assertTrue(m.isNotBlank()); assertFalse(m, m.contains("Exception") || m.contains("kotlin") || m.contains("java.") || m.contains("/") && !m.contains("MiB"))
        }
        assertEquals("Incorrect master password", UserMessages.unlock(VaultFailure.WRONG_PASSWORD))
        assertNotEquals(UserMessages.unlock(VaultFailure.STORAGE), UserMessages.unlock(VaultFailure.WRONG_PASSWORD))
    }

    // ------------------------------------------------------------------ F-08 guardedUnlock / throttle
    @Test fun authenticationFailureFromARealVaultCountsAgainstTheThrottle() = rb {
        val s = InMemoryVaultStore(); VaultManager(s).create("pw".toCharArray(), fast).close()
        val t = throttle()
        val r = guardedUnlock(t) { VaultManager(s).unlock("wrong".toCharArray()).close() }
        assertEquals(UnlockOutcome.Failure(VaultFailure.WRONG_PASSWORD), r); assertEquals(1, t.failures)
        assertEquals(UnlockOutcome.Success, guardedUnlock(t) { VaultManager(s).unlock("pw".toCharArray()).close() }); assertEquals(0, t.failures)
    }

    @Test fun throwingVaultStoreIsAStorageErrorNotAWrongPasswordAndDoesNotTouchTheThrottle() = rb {
        val store = FlakyStore(); VaultManager(store).create("pw".toCharArray(), fast).close()
        store.failure = { IOException("disk I/O error /data/user/0/secret/path") }
        val t = throttle(); repeat(10) {
            val r = guardedUnlock(t) { VaultManager(store).unlock("pw".toCharArray()).close() }
            assertEquals(UnlockOutcome.Failure(VaultFailure.STORAGE), r)
        }
        assertEquals("storage errors must never lock the user out", 0, t.failures); assertTrue(t.allowed())
    }

    @Test fun unexpectedRecoverableExceptionBecomesAFailureValueNotACrash() = rb {
        val t = throttle()
        assertEquals(UnlockOutcome.Failure(VaultFailure.UNEXPECTED), guardedUnlock(t) { throw IllegalStateException("surprise") })
        assertEquals(UnlockOutcome.Failure(VaultFailure.UNEXPECTED), guardedUnlock(t) { throw ArrayIndexOutOfBoundsException() })
        assertEquals(0, t.failures)
    }

    @Test fun fatalErrorsAndCancellationAreNotSwallowed() = rb {
        val t = throttle()
        for (fatal in listOf<Throwable>(OutOfMemoryError("x"), StackOverflowError(), NoClassDefFoundError("x"))) {
            try { guardedUnlock(t) { throw fatal }; fail("swallowed ${fatal.javaClass.simpleName}") } catch (e: Throwable) { assertSame(fatal, e) }
        }
        try { guardedUnlock(t) { throw CancellationException("c") }; fail() } catch (e: CancellationException) { }
        assertEquals(0, t.failures)
    }

    @Test fun throttleBackoffAppliesOnlyToRealAuthFailuresAndBlocksTheBlock() = rb {
        val clock = FakeClock(); val t = throttle(clock); var calls = 0
        val bad: suspend () -> Unit = { calls++; throw VaultException(VaultException.Kind.AUTH_FAILED, "no") }
        repeat(3) { assertEquals(UnlockOutcome.Failure(VaultFailure.WRONG_PASSWORD), guardedUnlock(t, bad)) }
        assertTrue("3 free attempts", t.allowed())
        guardedUnlock(t, bad); assertFalse("4th failure locks", t.allowed()); assertEquals(4, calls)
        assertEquals(UnlockOutcome.Failure(VaultFailure.THROTTLED), guardedUnlock(t, bad)); assertEquals("block must not run while throttled", 4, calls)
        clock.t += 60_000; assertEquals(UnlockOutcome.Success, guardedUnlock(t) { }); assertEquals(0, t.failures)
    }

    // ------------------------------------------------------------------ F-08 key cleanup
    @Test fun failedRepositoryLoadWipesTheDekAndPropagates() = rb {
        val store = FlakyStore(); val v = VaultManager(store).create("pw".toCharArray(), fast)
        store.failure = { IOException("read failed") }
        try { openRepository(v, VaultAccess.singleThread("t-clean")); fail() } catch (e: IOException) { }
        assertFalse("DEK must be wiped after a failed open", v.isOpen)
    }

    @Test fun fatalErrorDuringLoadStillWipesTheDekAndIsRethrown() = rb {
        val store = FlakyStore(); val v = VaultManager(store).create("pw".toCharArray(), fast)
        store.failure = { OutOfMemoryError("simulated") }
        try { openRepository(v, VaultAccess.singleThread("t-clean2")); fail() } catch (e: OutOfMemoryError) { }
        assertFalse(v.isOpen)
    }

    @Test fun successfulOpenKeepsTheVaultOpen() = rb {
        val v = VaultManager(InMemoryVaultStore()).create("pw".toCharArray(), fast)
        val r = openRepository(v, VaultAccess.singleThread("t-ok")); assertTrue(v.isOpen); assertTrue(r.notes.value.isEmpty())
    }

    // ------------------------------------------------------------------ F-10 bounded reader
    private class SpyStream(private val data: ByteArray, private val failAfter: Int = -1) : InputStream() {
        var closed = false; var bytesRead = 0; private var pos = 0
        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xff else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (failAfter in 0..pos) throw IOException("stream died")
            if (pos >= data.size) return -1
            val n = minOf(len, data.size - pos, if (failAfter >= 0) failAfter - pos else Int.MAX_VALUE).coerceAtLeast(1).coerceAtMost(data.size - pos)
            System.arraycopy(data, pos, b, off, n); pos += n; bytesRead += n; return n
        }
        override fun close() { closed = true }
    }

    @Test fun limitIsExactly64MiBLikeImport() = assertEquals(64L * 1024 * 1024, BoundedRead.MAX_BYTES)

    @Test fun emptyInputReturnsEmptyArray() { val s = SpyStream(ByteArray(0)); assertEquals(0, BoundedRead.read(s, 100).size); assertTrue(s.closed) }

    @Test fun smallAndMultiChunkFilesRoundTripUnchanged() {
        for (size in listOf(1, 1000, 64 * 1024 - 1, 64 * 1024, 64 * 1024 + 1, 300_000)) {
            val d = ByteArray(size) { (it * 31).toByte() }; val s = SpyStream(d)
            assertArrayEquals("size $size", d, BoundedRead.read(s, 1_000_000)); assertTrue(s.closed)
            assertArrayEquals("size $size with declared size", d, BoundedRead.read(SpyStream(d), 1_000_000, size.toLong()))
        }
    }

    @Test fun fileExactlyAtTheLimitIsAccepted() {
        for (declared in listOf<Long?>(null, 4096L)) {
            val d = ByteArray(4096) { 7 }; val s = SpyStream(d)
            assertEquals(4096, BoundedRead.read(s, 4096, declared).size); assertTrue(s.closed)
        }
        val big = ByteArray(200_000) { 1 }; assertEquals(200_000, BoundedRead.read(SpyStream(big), 200_000).size)   // limit not a multiple of the chunk size
    }

    @Test fun fileOneByteOverTheLimitIsRejected() {
        for (declared in listOf<Long?>(null, 4097L, 10L /* provider lies */)) {
            val s = SpyStream(ByteArray(4097)); 
            try { BoundedRead.read(s, 4096, declared); fail("accepted") } catch (e: FileTooLargeException) { assertEquals(4096, e.limit) }
            assertTrue("stream closed", s.closed)
        }
    }

    @Test fun hugeInputStopsReadingShortlyAfterTheLimit() {
        val limit = 1L * 1024 * 1024; val endless = object : InputStream() {
            var served = 0L; var closed = false
            override fun read() = 1
            override fun read(b: ByteArray, off: Int, len: Int): Int { served += len; java.util.Arrays.fill(b, off, off + len, 1); return len }
            override fun close() { closed = true }
        }
        try { BoundedRead.read(endless, limit); fail() } catch (e: FileTooLargeException) { }
        assertTrue("read only ${endless.served} bytes of an endless stream", endless.served <= limit + 2 * 64 * 1024); assertTrue(endless.closed)
    }

    @Test fun declaredOversizeIsRejectedWithoutReadingAnything() {
        val s = SpyStream(ByteArray(100)); try { BoundedRead.read(s, 50, 1L shl 40); fail() } catch (e: FileTooLargeException) { }
        assertEquals(0, s.bytesRead); assertTrue(s.closed)
    }

    @Test fun streamFailureMidReadPropagatesAndClosesTheStream() {
        val s = SpyStream(ByteArray(100_000) { 1 }, failAfter = 70_000)
        try { BoundedRead.read(s, 1_000_000); fail() } catch (e: IOException) { assertEquals("stream died", e.message) }
        assertTrue(s.closed); assertEquals(VaultFailure.STORAGE, Failures.classify(IOException()))
    }

    // ------------------------------------------------------------------ F-10 restore behaviour (format unchanged)
    private fun vaultWithNotes(pw: String = "pw", n: Int = 3): Pair<InMemoryVaultStore, UnlockedVault> {
        val s = InMemoryVaultStore(); val v = VaultManager(s).create(pw.toCharArray(), fast)
        repeat(n) { v.put("n$it", Kinds.NOTE, """{"v":1,"id":"n$it","title":"t$it"}""".toByteArray()) }; return s to v
    }

    @Test fun emptyBackupIsRejectedAndLiveVaultIsUntouched() {
        val (s, v) = vaultWithNotes(); val before = s.listRecords().map { it.id to it.blob.toList() }; val hdr = s.getHeader()!!.copyOf()
        val bytes = BoundedRead.read(ByteArrayInputStream(ByteArray(0)))
        try { VaultManager(s).restoreBackup(bytes, "pw".toCharArray()); fail() } catch (e: VaultException) { assertEquals(VaultFailure.VAULT_CORRUPT, Failures.classify(e)) }
        assertEquals(before, s.listRecords().map { it.id to it.blob.toList() }); assertArrayEquals(hdr, s.getHeader()); v.close()
        VaultManager(s).unlock("pw".toCharArray()).close()
    }

    @Test fun validBackupRestoresAfterBoundedRead() {
        val (_, src) = vaultWithNotes("source-pw", 4); val backup = src.exportBackup()
        val bytes = BoundedRead.read(SpyStream(backup))
        val (target, _) = vaultWithNotes("other", 1)
        val restored = VaultManager(target).restoreBackup(bytes, "source-pw".toCharArray())
        assertEquals(setOf("n0", "n1", "n2", "n3"), restored.records(Kinds.NOTE).map { it.id }.toSet()); restored.close()
    }

    @Test fun backupLargerThanTheLimitIsRejectedBeforeTheParserRuns() {
        val (_, src) = vaultWithNotes(); val backup = src.exportBackup()
        try { BoundedRead.read(ByteArrayInputStream(backup), max = (backup.size - 1).toLong()); fail() } catch (e: FileTooLargeException) { }
        assertEquals(backup.size, BoundedRead.read(ByteArrayInputStream(backup), max = backup.size.toLong()).size)   // exactly at the limit
    }

    @Test fun restoreRollsBackAfterValidationFailureAndKeepsOldVault() {
        val (_, src) = vaultWithNotes("source-pw", 3); val tampered = src.exportBackup().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x40).toByte() }
        val (target, live) = vaultWithNotes("keep-pw", 2); live.close()
        val before = target.listRecords().map { it.id to it.blob.toList() }; val hdr = target.getHeader()!!.copyOf()
        try { VaultManager(target).restoreBackup(tampered, "source-pw".toCharArray()); fail() } catch (e: VaultException) { }
        assertEquals(before, target.listRecords().map { it.id to it.blob.toList() }); assertArrayEquals(hdr, target.getHeader())
        VaultManager(target).unlock("keep-pw".toCharArray()).close()
        try { VaultManager(target).restoreBackup(src.exportBackup(), "wrong".toCharArray()); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind) }
        assertEquals(before, target.listRecords().map { it.id to it.blob.toList() })
    }

    @Test fun restoreRollsBackWhenTheStoreFailsHalfWay() {
        val (_, src) = vaultWithNotes("source-pw", 3); val backup = src.exportBackup()
        val inner = InMemoryVaultStore(); VaultManager(inner).create("keep-pw".toCharArray(), fast).also { it.put("keep", Kinds.NOTE, "{}".toByteArray()); it.close() }
        val before = inner.listRecords().map { it.id to it.blob.toList() }; val hdr = inner.getHeader()!!.copyOf()
        var puts = 0
        val store = object : VaultStore by inner {
            override fun putRecord(r: StoredRecord) { if (++puts == 2) throw IOException("disk full"); inner.putRecord(r) }
            override fun <T> transaction(block: () -> T): T = inner.transaction(block)
        }
        try { VaultManager(store).restoreBackup(backup, "source-pw".toCharArray()); fail() } catch (e: IOException) { }
        assertEquals("atomic: old data fully intact", before, inner.listRecords().map { it.id to it.blob.toList() }); assertArrayEquals(hdr, inner.getHeader())
        VaultManager(inner).unlock("keep-pw".toCharArray()).close()
    }
}
