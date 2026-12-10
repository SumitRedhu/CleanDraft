package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class DocumentStatus(val label: String) {
    IMPORTED("Imported"),
    MERGED("Merged"),
    SPLIT("Split"),
    SIGNED("Signed"),
    LOCKED("Encrypted"),
    SCANNED("Scanned"),
    REDACTED("Redacted"),
    OCR_PDF("Searchable PDF"),
    COMPRESSED("Compressed"),
    STAMPED("Stamped"),
    TYPESET("MD / TXT")
}

@Entity(tableName = "documents")
data class DocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val filePath: String,
    val fileSizeBytes: Long,
    val pageCount: Int,
    val sha256: String,
    val status: String = DocumentStatus.IMPORTED.name,
    val isEncrypted: Boolean = false,
    val isSigned: Boolean = false,
    val hasOcrText: Boolean = false,
    val extractedText: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
