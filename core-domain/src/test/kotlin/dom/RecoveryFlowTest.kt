package com.patronhubdevs.quicknotes.domain

import com.patronhubdevs.quicknotes.crypto.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** v1.0.7: the forgot-password path goes through the same throttle and failure classification as a password attempt. */
class RecoveryFlowTest {
    private val fast = Argon2Params(1, 64, 1)
    private class FakeClock(var t: Long = 1_000_000) : Clock { override fun nowMs() = t }

    @Test fun wrongCodesFeedTheThrottleAndGoodCodeResetsItAndKeepsNotes() = runBlocking {
        val s = InMemoryVaultStore(); val v = VaultManager(s).create("old password 1".toCharArray(), fast)
        val repo = NoteRepository(v, VaultAccess.singleThread("t"), FakeClock()); repo.load()
        repo.create(title = "kept", body = "still here")
        val codes = v.generateRecoveryCodes(); v.close()
        val clock = FakeClock(); val t = UnlockThrottle(clock)
        repeat(4) { assertEquals(UnlockOutcome.Failure(VaultFailure.WRONG_PASSWORD), guardedUnlock(t) { VaultManager(s).recoverWithCode(RecoveryCodes.format(RecoveryCodes.generate()[0]), "x password 123".toCharArray(), fast).vault.close() }) }
        assertEquals(4, t.failures); assertFalse(t.allowed())                                       // 4th failure starts the back-off
        assertEquals(UnlockOutcome.Failure(VaultFailure.THROTTLED), guardedUnlock(t) { error("must not run while throttled") })
        clock.t += 60_000
        var opened: UnlockedVault? = null
        assertEquals(UnlockOutcome.Success, guardedUnlock(t) { opened = VaultManager(s).recoverWithCode(codes[2], "new password 22".toCharArray(), fast).vault })
        assertEquals(0, t.failures)
        val r2 = NoteRepository(opened!!, VaultAccess.singleThread("t2"), FakeClock()); r2.load()
        assertEquals("still here", r2.notes.value.single { it.title == "kept" }.body)
    }

    @Test fun userMessageForABadCodeIsNotLeakingDetail() {
        val m = UserMessages.unlock(Failures.classify(VaultException(VaultException.Kind.AUTH_FAILED, "recovery code rejected")))
        assertFalse(m.contains("rejected")); assertFalse(m.contains("slot"))
    }
}
