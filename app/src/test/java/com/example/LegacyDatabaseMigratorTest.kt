package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CleanDraftDatabase
import com.example.data.local.DocumentEntity
import com.example.data.local.LegacyDatabaseMigrator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LegacyDatabaseMigratorTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    // ---------------------------------------------------------------------
    // Database migration
    // ---------------------------------------------------------------------

    @Test
    fun `valid legacy vault is migrated and its documents survive`() {
        // Build a genuine Room vault under the legacy name and store one document.
        val legacy = Room.databaseBuilder(context, CleanDraftDatabase::class.java, "foliopdf_vault.db").build()
        try {
            runBlocking { legacy.documentDao().insertDocument(document("Legacy Contract")) }
        } finally {
            legacy.close()
        }

        assertTrue(LegacyDatabaseMigrator.migrateLegacyDatabaseIfNeeded(context))

        assertFalse(context.getDatabasePath("foliopdf_vault.db").exists())
        assertTrue(context.getDatabasePath("cleandraft_workspace.db").exists())

        // The migrated vault must open and read through the new Room name.
        val migrated = Room.databaseBuilder(
            context,
            CleanDraftDatabase::class.java,
            "cleandraft_workspace.db"
        ).build()
        try {
            val titles = runBlocking { migrated.documentDao().getAllDocumentsOnce().map { it.title } }
            assertEquals(listOf("Legacy Contract"), titles)
        } finally {
            migrated.close()
        }
    }

    @Test
    fun `legacy vault with unexpected schema is not adopted`() {
        createPlainSqlite("foliopdf_vault.db") {
            execSQL("CREATE TABLE unrelated(a TEXT)")
        }

        assertFalse(LegacyDatabaseMigrator.migrateLegacyDatabaseIfNeeded(context))

        // The unknown file stays untouched and Room can still start fresh.
        assertTrue(context.getDatabasePath("foliopdf_vault.db").exists())
        assertFalse(context.getDatabasePath("cleandraft_workspace.db").exists())
    }

    @Test
    fun `no legacy vault is a no-op`() {
        assertFalse(LegacyDatabaseMigrator.migrateLegacyDatabaseIfNeeded(context))
        assertFalse(context.getDatabasePath("cleandraft_workspace.db").exists())
    }

    @Test
    fun `migration never orphans files under the legacy name`() {
        createPlainSqlite("foliopdf_vault.db") {
            execSQL("CREATE TABLE documents(id INTEGER PRIMARY KEY, title TEXT)")
            execSQL("CREATE TABLE signatures(id INTEGER PRIMARY KEY, label TEXT)")
        }
        context.getDatabasePath("foliopdf_vault.db-wal").writeBytes(byteArrayOf(1, 2, 3))
        context.getDatabasePath("foliopdf_vault.db-journal").writeBytes(byteArrayOf(4, 5, 6))

        assertTrue(LegacyDatabaseMigrator.migrateLegacyDatabaseIfNeeded(context))

        // The schema-validation open performs SQLite recovery, which legitimately
        // consumes transient sidecars (a hot journal / wal is replayed or
        // checkpointed into the main file before the rename), or moves them to
        // the new name when the engine leaves them behind. Either way nothing
        // may stay orphaned under the legacy name after a successful migration.
        assertTrue(context.getDatabasePath("cleandraft_workspace.db").exists())
        assertFalse(context.getDatabasePath("foliopdf_vault.db").exists())
        assertFalse(context.getDatabasePath("foliopdf_vault.db-wal").exists())
        assertFalse(context.getDatabasePath("foliopdf_vault.db-journal").exists())
        assertFalse(context.getDatabasePath("foliopdf_vault.db-shm").exists())
    }

    @Test
    fun `rollback returns a rejected vault to the legacy name`() {
        createPlainSqlite("cleandraft_workspace.db") {
            execSQL("CREATE TABLE documents(id INTEGER PRIMARY KEY)")
        }
        context.getDatabasePath("cleandraft_workspace.db-journal").writeBytes(byteArrayOf(1))

        LegacyDatabaseMigrator.rollbackLegacyDatabase(context)

        assertTrue(context.getDatabasePath("foliopdf_vault.db").exists())
        assertFalse(context.getDatabasePath("cleandraft_workspace.db").exists())
        assertFalse(context.getDatabasePath("cleandraft_workspace.db-journal").exists())
    }

    // ---------------------------------------------------------------------
    // Privacy preferences migration
    // ---------------------------------------------------------------------

    @Test
    fun `single legacy privacy preferences file is adopted`() {
        val datastoreDir = File(context.filesDir, "datastore").apply { mkdirs() }
        File(datastoreDir, "foliopdf_privacy_prefs.preferences_pb").writeBytes(byteArrayOf(7))

        LegacyDatabaseMigrator.migrateLegacyPreferencesIfNeeded(context)

        assertTrue(File(datastoreDir, "cleandraft_privacy_prefs.preferences_pb").exists())
        assertFalse(File(datastoreDir, "foliopdf_privacy_prefs.preferences_pb").exists())
    }

    @Test
    fun `ambiguous legacy preferences files are left alone`() {
        val datastoreDir = File(context.filesDir, "datastore").apply { mkdirs() }
        File(datastoreDir, "a.preferences_pb").writeBytes(byteArrayOf(1))
        File(datastoreDir, "b.preferences_pb").writeBytes(byteArrayOf(2))

        LegacyDatabaseMigrator.migrateLegacyPreferencesIfNeeded(context)

        assertTrue(File(datastoreDir, "a.preferences_pb").exists())
        assertTrue(File(datastoreDir, "b.preferences_pb").exists())
        assertFalse(File(datastoreDir, "cleandraft_privacy_prefs.preferences_pb").exists())
    }

    @Test
    fun `current preferences file is never overwritten`() {
        val datastoreDir = File(context.filesDir, "datastore").apply { mkdirs() }
        File(datastoreDir, "cleandraft_privacy_prefs.preferences_pb").writeBytes(byteArrayOf(9))
        File(datastoreDir, "legacy.preferences_pb").writeBytes(byteArrayOf(1))

        LegacyDatabaseMigrator.migrateLegacyPreferencesIfNeeded(context)

        assertEquals(2, datastoreDir.listFiles()!!.size)
        assertTrue(File(datastoreDir, "legacy.preferences_pb").exists())
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun createPlainSqlite(name: String, body: SQLiteDatabase.() -> Unit) {
        val db = SQLiteDatabase.openOrCreateDatabase(
            context.getDatabasePath(name).absolutePath,
            null
        )
        try {
            db.body()
        } finally {
            db.close()
        }
    }

    private fun document(title: String) = DocumentEntity(
        title = title,
        filePath = "/data/user/0/com.example/files/workspace/$title.pdf",
        fileSizeBytes = 1024L,
        pageCount = 2,
        sha256 = "abc123"
    )
}
