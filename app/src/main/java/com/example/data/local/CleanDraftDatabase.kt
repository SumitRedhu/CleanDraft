package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [DocumentEntity::class, SignatureEntity::class],
    version = 1,
    exportSchema = false
)
abstract class CleanDraftDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao
    abstract fun signatureDao(): SignatureDao

    companion object {
        private const val DATABASE_NAME = "cleandraft_workspace.db"

        @Volatile
        private var INSTANCE: CleanDraftDatabase? = null

        fun getInstance(context: Context): CleanDraftDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildInstance(context.applicationContext).also { INSTANCE = it }
            }
        }

        private fun buildInstance(appContext: Context): CleanDraftDatabase {
            val legacyVaultMigrated = LegacyDatabaseMigrator.migrateLegacyDatabaseIfNeeded(appContext)
            LegacyDatabaseMigrator.migrateLegacyPreferencesIfNeeded(appContext)

            val database = Room.databaseBuilder(
                appContext,
                CleanDraftDatabase::class.java,
                DATABASE_NAME
            ).build()

            if (!legacyVaultMigrated) return database

            // The legacy vault was swapped in under the new file name: force Room
            // to validate its schema right now. If the legacy install used a
            // different schema at the same version, hand the file back to the
            // legacy name and start from an empty vault instead of crash-looping
            // with "Room cannot verify the data integrity" on every open.
            return try {
                database.openHelper.writableDatabase
                database
            } catch (_: RuntimeException) {
                runCatching { database.close() }
                LegacyDatabaseMigrator.rollbackLegacyDatabase(appContext)
                Room.databaseBuilder(
                    appContext,
                    CleanDraftDatabase::class.java,
                    DATABASE_NAME
                ).build()
            }
        }
    }
}
