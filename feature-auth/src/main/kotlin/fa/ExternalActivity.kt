package com.patronhubdevs.quicknotes.feature.auth

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.patronhubdevs.quicknotes.security.Session

/**
 * Launcher for system UI that moves QuickNotes to the background on purpose (Storage Access Framework pickers).
 * The app-lock policy gets a bounded grace period ([com.patronhubdevs.quicknotes.domain.AutoLockPolicy.externalGraceMs])
 * that is closed by the result callback - which the framework invokes for both a selection and a cancel.
 * If the user wanders off, the grace expires and the vault locks when the app returns.
 *
 * Side effects happen in click/callback handlers only, never during composition.
 */
@Composable
fun <I, O> rememberGuardedLauncher(session: Session, contract: ActivityResultContract<I, O>, onResult: (O) -> Unit): (I) -> Unit {
    val current by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(contract) { r -> session.endExternalActivity(); current(r) }
    return { input ->
        session.beginExternalActivity()
        try { launcher.launch(input) } catch (e: Exception) { session.endExternalActivity(); throw e }
    }
}
