package com.patronhubdevs.quicknotes.crypto

import org.junit.Assert.*
import org.junit.Test

/** v1.0.7: one-time backup codes for a forgotten master password. */
class RecoveryTest {
    private val fast = Argon2Params(1, 64, 1)
    private fun pw(s: String) = s.toCharArray()
    private fun vaultWithCodes(store: InMemoryVaultStore = InMemoryVaultStore()): Triple<UnlockedVault, List<String>, InMemoryVaultStore> {
        val v = VaultManager(store).create(pw("old password 1"), fast); v.put("n1", 1, "my secret note".toByteArray())
        return Triple(v, v.generateRecoveryCodes(), store)
    }
    private fun authFails(b: () -> Unit) = try { b(); fail("expected AUTH_FAILED") } catch (e: VaultException) { assertEquals(VaultException.Kind.AUTH_FAILED, e.kind) }

    @Test fun tenUniqueWellFormedCodes() {
        val (_, codes, _) = vaultWithCodes()
        assertEquals(10, codes.size); assertEquals(10, codes.toSet().size)
        for (c in codes) { assertTrue(c, Regex("([0-9A-HJKMNP-TV-Z]{4}-){4}[0-9A-HJKMNP-TV-Z]{4}").matches(c)); assertEquals(c.replace("-", ""), RecoveryCodes.normalize(c)) }
    }

    @Test fun normalizeAcceptsCaseSpacesAndLookAlikes() {
        assertEquals("0123456789ABCDEFGHJK", RecoveryCodes.normalize(" 0123-4567 89ab-cdef-ghjk "))
        assertEquals("01110ABCDEFGHJKMNPQR", RecoveryCodes.normalize("0lIiO-abcde-fghjk-mnpqr"))
        assertNull(RecoveryCodes.normalize("short")); assertNull(RecoveryCodes.normalize("0123-4567-89AB-CDEF-GHJU")); assertNull(RecoveryCodes.normalize(""))
    }

    @Test fun codeResetsPasswordAndKeepsEveryNote() {
        val (v, codes, s) = vaultWithCodes(); v.close()
        val r = VaultManager(s).recoverWithCode(codes[3].lowercase(), pw("brand new password 2"), fast)
        assertArrayEquals("my secret note".toByteArray(), r.vault.get("n1"))     // same DEK: no record re-encrypted, nothing lost
        r.vault.close()
        authFails { VaultManager(s).unlock(pw("old password 1")) }
        assertArrayEquals("my secret note".toByteArray(), VaultManager(s).unlock(pw("brand new password 2")).get("n1"))
    }

    @Test fun everyOldCodeDiesAfterUseAndAFreshSetWorks() {
        val (v, codes, s) = vaultWithCodes(); v.close()
        val r = VaultManager(s).recoverWithCode(codes[0], pw("new password 22"), fast); r.vault.close()
        assertEquals(10, r.newCodes.size); assertTrue(r.newCodes.intersect(codes.toSet()).isEmpty())
        authFails { VaultManager(s).recoverWithCode(codes[0], pw("another pass 33"), fast) }   // the used code
        authFails { VaultManager(s).recoverWithCode(codes[9], pw("another pass 33"), fast) }   // an unused code of the old set
        VaultManager(s).recoverWithCode(r.newCodes[0], pw("third password 44"), fast).vault.close()
    }

    @Test fun wrongOrMalformedCodeAndMissingSlotsAreAuthFailures() {
        val (v, codes, s) = vaultWithCodes(); v.close()
        val wrong = (RecoveryCodes.generate().first())
        authFails { VaultManager(s).recoverWithCode(wrong, pw("x password 123"), fast) }
        authFails { VaultManager(s).recoverWithCode("not a code", pw("x password 123"), fast) }
        authFails { VaultManager(s).recoverWithCode("", pw("x password 123"), fast) }
        s.putRecovery(null); authFails { VaultManager(s).recoverWithCode(codes[0], pw("x password 123"), fast) }
        VaultManager(s).unlock(pw("old password 1")).close()          // a failed recovery never changes the password
    }

