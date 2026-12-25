package com.example.data.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

class CleanDraftRepository(
    private val documentDao: DocumentDao,
    private val signatureDao: SignatureDao,
    private val filesDir: File? = null,
    private val transcriptCipher: VaultTranscriptCipher? = null
) {
    val documents: Flow<List<DocumentEntity>> = documentDao.observeAllDocuments().map { docs ->
        docs.map(::decryptEntity)
    }
    val signatures: Flow<List<SignatureEntity>> = signatureDao.observeAllSignatures()

    fun observeDocument(id: Long): Flow<DocumentEntity?> = documentDao.observeDocumentById(id).map { doc ->
        doc?.let(::decryptEntity)
    }

    suspend fun getDocument(id: Long): DocumentEntity? =
        documentDao.getDocumentById(id)?.let(::decryptEntity)

    suspend fun getAllDocumentsSnapshot(): List<DocumentEntity> =
        documentDao.getAllDocumentsOnce().map(::decryptEntity)

    suspend fun getAllSignaturesSnapshot(): List<SignatureEntity> = signatureDao.getAllSignaturesOnce()

    suspend fun saveDocument(document: DocumentEntity): Long =
        documentDao.insertDocument(encryptEntity(document))

    suspend fun updateDocument(document: DocumentEntity) =
        documentDao.updateDocument(encryptEntity(document))

    suspend fun deleteDocument(document: DocumentEntity) {
        withContext(Dispatchers.IO) {
            val file = File(document.filePath)
            val canDelete = filesDir == null || WorkspacePathGuard.isAllowedDocumentFile(file, filesDir)
            if (canDelete && file.exists()) {
                SecureFileWiper.secureDelete(file)
            }
        }
        documentDao.deleteDocumentById(document.id)
    }

    suspend fun saveSignature(signature: SignatureEntity): Long = signatureDao.insertSignature(signature)

    suspend fun deleteSignature(id: Long) = signatureDao.deleteSignatureById(id)

    suspend fun wipeAllWorkspaceFilesAndRecords(onPurgeDatabase: suspend () -> Unit) {
        withContext(Dispatchers.IO) {
            val docs = runCatching { documentDao.getAllDocumentsOnce() }.getOrDefault(emptyList())
            docs.forEach { doc ->
                val file = File(doc.filePath)
                val canDelete = filesDir == null || WorkspacePathGuard.isAllowedDocumentFile(file, filesDir)
                if (canDelete && file.exists()) {
                    SecureFileWiper.secureDelete(file)
                }
            }
            filesDir?.let { root ->
                SecureFileWiper.wipeDirectoryContents(File(root, "workspace"))
                SecureFileWiper.wipeDirectoryContents(File(root, "vault"))
            }
        }
        onPurgeDatabase()
    }

    private fun encryptEntity(document: DocumentEntity): DocumentEntity {
        val cipher = transcriptCipher ?: return document
        if (document.extractedText.isEmpty()) return document
        return document.copy(extractedText = cipher.encrypt(document.extractedText))
    }

    private fun decryptEntity(document: DocumentEntity): DocumentEntity {
        val cipher = transcriptCipher ?: return document
        if (document.extractedText.isEmpty()) return document
        return document.copy(extractedText = cipher.decrypt(document.extractedText))
    }
}
