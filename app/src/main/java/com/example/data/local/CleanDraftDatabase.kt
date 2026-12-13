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
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CleanDraftDatabase::class.java,
                    DATABASE_NAME
                ).build().also { INSTANCE = it }
            }
        }
    }
}