    @Test fun tamperedSlotFileOpensNothing() {
        val (v, codes, s) = vaultWithCodes(); v.close()
        for (i in listOf(0, 8, 9, 20, 40, 84, 85, 100, 160, 700)) {
            val b = s.getRecovery()!!; b[i] = (b[i].toInt() xor 1).toByte(); val keep = s.getRecovery()
            s.putRecovery(b)
            val slot = if (i < 9) 0 else (i - 9) / 76      // header bytes break every slot; slot bytes break that slot's code
            authFails { VaultManager(s).recoverWithCode(codes[slot], pw("x password 123"), fast) }
            s.putRecovery(keep)
        }
        VaultManager(s).recoverWithCode(codes[0], pw("x password 123"), fast).vault.close()
    }

    @Test fun slotsAreBoundToTheirVault() {
        val (v1, c1, s1) = vaultWithCodes(); val (v2, _, s2) = vaultWithCodes(); v1.close(); v2.close()
        s2.putRecovery(s1.getRecovery())                               // slot file copied between vaults
        authFails { VaultManager(s2).recoverWithCode(c1[0], pw("x password 123"), fast) }
    }

    @Test fun rotatingTheDataKeyInvalidatesSlotsAndNeverLeavesStaleOnes() {
        val (v, codes, s) = vaultWithCodes()
        assertEquals(10, v.recoveryCodesRemaining())
        v.changePassword(pw("old password 1"), pw("rotated password 5"), rotateDataKey = true, newParams = fast)
        assertEquals(0, v.recoveryCodesRemaining()); assertNull(s.getRecovery())
        v.close(); authFails { VaultManager(s).recoverWithCode(codes[0], pw("x password 123"), fast) }
        val u = VaultManager(s).unlock(pw("rotated password 5")); assertEquals(10, u.generateRecoveryCodes().size); u.close()
    }

    @Test fun wrapOnlyPasswordChangeKeepsSlotsValid() {
        val (v, codes, s) = vaultWithCodes()
        v.changePassword(pw("old password 1"), pw("rewrapped password 6"), rotateDataKey = false, newParams = fast); v.close()
        VaultManager(s).recoverWithCode(codes[1], pw("after recovery 77"), fast).vault.close()
    }

    @Test fun regeneratingKillsTheOldSet() {
        val (v, old, s) = vaultWithCodes(); val fresh = v.generateRecoveryCodes(); v.close()
        assertTrue(old.intersect(fresh.toSet()).isEmpty())
        authFails { VaultManager(s).recoverWithCode(old[0], pw("x password 123"), fast) }
        VaultManager(s).recoverWithCode(fresh[0], pw("x password 123"), fast).vault.close()
    }

    @Test fun backupsNeverCarryTheCodesAndRestoreClearsThem() {
        val (v, codes, s) = vaultWithCodes()
        val bk = v.exportBackup()
        val dump = String(bk, Charsets.ISO_8859_1)
        assertFalse("slot file must not be inside a backup", dump.contains("QNRC1"))
        val s2 = InMemoryVaultStore(); VaultManager(s2).restoreBackup(bk, pw("old password 1")).close()
        assertNull(s2.getRecovery())                                   // restored vault starts with no codes: the app issues new ones
        authFails { VaultManager(s2).recoverWithCode(codes[0], pw("x password 123"), fast) }
        assertEquals(10, s.getRecovery()!![8].toInt())
    }

    @Test fun recoveryIsAtomicWhenStorageFailsMidWay() {
        val (v, codes, s) = vaultWithCodes(); v.close()
        val failing = object : VaultStore by s {
            override fun putRecovery(blob: ByteArray?) { if (blob != null) throw java.io.IOException("disk full"); s.putRecovery(blob) }
            override fun <T> transaction(block: () -> T): T = s.transaction(block)
        }
        try { VaultManager(failing).recoverWithCode(codes[0], pw("new password 22"), fast); fail() } catch (e: java.io.IOException) { /* expected */ }
        VaultManager(s).unlock(pw("old password 1")).close()           // header rolled back: old password still works
        VaultManager(s).recoverWithCode(codes[0], pw("new password 22"), fast).vault.close()   // and the code was not consumed
    }

    @Test fun slotFileHoldsNoPlaintextKeyMaterial() {
        val (v, codes, s) = vaultWithCodes()
        val dek = v.copyDekForDeviceWrap(); val blob = String(s.getRecovery()!!, Charsets.ISO_8859_1)
        assertFalse(blob.contains(String(dek, Charsets.ISO_8859_1)))
        for (c in codes) assertFalse(blob.contains(c.replace("-", "")))
        assertTrue(RecoverySlots.count(s.getRecovery()) == 10 && s.getRecovery()!!.size == 9 + 10 * 76)
    }
}
