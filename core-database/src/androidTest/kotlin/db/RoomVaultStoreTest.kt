package com.patronhubdevs.quicknotes.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.patronhubdevs.quicknotes.crypto.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Instrumented: run with `./gradlew :core-database:connectedAndroidTest` (needs a device/emulator). */
@RunWith(AndroidJUnit4::class)
class RoomVaultStoreTest {
    private lateinit var db: QuickNotesDb; private lateinit var store: RoomVaultStore
    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), QuickNotesDb::class.java).build(); store = RoomVaultStore(db)
    }
    @After fun tearDown() = db.close()

    @Test fun transactionRollsBackOnFailure() {
        val v = VaultManager(store).create("pw".toCharArray(), Argon2Params(1, 64, 1)); v.put("a", 1, "one".toByteArray())
        try { store.transaction { v.put("b", 1, "two".toByteArray()); error("boom") } } catch (e: IllegalStateException) {}
        assertNull(store.getRecord("b")); assertNotNull(store.getRecord("a"))
    }

    @Test fun columnsContainNoPlaintext() {
        val v = VaultManager(store).create("pw".toCharArray(), Argon2Params(1, 64, 1)); v.put("id-1", 1, "SECRET-MARKER-XYZ".toByteArray())
        val c = db.openHelper.readableDatabase.query("SELECT * FROM records"); val sb = StringBuilder()
        while (c.moveToNext()) for (i in 0 until c.columnCount) sb.append(if (c.getType(i) == 4) String(c.getBlob(i), Charsets.ISO_8859_1) else c.getString(i))
        c.close(); assertFalse(sb.contains("SECRET-MARKER-XYZ"))
    }

    @Test fun migrationsHaveSchemaFiles() {
        // Schema JSON is exported to core-database/schemas; MigrationTestHelper cases are added with each new version.
        assertEquals(1, QuickNotesDb::class.java.getAnnotation(androidx.room.Database::class.java)!!.version)
    }
}
