package com.example.data.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

class CleanDraftRepository(
    private val documentDao: DocumentDao,
    private val signatureDao: SignatureDao,
    private val filesDir: File? = null
) {
    val documents: Flow<List<DocumentEntity>> = documentDao.observeAllDocuments()
    val signatures: Flow<List<SignatureEntity>> = signatureDao.observeAllSignatures()

    fun observeDocument(id: Long): Flow<DocumentEntity?> = documentDao.observeDocumentById(id)

    suspend fun getDocument(id: Long): DocumentEntity? = documentDao.getDocumentById(id)

    suspend fun getAllDocumentsSnapshot(): List<DocumentEntity> = documentDao.getAllDocumentsOnce()

    suspend fun getAllSignaturesSnapshot(): List<SignatureEntity> = signatureDao.getAllSignaturesOnce()

    suspend fun saveDocument(document: DocumentEntity): Long = documentDao.insertDocument(document)

    suspend fun updateDocument(document: DocumentEntity) = documentDao.updateDocument(document)

    suspend fun deleteDocument(document: DocumentEntity) {
        withContext(Dispatchers.IO) {
            val file = File(document.filePath)
            val canDelete = filesDir == null || WorkspacePathGuard.isAllowedDocumentFile(file, filesDir)
            if (canDelete && file.exists()) {
                runCatching { file.delete() }
            }
        }
        documentDao.deleteDocumentById(document.id)
    }

    suspend fun saveSignature(signature: SignatureEntity): Long = signatureDao.insertSignature(signature)

    suspend fun deleteSignature(id: Long) = signatureDao.deleteSignatureById(id)
}
