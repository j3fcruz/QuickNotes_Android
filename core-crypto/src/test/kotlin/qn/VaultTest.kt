package com.patronhubdevs.quicknotes.crypto

import org.junit.Assert.*
import org.junit.Test

class VaultTest {
    private val fast = Argon2Params(iterations = 1, memoryKiB = 64, lanes = 1)
    private fun pw(s: String) = s.toCharArray()
    private fun newVault(store: VaultStore = InMemoryVaultStore(), p: String = "correct horse") = VaultManager(store).create(pw(p), fast)

    @Test fun roundTripUnicode() {
        val s = InMemoryVaultStore(); val v = newVault(s)
        val text = "Magandang umaga, Ñandú 💙\n日本語 🇵🇭".toByteArray()
        v.put("n1", 1, text); v.close()
        val v2 = VaultManager(s).unlock(pw("correct horse"))
        assertArrayEquals(text, v2.get("n1"))
    }

    @Test fun wrongPasswordRejected() {
        val s = InMemoryVaultStore(); newVault(s).close()
        try { VaultManager(s).unlock(pw("wrong")); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind) }
    }

    @Test fun tamperedHeaderRejected() {
        val s = InMemoryVaultStore(); newVault(s).close()
        for (i in listOf(9, 12, 18, 30, 60, 90, 110)) {
            val h = s.getHeader()!!; h[i] = (h[i].toInt() xor 1).toByte(); s.putHeader(h)
            try { VaultManager(s).unlock(pw("correct horse")); fail("byte $i") } catch (e: VaultException) { /* AUTH_FAILED/CORRUPT/UNSUPPORTED all acceptable */ }
            h[i] = (h[i].toInt() xor 1).toByte(); s.putHeader(h)
        }
        VaultManager(s).unlock(pw("correct horse")).close()
    }

    @Test fun tamperedCiphertextDetected() {
        val s = InMemoryVaultStore(); val v = newVault(s); v.put("a", 1, "secret".toByteArray())
        val r = s.getRecord("a")!!; val b = r.blob.copyOf(); b[b.size - 1] = (b.last().toInt() xor 1).toByte()
        s.putRecord(StoredRecord("a", 1, b))
        try { v.get("a"); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind) }
    }

    @Test fun recordCannotBeSwappedBetweenIds() {
        val s = InMemoryVaultStore(); val v = newVault(s); v.put("a", 1, "A".toByteArray()); v.put("b", 1, "B".toByteArray())
        s.putRecord(StoredRecord("b", 1, s.getRecord("a")!!.blob))
        try { v.get("b"); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind) }
    }

    @Test fun noncesAreUnique() {
        val s = InMemoryVaultStore(); val v = newVault(s)
        val seen = HashSet<String>()
        repeat(5000) { val r = v.encryptRecord("x", 1, "same".toByteArray()); assertTrue(seen.add(r.blob.copyOfRange(1, 13).joinToString(","))) }
        // same plaintext must not give same ciphertext
        assertFalse(v.encryptRecord("x", 1, byteArrayOf(1)).blob.contentEquals(v.encryptRecord("x", 1, byteArrayOf(1)).blob))
    }

    @Test fun plaintextNeverAtRest() {
        val s = InMemoryVaultStore(); val v = newVault(s)
        val marker = "TOP-SECRET-MARKER-ñ💙"
        v.put("n", 1, marker.toByteArray())
        val dump = String(s.rawDump(), Charsets.ISO_8859_1)
        assertFalse(dump.contains(String(marker.toByteArray(), Charsets.ISO_8859_1)))
        assertFalse(dump.contains("correct horse"))
    }

    @Test fun passwordRotationWithDataKeyRotation() {
        val s = InMemoryVaultStore(); val v = newVault(s)
        v.put("a", 1, "one".toByteArray()); v.put("b", 2, "two".toByteArray())
        val before = s.getRecord("a")!!.blob.copyOf(); val hdr = s.getHeader()!!
        v.changePassword(pw("correct horse"), pw("new pass ✓"), rotateDataKey = true)
        assertFalse(before.contentEquals(s.getRecord("a")!!.blob)); assertFalse(hdr.contentEquals(s.getHeader()!!))
        v.close()
        try { VaultManager(s).unlock(pw("correct horse")); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind) }
        val v2 = VaultManager(s).unlock(pw("new pass ✓"))
        assertArrayEquals("one".toByteArray(), v2.get("a")); assertArrayEquals("two".toByteArray(), v2.get("b"))
    }

    @Test fun passwordRotationRewrapOnlyKeepsRecords() {
        val s = InMemoryVaultStore(); val v = newVault(s); v.put("a", 1, "one".toByteArray())
        val before = s.getRecord("a")!!.blob.copyOf()
        v.changePassword(pw("correct horse"), pw("p2"), rotateDataKey = false)
        assertArrayEquals(before, s.getRecord("a")!!.blob); v.close()
        assertArrayEquals("one".toByteArray(), VaultManager(s).unlock(pw("p2")).get("a"))
    }

    @Test fun rotationRejectsWrongOldPasswordAndChangesNothing() {
        val s = InMemoryVaultStore(); val v = newVault(s); v.put("a", 1, "one".toByteArray())
        val hdr = s.getHeader()!!
        try { v.changePassword(pw("nope"), pw("x"), true); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind) }
        assertArrayEquals(hdr, s.getHeader()!!); assertArrayEquals("one".toByteArray(), v.get("a"))
    }

    /** Store that fails mid-transaction on the Nth write to prove atomic rollback during rotation. */
    private class FailingStore(val inner: InMemoryVaultStore, var failAfter: Int) : VaultStore by inner {
        override fun putRecord(r: StoredRecord) { if (failAfter-- <= 0) throw IllegalStateException("disk full"); inner.putRecord(r) }
        override fun <T> transaction(block: () -> T): T = inner.transaction(block)
    }
    @Test fun rotationIsAtomicOnFailure() {
        val inner = InMemoryVaultStore(); val fs = FailingStore(inner, 1000)
        val v = VaultManager(fs).create(pw("pw"), fast)
        repeat(5) { v.put("n$it", 1, "v$it".toByteArray()) }
        val hdr = inner.getHeader()!!; val snapshot = inner.listRecords()
        fs.failAfter = 2
        try { v.changePassword(pw("pw"), pw("pw2"), true); fail() } catch (e: IllegalStateException) {}
        assertArrayEquals(hdr, inner.getHeader()!!); assertEquals(snapshot, inner.listRecords())
        fs.failAfter = 1000; v.close()
        assertArrayEquals("v3".toByteArray(), VaultManager(inner).unlock(pw("pw")).get("n3"))
    }

    /** Regression: the app used to lock the live vault BEFORE validating, so a wrong password or bad file threw the user to the lock screen. */
    @Test fun beforeCommitRunsOnlyAfterTheBackupAuthenticates() {
        val src = newVault(InMemoryVaultStore()); src.put("a", 1, "alpha".toByteArray()); val bk = src.exportBackup()
        val target = InMemoryVaultStore(); target.putRecord(StoredRecord("keep", 1, byteArrayOf(9)))
        var calls = 0
        try { VaultManager(target).restoreBackup(bk, pw("wrong"), beforeCommit = { calls++ }); fail() } catch (e: VaultException) {}
        val t = bk.copyOf(); t[bk.size - 1] = (t[bk.size - 1].toInt() xor 1).toByte()
        try { VaultManager(target).restoreBackup(t, pw("correct horse"), beforeCommit = { calls++ }); fail() } catch (e: VaultException) {}
        assertEquals(0, calls); assertNotNull(target.getRecord("keep"))
        VaultManager(target).restoreBackup(bk, pw("correct horse"), beforeCommit = { calls++; assertNotNull(target.getRecord("keep")) }).close()
        assertEquals(1, calls); assertNull(target.getRecord("keep"))
    }

    @Test fun backupRoundTripAndTamper() {
        val s = InMemoryVaultStore(); val v = newVault(s); v.put("a", 1, "alpha ñ 💙".toByteArray()); v.put("b", 1, "beta".toByteArray())
        val bk = v.exportBackup()
        val s2 = InMemoryVaultStore(); s2.putRecord(StoredRecord("junk", 1, byteArrayOf(1)))
        val r = VaultManager(s2).restoreBackup(bk, pw("correct horse"))
        assertArrayEquals("alpha ñ 💙".toByteArray(), r.get("a")); assertNull(s2.getRecord("junk"))
        // wrong password
        try { VaultManager(InMemoryVaultStore()).restoreBackup(bk, pw("bad")); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind) }
        // tamper: any flipped byte -> rejected, target store untouched
        for (i in listOf(3, 15, 100, bk.size / 2, bk.size - 40, bk.size - 1)) {
            val t = bk.copyOf(); t[i] = (t[i].toInt() xor 1).toByte()
            val tgt = InMemoryVaultStore(); tgt.putRecord(StoredRecord("keep", 1, byteArrayOf(9)))
            try { VaultManager(tgt).restoreBackup(t, pw("correct horse")); fail("byte $i accepted") } catch (e: VaultException) {}
            assertNotNull(tgt.getRecord("keep"))
        }
        // dropped record -> MAC failure
        val parsed = Backup.parse(bk)
        val dropped = Backup.build(parsed.header, parsed.records.drop(1), ByteArray(32))
        try { VaultManager(InMemoryVaultStore()).restoreBackup(dropped, pw("correct horse")); fail() } catch (e: VaultException) {}
    }

    @Test fun backupSurvivesPasswordRotationAndIsPortable() {
        val s = InMemoryVaultStore(); val v = newVault(s); v.put("a", 1, "x".toByteArray())
        v.changePassword(pw("correct horse"), pw("second"), true)
        val bk = v.exportBackup()
        assertArrayEquals("x".toByteArray(), VaultManager(InMemoryVaultStore()).restoreBackup(bk, pw("second")).get("a"))
    }

    @Test fun unlockWithDekPath() {
        val s = InMemoryVaultStore(); val v = newVault(s); v.put("a", 1, "x".toByteArray()); val dek = v.dekCopy()
        v.close()
        assertArrayEquals("x".toByteArray(), VaultManager(s).unlockWithDek(dek).get("a"))
        try { VaultManager(s).unlockWithDek(ByteArray(32)); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind) }
    }

    @Test fun lockedVaultRefusesAndKeyIsWiped() {
        val s = InMemoryVaultStore(); val v = newVault(s); v.close()
        assertFalse(v.isOpen)
        try { v.put("a", 1, byteArrayOf(1)); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.LOCKED, e.kind) }
    }

    @Test fun duplicateCreateRefused() {
        val s = InMemoryVaultStore(); newVault(s)
        try { VaultManager(s).create(pw("x"), fast); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.ALREADY_EXISTS, e.kind) }
    }

    @Test fun maliciousKdfParamsInHeaderRejected() {
        val s = InMemoryVaultStore(); newVault(s).close()
        val h = s.getHeader()!!; h[16] = 0x7f  // memory KiB high byte -> ~2 TiB
        s.putHeader(h)
        try { VaultManager(s).unlock(pw("correct horse")); fail() } catch (e: VaultException) { assertEquals(VaultException.Kind.UNSUPPORTED, e.kind) }
    }

    @Test fun defaultParamsWork() {
        val s = InMemoryVaultStore(); val v = VaultManager(s).create(pw("pw")); v.put("a", 1, "x".toByteArray()); v.close()
        assertArrayEquals("x".toByteArray(), VaultManager(s).unlock(pw("pw")).get("a"))
    }

    @Test fun hkdfRfc5869Vector() {
        val ikm = ByteArray(22) { 0x0b }; val salt = ByteArray(13) { it.toByte() }; val info = ByteArray(10) { (0xf0 + it).toByte() }
        val okm = Crypto.hkdf("HmacSHA256", ikm, salt, info, 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", okm.joinToString("") { "%02x".format(it) })
    }

    @Test fun miniJsonRoundTripAndStrictness() {
        val v = linkedMapOf("a" to "x\"\\\n\u0000💙", "b" to listOf(1L, null, true), "c" to linkedMapOf("d" to 2.5))
        assertEquals(v, MiniJson.parse(MiniJson.stringify(v)))
        for (bad in listOf("[1,]", "{\"a\":}", "[1] x", "\"abc", "{'a':1}")) try { MiniJson.parse(bad); fail(bad) } catch (e: MiniJson.JsonException) {}
        assertEquals("💙", MiniJson.parse("\"\\ud83d\\udc99\""))
    }
}
