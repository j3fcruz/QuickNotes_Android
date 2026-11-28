package com.patronhubdevs.quicknotes

import android.app.Application
import com.patronhubdevs.quicknotes.database.QuickNotesDb
import com.patronhubdevs.quicknotes.feature.settings.SettingsRepository
import com.patronhubdevs.quicknotes.security.AppLockController
import com.patronhubdevs.quicknotes.security.ClipboardGuard
import com.patronhubdevs.quicknotes.security.Session

class QuickNotesApp : Application() {
    lateinit var session: Session; private set
    lateinit var settings: SettingsRepository; private set
    lateinit var clipboard: ClipboardGuard; private set
    override fun onCreate() {
        super.onCreate()
        session = Session(QuickNotesDb.open(this)); settings = SettingsRepository(this); clipboard = ClipboardGuard(this)
        AppLockController(session).install()   // once per process; never from an Activity
    }
}
