package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Database(
    entities = [DocumentEntity::class, SignatureEntity::class],
    version = 1,
    exportSchema = false
)
abstract class CleanDraftDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao
    abstract fun signatureDao(): SignatureDao

    suspend fun purgeAndCompactAllTables() = withContext(Dispatchers.IO) {
        clearAllTables()
        runCatching {
            val db = openHelper.writableDatabase
            db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { c ->
                while (c.moveToNext()) { /* force sqlite3_step */ }
            }
            db.execSQL("VACUUM")
            db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { c ->
                while (c.moveToNext()) { /* force sqlite3_step */ }
            }
        }
    }

    companion object {
        private const val DATABASE_NAME = "cleandraft_workspace.db"

        @Volatile
        private var INSTANCE: CleanDraftDatabase? = null

        fun getInstance(context: Context): CleanDraftDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CleanDraftDatabase::class.java,
                    DATABASE_NAME
                ).build().also { INSTANCE = it }
            }
        }
    }
}
