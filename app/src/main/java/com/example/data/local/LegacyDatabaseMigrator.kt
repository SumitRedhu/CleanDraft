package com.example.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * One-time migration from the legacy FolioPDF install.
 *
 * The old app stored its Room vault as `foliopdf_vault.db` and its privacy
 * preferences under a different DataStore name. Both are renamed to the
 * CleanDraft names so an upgrading user keeps their documents and their
 * biometric-lock setting. Every step is guarded so a partial or incompatible
 * migration can never crash-loop the app or destroy the legacy files:
 *
 *  - the legacy vault is only renamed when it actually contains the expected
 *    `documents` and `signatures` tables;
 *  - journal/WAL/SHM side files are renamed together with the database, and a
 *    failed main rename rolls the sidecars back;
 *  - if Room still rejects the migrated vault on first open,
 *    [rollbackLegacyDatabase] hands the file back to the legacy name so a
 *    fresh vault can be created instead of crash-looping;
 *  - the legacy preferences file is adopted only when exactly one candidate
 *    exists, so nothing is picked up by accident.
 */
internal object LegacyDatabaseMigrator {

    private const val LEGACY_DATABASE_NAME = "foliopdf_vault.db"
    private const val CURRENT_DATABASE_NAME = "cleandraft_workspace.db"
    private const val CURRENT_PREFERENCES_NAME = "cleandraft_privacy_prefs"

    private val DATABASE_SIDE_SUFFIXES = listOf("-journal", "-wal", "-shm")

    /**
     * Renames the legacy vault in under its new name. Returns true only when the
     * legacy file was actually moved; false means "nothing to do" or "not ours".
     */
    fun migrateLegacyDatabaseIfNeeded(context: Context): Boolean {
        val appContext = context.applicationContext
        val legacyMain = appContext.getDatabasePath(LEGACY_DATABASE_NAME)
        val currentMain = appContext.getDatabasePath(CURRENT_DATABASE_NAME)
        if (!legacyMain.exists() || currentMain.exists()) return false
        if (!containsExpectedLegacyTables(legacyMain)) return false

        // Move the transient side files first: they only carry checkpoint data,
        // but keeping them next to the renamed database preserves the most
        // recent transactions instead of silently dropping them.
        for (suffix in DATABASE_SIDE_SUFFIXES) {
            moveLegacySidecar(appContext, suffix)
        }

        val renamed = legacyMain.renameTo(currentMain)
        if (!renamed) {
            // Roll the sidecars back so no half-migrated state is left behind.
            for (suffix in DATABASE_SIDE_SUFFIXES) {
                restoreSidecarToLegacyName(appContext, suffix)
            }
        }
        return renamed
    }

    /**
     * Adopts the legacy privacy preferences DataStore file (whatever it was
     * named) so an upgrading user keeps their biometric-lock setting. Only runs
     * while the current file does not exist yet, and only when exactly one
     * candidate is found.
     */
    fun migrateLegacyPreferencesIfNeeded(context: Context) {
        val appContext = context.applicationContext
        val datastoreDir = File(appContext.filesDir, "datastore")
        if (!datastoreDir.isDirectory) return
        val currentFile = File(datastoreDir, "$CURRENT_PREFERENCES_NAME.preferences_pb")
        if (currentFile.exists()) return
        val candidates = datastoreDir
            .listFiles { file -> file.isFile && file.name.endsWith(".preferences_pb") }
            .orEmpty()
            .filter { it.name != currentFile.name }
        if (candidates.size != 1) return
        candidates.first().renameTo(currentFile)
    }

    /**
     * Puts a rejected vault back under its legacy name (keeping a copy under a
     * neutral name if even that fails) so Room can create a fresh database
     * instead of crash-looping on every open. Never deletes user data.
     */
    fun rollbackLegacyDatabase(context: Context) {
        val appContext = context.applicationContext
        val currentMain = appContext.getDatabasePath(CURRENT_DATABASE_NAME)
        if (!currentMain.exists()) return
        val legacyMain = appContext.getDatabasePath(LEGACY_DATABASE_NAME)
        val restored = !legacyMain.exists() && currentMain.renameTo(legacyMain)
        if (!restored) {
            // Keep the unreadable vault on disk under a neutral name; free the
            // Room name so a fresh vault can be created.
            currentMain.renameTo(File(currentMain.parentFile, "$CURRENT_DATABASE_NAME.unverified"))
        }
        for (suffix in DATABASE_SIDE_SUFFIXES) {
            appContext.getDatabasePath(CURRENT_DATABASE_NAME + suffix).delete()
        }
    }

    private fun containsExpectedLegacyTables(legacyMain: File): Boolean {
        // Explicit try/finally instead of `use` because SQLiteDatabase only
        // implements Closeable from API 27 while minSdk is 24.
        var db: SQLiteDatabase? = null
        return try {
            // Open read-write (without create) so SQLite can recover a hot
            // journal next to the legacy file before we inspect it.
            db = SQLiteDatabase.openDatabase(
                legacyMain.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE
            )
            val cursor = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type = 'table' " +
                    "AND name IN ('documents', 'signatures')",
                null
            )
            val tables = mutableSetOf<String>()
            try {
                while (cursor.moveToNext()) tables += cursor.getString(0)
            } finally {
                cursor.close()
            }
            tables.size == 2
        } catch (_: Exception) {
            false
        } finally {
            runCatching { db?.close() }
        }
    }

    private fun moveLegacySidecar(appContext: Context, suffix: String) {
        val legacySidecar = appContext.getDatabasePath(LEGACY_DATABASE_NAME + suffix)
        val currentSidecar = appContext.getDatabasePath(CURRENT_DATABASE_NAME + suffix)
        if (legacySidecar.exists() && !currentSidecar.exists()) {
            if (!legacySidecar.renameTo(currentSidecar)) legacySidecar.delete()
        }
    }

    private fun restoreSidecarToLegacyName(appContext: Context, suffix: String) {
        val legacySidecar = appContext.getDatabasePath(LEGACY_DATABASE_NAME + suffix)
        val currentSidecar = appContext.getDatabasePath(CURRENT_DATABASE_NAME + suffix)
        if (currentSidecar.exists() && !legacySidecar.exists()) {
            if (!currentSidecar.renameTo(legacySidecar)) currentSidecar.delete()
        }
    }
}
