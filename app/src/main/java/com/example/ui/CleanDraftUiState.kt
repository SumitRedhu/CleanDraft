package com.example.ui

import android.graphics.Bitmap
import com.example.data.local.DocumentEntity
import com.example.data.local.PrivacySettings
import com.example.data.local.SignatureEntity
import com.example.pdf.PhotoPrivacyInspection
import com.example.pdf.PrivacyAuditSummary
import com.example.pdf.RedactionVerificationResult
import com.example.pdf.Sha256FileCheck

enum class StudioTab(val label: String) {
    FILES("Files"),
    MERGE("Merge"),
    SIGNATURES("Signatures"),
    PRIVACY("Privacy")
}

enum class DocumentFilter(val label: String) {
    ALL("All"),
    SIGNED("Signed"),
    MERGED("Merged"),
    SPLIT("Split"),
    LOCKED("Locked"),
    OCR("Has OCR")
}

sealed class ActiveEditorScreen {
    data class Viewer(val documentId: Long) : ActiveEditorScreen()
    data class SplitReorder(val documentId: Long) : ActiveEditorScreen()
    data class SignDocument(val documentId: Long) : ActiveEditorScreen()
    data class OcrExtract(val documentId: Long) : ActiveEditorScreen()
    data class MarkupRedact(val documentId: Long) : ActiveEditorScreen()
    data object CameraScanner : ActiveEditorScreen()
}

data class CleanDraftUiState(
    val activeTab: StudioTab = StudioTab.FILES,
    val activeEditor: ActiveEditorScreen? = null,
    val documents: List<DocumentEntity> = emptyList(),
    val signatures: List<SignatureEntity> = emptyList(),
    val privacySettings: PrivacySettings = PrivacySettings(),
    val isAppUnlocked: Boolean? = null,
    val searchQuery: String = "",
    val documentFilter: DocumentFilter = DocumentFilter.ALL,
    val isBusy: Boolean = false,
    val busyMessage: String = "",
    val statusBannerMessage: String? = null,
    val errorMessage: String? = null,
    val standaloneOcrText: String? = null,
    val mergeQueueIds: List<Long> = emptyList(),
    val selectedDocumentIds: Set<Long> = emptySet(),
    val unlockedPasswords: Map<Long, String> = emptyMap(),
    val pendingExportDocId: Long? = null,
    val pendingExportFilePath: String? = null,
    val pendingExportIsEncrypted: Boolean = false,
    val pendingExportDeleteDocId: Long? = null,
    val pendingExportText: String? = null,
    val pendingBinaryExportFilePath: String? = null,
    val showMarkdownDialog: Boolean = false,
    val markdownDraftTitle: String = "",
    val markdownDraftContent: String = "",
    val pendingScanImageUris: List<String> = emptyList(),
    val photoScrubInspections: List<PhotoPrivacyInspection> = emptyList(),
    val incomingChoiceImageUris: List<String> = emptyList(),
    val sha256FileCheck: Sha256FileCheck? = null,
    val lastPrivacyAudit: PrivacyAuditSummary? = null,
    val lastRedactionVerification: RedactionVerificationResult? = null
) {
    val filteredDocuments: List<DocumentEntity>
        get() {
            val q = searchQuery.trim().lowercase()
            return documents.filter { doc ->
                val matchesFilter = when (documentFilter) {
                    DocumentFilter.ALL -> true
                    DocumentFilter.SIGNED -> doc.isSigned
                    DocumentFilter.MERGED -> doc.status == "MERGED"
                    DocumentFilter.SPLIT -> doc.status == "SPLIT"
                    DocumentFilter.LOCKED -> doc.isEncrypted
                    DocumentFilter.OCR -> doc.hasOcrText
                }
                val matchesQuery = q.isEmpty() ||
                    doc.title.lowercase().contains(q) ||
                    doc.extractedText.lowercase().contains(q) ||
                    doc.sha256.lowercase().startsWith(q)
                matchesFilter && matchesQuery
            }
        }
}

sealed class ViewerPagePreviewState {
    data object Loading : ViewerPagePreviewState()
    data class Ready(val bitmap: Bitmap, val pageCount: Int) : ViewerPagePreviewState()
    data object Locked : ViewerPagePreviewState()
    data class Error(val message: String) : ViewerPagePreviewState()
}
