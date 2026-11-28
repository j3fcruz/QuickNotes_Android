package com.patronhubdevs.quicknotes.feature.settings

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.patronhubdevs.quicknotes.security.Session
import com.patronhubdevs.quicknotes.ui.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val Context.store: DataStore<Preferences> by preferencesDataStore("qn_settings")   // NON-SECRET prefs only

data class AppSettings(
    val autoLockSeconds: Int = 60,            // 0 = never (discouraged)
    val lockOnBackground: Boolean = true,
    val screenshotProtection: Boolean = true,
    val clipboardClearSeconds: Int = 30,      // 0 = do not clear
    val theme: Int = 0,                        // 0 system, 1 light, 2 dark
    val biometricEnabled: Boolean = false,
    val failedAttempts: Int = 0, val lockedUntilMs: Long = 0,
)

class SettingsRepository(private val ctx: Context) {
    private object K {
        val auto = intPreferencesKey("auto_lock_s"); val bg = booleanPreferencesKey("lock_bg"); val scr = booleanPreferencesKey("screen_prot")
        val clip = intPreferencesKey("clip_clear_s"); val theme = intPreferencesKey("theme"); val bio = booleanPreferencesKey("bio")
        val fails = intPreferencesKey("fails"); val until = longPreferencesKey("locked_until")
    }
    val flow: Flow<AppSettings> = ctx.store.data.map {
        AppSettings(it[K.auto] ?: 60, it[K.bg] ?: true, it[K.scr] ?: true, it[K.clip] ?: 30, it[K.theme] ?: 0, it[K.bio] ?: false, it[K.fails] ?: 0, it[K.until] ?: 0)
    }
    suspend fun update(f: (AppSettings, MutablePreferences) -> Unit) { ctx.store.edit { p -> f(AppSettings(), p) } }
    suspend fun setAutoLock(s: Int) = ctx.store.edit { it[K.auto] = s }
    suspend fun setLockOnBackground(v: Boolean) = ctx.store.edit { it[K.bg] = v }
    suspend fun setScreenProtection(v: Boolean) = ctx.store.edit { it[K.scr] = v }
    suspend fun setClipboardClear(s: Int) = ctx.store.edit { it[K.clip] = s }
    suspend fun setTheme(t: Int) = ctx.store.edit { it[K.theme] = t }
    suspend fun setBiometric(v: Boolean) = ctx.store.edit { it[K.bio] = v }
    suspend fun setThrottle(fails: Int, until: Long) = ctx.store.edit { it[K.fails] = fails; it[K.until] = until }
}

@Composable
fun SettingsScreen(settings: AppSettings, repo: SettingsRepository, session: Session, onChangePassword: () -> Unit,
                   onEnableBiometric: () -> Unit, onLockNow: () -> Unit, onAbout: () -> Unit, onRecoveryCodes: () -> Unit, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        QnTopBar("Settings")
        ContentColumn(Modifier.weight(1f)) {
            QnSection("Privacy & lock") {
                ChoiceRow("Auto-lock", settings.autoLockSeconds, listOf(15 to "15 s", 30 to "30 s", 60 to "1 min", 300 to "5 min", 900 to "15 min", 0 to "Never (not recommended)"),
                    { scope.launch { repo.setAutoLock(it) } }, subtitle = "Lock after a period of inactivity")
                RowDivider()
                SwitchRow("Lock when app goes to background", settings.lockOnBackground, { scope.launch { repo.setLockOnBackground(it) } })
                RowDivider()
                SwitchRow("Block screenshots", settings.screenshotProtection, { scope.launch { repo.setScreenProtection(it) } }, subtitle = "Also hides the app in recent apps")
                RowDivider()
                ChoiceRow("Clear clipboard", settings.clipboardClearSeconds, listOf(10 to "10 s", 30 to "30 s", 60 to "1 min", 0 to "Never"),
                    { scope.launch { repo.setClipboardClear(it) } }, subtitle = "After copying a note or backup codes")
                RowDivider()
                SwitchRow("Biometric unlock", settings.biometricEnabled && session.biometricEnrolled(), { on ->
                    if (on) onEnableBiometric() else scope.launch { session.biometric.clear(); repo.setBiometric(false) }
                }, subtitle = "This device only. Backups and a new device open only with your master password.")
            }
            QnSection("Password & recovery") {
                NavRow("Change master password", onChangePassword, icon = Icons.Default.Password, subtitle = "Re-encrypts all notes under a new key")
                RowDivider()
                NavRow("Generate new backup codes", onRecoveryCodes, icon = Icons.Default.VpnKey,
                    subtitle = "The only way to reset a forgotten master password. A new set cancels every older code; your password is asked first.")
                RowDivider()
                NavRow("Lock now", onLockNow, icon = Icons.Default.Lock)
            }
            QnSection("Appearance") {
                ChoiceRow("Theme", settings.theme, listOf(0 to "System", 1 to "Light", 2 to "Dark"), { scope.launch { repo.setTheme(it) } })
            }
            QnSection("About") {
                NavRow("About QuickNotes", onAbout, icon = Icons.Default.Info, subtitle = "Version, build and release notes")
            }
            Text("PatronHubDevs QuickNotes • PatronHubDevs IT Services\nNo ads • No analytics • No accounts • No network permission",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Space.x1))
        }
    }
}
