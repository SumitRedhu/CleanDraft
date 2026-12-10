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
        @Volatile
        private var INSTANCE: CleanDraftDatabase? = null

        fun getInstance(context: Context): CleanDraftDatabase {
            return INSTANCE ?: synchronized(this) {
                val appContext = context.applicationContext
                val legacyDb = appContext.getDatabasePath("foliopdf_vault.db")
                val newDb = appContext.getDatabasePath("cleandraft_workspace.db")
                if (legacyDb.exists() && !newDb.exists()) {
                    legacyDb.renameTo(newDb)
                    val legacyWal = appContext.getDatabasePath("foliopdf_vault.db-wal")
                    val legacyShm = appContext.getDatabasePath("foliopdf_vault.db-shm")
                    if (legacyWal.exists()) legacyWal.renameTo(appContext.getDatabasePath("cleandraft_workspace.db-wal"))
                    if (legacyShm.exists()) legacyShm.renameTo(appContext.getDatabasePath("cleandraft_workspace.db-shm"))
                }
                INSTANCE ?: Room.databaseBuilder(
                    appContext,
                    CleanDraftDatabase::class.java,
                    "cleandraft_workspace.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
