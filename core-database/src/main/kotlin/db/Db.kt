package com.patronhubdevs.quicknotes.database

import android.content.Context
import androidx.room.*
import com.patronhubdevs.quicknotes.crypto.StoredRecord
import com.patronhubdevs.quicknotes.crypto.VaultStore
import java.util.concurrent.Callable

/**
 * Ciphertext-only schema. Columns: opaque UUID id, small integer kind, AEAD blob. Titles, bodies, tags,
 * folder names, timestamps and colours are all inside the encrypted blob. See SECURITY.md "Data at rest".
 */
@Entity(tableName = "records", indices = [Index("kind")])
class RecordEntity(@PrimaryKey val id: String, val kind: Int, @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val blob: ByteArray)

/** Small binary key/value table: "vault_header" (opaque header blob), "bio_dek" (Keystore-wrapped DEK, device-local) and "recovery_slots" (one-time backup-code slots, device-local). */
@Entity(tableName = "meta")
class MetaEntity(@PrimaryKey val key: String, @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val value: ByteArray)

@Dao
interface VaultDao {
    @Query("SELECT * FROM meta WHERE `key` = :k") fun meta(k: String): MetaEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putMeta(m: MetaEntity)
    @Query("DELETE FROM meta WHERE `key` = :k") fun deleteMeta(k: String)
    @Query("SELECT * FROM records WHERE id = :id") fun record(id: String): RecordEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putRecord(r: RecordEntity)
    @Query("DELETE FROM records WHERE id = :id") fun deleteRecord(id: String)
    @Query("SELECT * FROM records") fun allRecords(): List<RecordEntity>
    @Query("DELETE FROM records") fun clearRecords()
    @Query("DELETE FROM meta") fun clearMeta()
}

@Database(entities = [RecordEntity::class, MetaEntity::class], version = 1, exportSchema = true)
abstract class QuickNotesDb : RoomDatabase() {
    abstract fun dao(): VaultDao
    companion object {
        /** Add Migration objects here; each must have a test in androidTest/MigrationTest. Never use fallbackToDestructiveMigration. */
        val MIGRATIONS: Array<androidx.room.migration.Migration> = emptyArray()
        fun open(ctx: Context, name: String = "quicknotes.db"): QuickNotesDb =
            Room.databaseBuilder(ctx.applicationContext, QuickNotesDb::class.java, name)
                .addMigrations(*MIGRATIONS)
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)   // no -wal file lingering with data pages
                .build()
    }
}

/** Blocking [VaultStore] over Room. Call from Dispatchers.IO only. */
class RoomVaultStore(private val db: QuickNotesDb) : VaultStore {
    private val dao get() = db.dao()
    override fun getHeader() = dao.meta(HEADER)?.value
    override fun putHeader(header: ByteArray) = dao.putMeta(MetaEntity(HEADER, header))
    override fun getRecord(id: String) = dao.record(id)?.let { StoredRecord(it.id, it.kind, it.blob) }
    override fun putRecord(r: StoredRecord) = dao.putRecord(RecordEntity(r.id, r.kind, r.blob))
    override fun deleteRecord(id: String) = dao.deleteRecord(id)
    override fun listRecords() = dao.allRecords().map { StoredRecord(it.id, it.kind, it.blob) }
    override fun clearAll() { dao.clearRecords(); dao.deleteMeta(HEADER); dao.deleteMeta(RECOVERY) }
    override fun getRecovery() = dao.meta(RECOVERY)?.value
    override fun putRecovery(blob: ByteArray?) { if (blob == null) dao.deleteMeta(RECOVERY) else dao.putMeta(MetaEntity(RECOVERY, blob)) }
    override fun <T> transaction(block: () -> T): T = db.runInTransaction(Callable { block() })

    // device-local, never part of backups
    fun getBiometricBlob() = dao.meta(BIO)?.value
    fun putBiometricBlob(b: ByteArray) = dao.putMeta(MetaEntity(BIO, b))
    fun clearBiometricBlob() = dao.deleteMeta(BIO)
    private companion object { const val HEADER = "vault_header"; const val BIO = "bio_dek"; const val RECOVERY = "recovery_slots" }
}
