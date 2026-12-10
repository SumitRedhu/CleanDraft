package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "signatures")
data class SignatureEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val strokesJson: String,
    val colorArgb: Long,
    val strokeWidthFactor: Float = 0.012f,
    val createdAt: Long = System.currentTimeMillis()
)
