package com.patronhubdevs.quicknotes.domain

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * The ONE serialised execution path to the vault / database (F-01, F-04).
 *
 *  - every block runs on [dispatcher] (never the caller's thread, so never the Android main thread);
 *  - a fair FIFO [Mutex] guarantees blocks never overlap: note writes, imports, password rotation, backup export and
 *    restore are totally ordered, so a rotation can neither miss nor orphan a concurrent write;
 *  - the mutex is held until the block really finishes, even if the calling coroutine is cancelled meanwhile, so a
 *    half-run transaction can never interleave with the next operation.
 *
 * Blocks must not call [run] recursively (the mutex is not re-entrant).
 */
class VaultAccess(private val dispatcher: CoroutineDispatcher) {
    private val mutex = Mutex()

    suspend fun <T> run(block: () -> T): T = mutex.withLock { withContext(dispatcher) { block() } }

    companion object {
        /** Production: Room/SQLite work on the IO pool. */
        fun io() = VaultAccess(Dispatchers.IO)

        /** Deterministic single named thread (tests, threading assertions). */
        fun singleThread(name: String = "qn-vault"): VaultAccess =
            VaultAccess(Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }.asCoroutineDispatcher())
    }
}
