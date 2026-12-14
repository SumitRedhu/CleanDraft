package com.example.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.CleanDraftDatabase
import com.example.data.local.CleanDraftRepository
import com.example.data.local.DocumentEntity
import com.example.data.local.PrivacyPreferences
import com.example.data.local.SignatureEntity
import com.example.data.local.VaultTranscriptCipher
import com.example.data.local.WorkspacePathGuard
import com.example.pdf.CompressionPreset
import com.example.pdf.ExportImageFormat
import com.example.pdf.MarkdownPdfEngine
import com.example.pdf.MarkdownPdfOptions
import com.example.pdf.MarkupKind
import com.example.pdf.OcrExtractionResult
import com.example.pdf.PageEditSpec
import com.example.pdf.PageMarkupBox
import com.example.pdf.PageRenderResult
import com.example.pdf.PdfEngine
import com.example.pdf.PdfFormFieldSpec
import com.example.pdf.PdfFormFillValue
import com.example.pdf.PdfMetadataInfo
import com.example.pdf.PdfProToolsEngine
import com.example.pdf.PdfSearchHit
import com.example.pdf.PrivacyToolsEngine
import com.example.pdf.ScanFilterMode
import com.example.pdf.SignatureStroke
import com.example.pdf.SignatureStrokeCodec
import com.example.pdf.StampConfig
import com.example.pdf.mergeSinglePageOcrTranscript
import com.example.pdf.searchPageTexts
import com.example.ui.components.ClipboardPrivacyHelper
import com.example.ui.screens.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class CleanDraftViewModel(application: Application) : AndroidViewModel(application) {

    private val database = CleanDraftDatabase.getInstance(application)
    private val repository = CleanDraftRepository(
        documentDao = database.documentDao(),
        signatureDao = database.signatureDao(),
        filesDir = application.filesDir,
        transcriptCipher = VaultTranscriptCipher()
    )
    private val privacyPrefs = PrivacyPreferences(application)
    private val pdfEngine = PdfEngine(application)
    private val proToolsEngine = PdfProToolsEngine(application)
    private val markdownPdfEngine = MarkdownPdfEngine(application)
    private val privacyToolsEngine = PrivacyToolsEngine(application)

    private val localState = MutableStateFlow(CleanDraftUiState())
    private val cacheSizeKb = (Runtime.getRuntime().maxMemory() / 1024L / 8L)
        .toInt()
        .coerceIn(8192, 48 * 1024)
    private val bitmapCache = object : LruCache<String, Bitmap>(cacheSizeKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val pageTextCache = object : LruCache<String, List<String>>(16) {}
    private val systemFlowLockPolicy = SystemFlowLockPolicy()

    init {
        viewModelScope.launch {
            val initialSettings = privacyPrefs.settings.first()
            localState.update {
                it.copy(isAppUnlocked = !initialSettings.biometricLockEnabled)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val cache = getApplication<Application>().cacheDir
            File(cache, "pdf_tmp").deleteRecursively()
            pruneOldTempFiles(File(cache, "exports"), maxAgeMs = 15L * 60L * 1000L)
            pruneOldTempFiles(File(cache, "cam_scans"), maxAgeMs = 15L * 60L * 1000L)
        }
    }

    val uiState: StateFlow<CleanDraftUiState> = combine(
        localState,
        repository.documents,
        repository.signatures,
        privacyPrefs.settings
    ) { state, docs, sigs, settings ->
        val validIds = docs.mapTo(mutableSetOf()) { it.id }
        state.copy(
            documents = docs,
            signatures = sigs,
            privacySettings = settings,
            mergeQueueIds = state.mergeQueueIds.filter { it in validIds },
            selectedDocumentIds = state.selectedDocumentIds.filter { it in validIds }.toSet()
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = CleanDraftUiState()
    )

    private fun lockAppState(state: CleanDraftUiState): CleanDraftUiState {
        val protectedDocIds = uiState.value.documents
            .filter { it.isEncrypted }
            .mapTo(mutableSetOf()) { it.id } + state.unlockedPasswords.keys
        val nextEditor = when (val ed = state.activeEditor) {
            is ActiveEditorScreen.SplitReorder ->
                if (ed.documentId in protectedDocIds) ActiveEditorScreen.Viewer(ed.documentId) else ed
            is ActiveEditorScreen.SignDocument ->
                if (ed.documentId in protectedDocIds) ActiveEditorScreen.Viewer(ed.documentId) else ed
            is ActiveEditorScreen.OcrExtract ->
                if (ed.documentId in protectedDocIds) ActiveEditorScreen.Viewer(ed.documentId) else ed
            is ActiveEditorScreen.MarkupRedact ->
                if (ed.documentId in protectedDocIds) ActiveEditorScreen.Viewer(ed.documentId) else ed
            else -> ed
        }
        return state.copy(
            isAppUnlocked = false,
            unlockedPasswords = emptyMap(),
            activeEditor = nextEditor
        )
    }

    private fun purgeSensitiveSessionCaches() {
        bitmapCache.evictAll()
        pageTextCache.evictAll()
        ClipboardPrivacyHelper.clearSensitiveClipIfStillOurs(getApplication())
        viewModelScope.launch(Dispatchers.IO) {
            val cache = getApplication<Application>().cacheDir
            File(cache, "pdf_tmp").deleteRecursively()
            File(cache, "exports").deleteRecursively()
        }
    }

    fun setAppUnlocked(unlocked: Boolean) {
        if (unlocked) {
            systemFlowLockPolicy.clearSystemFlowActive()
        } else {
            // Explicitly ending the session clears sensitive clipboard text,
            // in-memory caches, and any leftover decrypted temp files on disk.
            purgeSensitiveSessionCaches()
        }
        localState.update {
            if (unlocked) {
                it.copy(isAppUnlocked = true)
            } else {
                lockAppState(it)
            }
        }
    }

    fun markSystemFlowActive() {
        systemFlowLockPolicy.markSystemFlowActive()
    }

    fun clearSystemFlowActive() {
        systemFlowLockPolicy.clearSystemFlowActive()
    }

    fun onActivityPaused() {
        systemFlowLockPolicy.onActivityPaused()
    }

    fun onActivityResumed() {
        systemFlowLockPolicy.onActivityResumed()
    }

    fun onAppBackgrounded() {
        val shouldLock = systemFlowLockPolicy.onAppBackgrounded(
            biometricLockEnabled = uiState.value.privacySettings.biometricLockEnabled
        )
        if (shouldLock) {
            purgeSensitiveSessionCaches()
            localState.update(::lockAppState)
        }
    }

    fun onAppForegrounded() {
        val shouldLock = systemFlowLockPolicy.onAppForegrounded(
            biometricLockEnabled = uiState.value.privacySettings.biometricLockEnabled
        )
        if (shouldLock) {
            purgeSensitiveSessionCaches()
            localState.update(::lockAppState)
        }
    }

    fun setStripMetadataDefault(enabled: Boolean) {
        viewModelScope.launch {
            privacyPrefs.setStripMetadataOnExportDefault(enabled)
        }
    }

    fun setStripActiveContentDefault(enabled: Boolean) {
        viewModelScope.launch {
            privacyPrefs.setStripActiveContentOnExportDefault(enabled)
        }
    }

    fun setBiometricLockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            privacyPrefs.setBiometricLockEnabled(enabled)
            localState.update {
                it.copy(
                    statusBannerMessage = if (enabled) {
                        "Biometric app lock enabled."
                    } else {
                        "Biometric app lock disabled."
                    }
                )
            }
        }
    }

    fun setFlagSecureEnabled(enabled: Boolean) {
        viewModelScope.launch {
            privacyPrefs.setFlagSecureEnabled(enabled)
            localState.update {
                it.copy(
                    statusBannerMessage = if (enabled) {
                        "Screenshot & Recents preview blocking enabled."
                    } else {
                        "Screenshot & Recents preview blocking disabled."
                    }
                )
            }
        }
    }

    fun selectTab(tab: StudioTab) {
        localState.update {
            it.copy(activeTab = tab, activeEditor = null, selectedDocumentIds = emptySet())
        }
    }

    fun toggleDocumentSelection(docId: Long) {
        localState.update { state ->
            val updated = if (docId in state.selectedDocumentIds) {
                state.selectedDocumentIds - docId
            } else {
                state.selectedDocumentIds + docId
            }
            state.copy(selectedDocumentIds = updated)
        }
    }

    fun selectAllFilteredDocuments() {
        val ids = uiState.value.filteredDocuments.mapTo(mutableSetOf()) { it.id }
        localState.update { it.copy(selectedDocumentIds = ids) }
    }

    fun clearDocumentSelection() {
        localState.update { it.copy(selectedDocumentIds = emptySet()) }
    }

    fun batchDeleteSelected() {
        val selected = localState.value.selectedDocumentIds
        if (selected.isEmpty()) return
        viewModelScope.launch {
            var count = 0
            selected.forEach { docId ->
                repository.getDocument(docId)?.let { doc ->
                    repository.deleteDocument(doc)
                    count++
                }
            }
            localState.update {
                it.copy(
                    selectedDocumentIds = emptySet(),
                    unlockedPasswords = it.unlockedPasswords - selected,
                    statusBannerMessage = "Removed $count working copy(s)."
                )
            }
        }
    }

    fun batchScrubSelectedMetadata() {
        val selected = localState.value.selectedDocumentIds
        if (selected.isEmpty()) return
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Scrubbing metadata from ${selected.size} PDF(s)...") }
            var scrubbedCount = 0
            var skippedLocked = 0
            try {
                selected.forEach { docId ->
                    val doc = repository.getDocument(docId) ?: return@forEach
                    val pwd = localState.value.unlockedPasswords[doc.id]
                    if (doc.isEncrypted && pwd == null) {
                        skippedLocked++
                        return@forEach
                    }
                    val clean = proToolsEngine.scrubMetadataToWorkspaceFile(
                        inputFile = File(doc.filePath),
                        outputTitle = "${doc.title}_Clean",
                        preserveDates = false,
                        stripScriptsAndLinks = true,
                        password = pwd
                    )
                    repository.saveDocument(clean)
                    scrubbedCount++
                }
                val suffix = if (skippedLocked > 0) " ($skippedLocked locked skipped)" else ""
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        selectedDocumentIds = emptySet(),
                        statusBannerMessage = "Sanitized $scrubbedCount PDF(s)$suffix."
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Batch sanitize failed."
                    )
                }
            }
        }
    }

    fun batchCompressSelected(preset: CompressionPreset = CompressionPreset.BALANCED) {
        val selected = localState.value.selectedDocumentIds
        if (selected.isEmpty()) return
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Compressing ${selected.size} PDF(s)...") }
            var count = 0
            var totalSaved = 0L
            var skippedLocked = 0
            try {
                selected.forEach { docId ->
                    val doc = repository.getDocument(docId) ?: return@forEach
                    val pwd = localState.value.unlockedPasswords[doc.id]
                    if (doc.isEncrypted && pwd == null) {
                        skippedLocked++
                        return@forEach
                    }
                    val result = proToolsEngine.compressPdf(
                        inputFile = File(doc.filePath),
                        preset = preset,
                        outputTitle = "${doc.title}_Compressed",
                        password = pwd
                    )
                    repository.saveDocument(result.document)
                    totalSaved += (result.originalBytes - result.compressedBytes).coerceAtLeast(0L)
                    count++
                }
                val suffix = if (skippedLocked > 0) " ($skippedLocked locked skipped)" else ""
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        selectedDocumentIds = emptySet(),
                        statusBannerMessage = "Compressed $count PDF(s) • saved ${formatSize(totalSaved)}$suffix."
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Batch compress failed."
                    )
                }
            }
        }
    }

    fun batchQueueSelectedForMerge() {
        val selected = localState.value.selectedDocumentIds
        if (selected.size < 2) {
            localState.update { it.copy(errorMessage = "Select at least 2 PDFs to merge.") }
            return
        }
        val docs = uiState.value.documents
        val orderedIds = docs.filter { it.id in selected }.map { it.id }
        if (docs.any { it.id in selected && it.isEncrypted }) {
            localState.update { it.copy(errorMessage = "Decrypt password-protected PDFs before queuing for merge.") }
            return
        }
        localState.update {
            it.copy(
                mergeQueueIds = (it.mergeQueueIds + orderedIds).distinct(),
                selectedDocumentIds = emptySet(),
                activeTab = StudioTab.MERGE,
                statusBannerMessage = "Queued ${orderedIds.size} PDFs in Merge Studio."
            )
        }
    }

    fun openEditor(screen: ActiveEditorScreen) {
        localState.update { it.copy(activeEditor = screen) }
    }

    fun closeEditor() {
        localState.update { it.copy(activeEditor = null) }
    }

    fun updateSearchQuery(query: String) {
        localState.update { it.copy(searchQuery = query) }
    }

    fun selectDocumentFilter(filter: DocumentFilter) {
        localState.update { it.copy(documentFilter = filter) }
    }

    fun clearMessages() {
        localState.update { it.copy(statusBannerMessage = null, errorMessage = null) }
    }

    fun showMessage(message: String, isError: Boolean = false) {
        localState.update {
            if (isError) it.copy(errorMessage = message) else it.copy(statusBannerMessage = message)
        }
    }

    fun dismissStandaloneOcr() {
        localState.update { it.copy(standaloneOcrText = null) }
    }

    fun importPdfs(uris: List<Uri>, addToMergeQueue: Boolean = false) {
        val safeUris = filterSafeIncomingUris(uris)
        if (safeUris.isEmpty()) return
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Importing ${safeUris.size} PDF(s)...") }
            try {
                val importedIds = mutableListOf<Long>()
                safeUris.forEach { uri ->
                    val entity = pdfEngine.importPdfFromUri(uri)
                    val id = repository.saveDocument(entity)
                    importedIds.add(id)
                }
                localState.update { state ->
                    state.copy(
                        isBusy = false,
                        busyMessage = "",
                        statusBannerMessage = if (addToMergeQueue) {
                            "Added ${importedIds.size} PDF(s) to Merge Queue."
                        } else {
                            "Imported ${importedIds.size} document(s) into workspace."
                        },
                        mergeQueueIds = if (addToMergeQueue) {
                            (state.mergeQueueIds + importedIds).distinct()
                        } else {
                            state.mergeQueueIds
                        },
                        activeTab = if (addToMergeQueue) StudioTab.MERGE else state.activeTab,
                        activeEditor = when {
                            addToMergeQueue -> null
                            importedIds.size == 1 -> ActiveEditorScreen.Viewer(importedIds.first())
                            else -> state.activeEditor
                        }
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Failed to import PDF."
                    )
                }
            }
        }
    }

    fun queueImagesForScanFilter(uris: List<Uri>) {
        val safeUris = filterSafeIncomingUris(uris)
        if (safeUris.isEmpty()) return
        localState.update { it.copy(pendingScanImageUris = safeUris.map { u -> u.toString() }) }
    }

    fun dismissScanFilterDialog() {
        val pending = localState.value.pendingScanImageUris
        localState.update { it.copy(pendingScanImageUris = emptyList()) }
        cleanupCameraScanFiles(pending.map { Uri.parse(it) })
    }

    fun createPdfFromImages(
        uris: List<Uri>,
        title: String,
        filterMode: ScanFilterMode = ScanFilterMode.ORIGINAL
    ) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            localState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "Converting ${uris.size} image(s) (${filterMode.label}, EXIF stripped)...",
                    pendingScanImageUris = emptyList()
                )
            }
            try {
                val doc = pdfEngine.createPdfFromImages(uris, title, filterMode)
                val id = repository.saveDocument(doc)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        statusBannerMessage = "Created ${doc.title}.pdf (${doc.pageCount} pages, EXIF removed).",
                        activeEditor = ActiveEditorScreen.Viewer(id)
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Image-to-PDF conversion failed."
                    )
                }
            } finally {
                cleanupCameraScanFiles(uris)
            }
        }
    }

    fun inspectPhotosForScrub(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Inspecting photo EXIF/GPS headers...") }
            try {
                val inspections = privacyToolsEngine.inspectPhotosForExif(uris)
                if (inspections.isEmpty()) {
                    throw IllegalStateException("No readable photos found.")
                }
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        photoScrubInspections = inspections
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Unable to inspect photos."
                    )
                }
            }
        }
    }

    fun dismissPhotoScrubber() {
        localState.update { it.copy(photoScrubInspections = emptyList()) }
    }

    fun prepareCleanPhotoExport(
        format: ExportImageFormat,
        onReady: (suggestedName: String, isZip: Boolean, format: ExportImageFormat) -> Unit
    ) {
        val inspections = localState.value.photoScrubInspections
        if (inspections.isEmpty()) return
        val uris = inspections.map { Uri.parse(it.uriString) }
        viewModelScope.launch {
            localState.update {
                it.copy(isBusy = true, busyMessage = "Scrubbing EXIF/GPS & re-encoding ${uris.size} photo(s)...")
            }
            try {
                val file = privacyToolsEngine.scrubPhotosToCleanOutput(uris, format, forShare = false)
                val isZip = uris.size > 1
                val suggestedName = if (isZip) {
                    "CleanDraft_Photos_Clean.zip"
                } else {
                    val base = inspections.first().displayName.substringBeforeLast('.').ifBlank { "Clean_Photo" }
                    "${base}_clean.${format.extension}"
                }
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        photoScrubInspections = emptyList(),
                        pendingBinaryExportFilePath = file.absolutePath
                    )
                }
                onReady(suggestedName, isZip, format)
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Photo scrub failed."
                    )
                }
            }
        }
    }

    fun shareCleanPhotos(
        format: ExportImageFormat,
        onIntentReady: (Intent) -> Unit
    ) {
        val inspections = localState.value.photoScrubInspections
        if (inspections.isEmpty()) return
        val uris = inspections.map { Uri.parse(it.uriString) }
        viewModelScope.launch {
            localState.update {
                it.copy(isBusy = true, busyMessage = "Preparing EXIF-free photo(s) to share...")
            }
            try {
                val shareFile = privacyToolsEngine.scrubPhotosToCleanOutput(uris, format, forShare = true)
                val uri = FileProvider.getUriForFile(
                    getApplication(),
                    "${getApplication<Application>().packageName}.fileprovider",
                    shareFile
                )
                val isZip = uris.size > 1
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = if (isZip) "application/zip" else format.mimeType
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, shareFile.name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        photoScrubInspections = emptyList()
                    )
                }
                onIntentReady(intent)
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Unable to share clean photos."
                    )
                }
            }
        }
    }

    fun verifyLocalFileSha256(uri: Uri) {
        val safeUri = filterSafeIncomingUris(listOf(uri)).firstOrNull() ?: return
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Computing local SHA-256 checksum...") }
            try {
                val result = privacyToolsEngine.computeFileSha256(safeUri)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        sha256FileCheck = result
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Checksum calculation failed."
                    )
                }
            }
        }
    }

    fun clearSha256Check() {
        localState.update { it.copy(sha256FileCheck = null) }
    }

    fun handleIncomingPdfUris(uris: List<Uri>, mergeQueue: Boolean = false) {
        if (uris.isEmpty()) return
        importPdfs(uris, addToMergeQueue = mergeQueue)
    }

    fun openMarkdownWithText(title: String, content: String) {
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(title, fallback = "Shared_Note")
        localState.update {
            it.copy(
                activeTab = StudioTab.FILES,
                activeEditor = null,
                showMarkdownDialog = true,
                markdownDraftTitle = cleanTitle,
                markdownDraftContent = content
            )
        }
    }

    fun handleIncomingImageUris(uris: List<Uri>) {
        val safeUris = filterSafeIncomingUris(uris)
        if (safeUris.isEmpty()) return
        localState.update {
            it.copy(
                activeTab = StudioTab.FILES,
                activeEditor = null,
                incomingChoiceImageUris = safeUris.map { u -> u.toString() }
            )
        }
    }

    fun dismissIncomingImagesChoice() {
        localState.update { it.copy(incomingChoiceImageUris = emptyList()) }
    }

    fun chooseIncomingImagesAsScrub() {
        val uris = localState.value.incomingChoiceImageUris.map { Uri.parse(it) }
        localState.update { it.copy(incomingChoiceImageUris = emptyList()) }
        inspectPhotosForScrub(uris)
    }

    fun chooseIncomingImagesAsPdf() {
        val strings = localState.value.incomingChoiceImageUris
        localState.update {
            it.copy(
                incomingChoiceImageUris = emptyList(),
                pendingScanImageUris = strings
            )
        }
    }

    fun openMarkdownDialog() {
        localState.update { it.copy(showMarkdownDialog = true) }
    }

    fun closeMarkdownDialog() {
        localState.update {
            it.copy(
                showMarkdownDialog = false,
                markdownDraftTitle = "",
                markdownDraftContent = ""
            )
        }
    }

    fun importMarkdownOrTextFile(uri: Uri) {
        val safeUri = filterSafeIncomingUris(listOf(uri)).firstOrNull() ?: return
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Reading Markdown / text file...") }
            try {
                val imported = markdownPdfEngine.readTextFromUri(safeUri)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        showMarkdownDialog = true,
                        markdownDraftTitle = imported.title,
                        markdownDraftContent = imported.content
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Unable to read text file."
                    )
                }
            }
        }
    }

    fun createPdfFromMarkdown(
        title: String,
        content: String,
        options: MarkdownPdfOptions
    ) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Typesetting clean PDF...") }
            try {
                val doc = markdownPdfEngine.createPdfFromMarkdown(content, title, options)
                val id = repository.saveDocument(doc)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        showMarkdownDialog = false,
                        markdownDraftTitle = "",
                        markdownDraftContent = "",
                        statusBannerMessage = "Created ${doc.title}.pdf (${doc.pageCount} pages, metadata-free).",
                        activeEditor = ActiveEditorScreen.Viewer(id)
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Markdown to PDF conversion failed."
                    )
                }
            }
        }
    }

    fun createSampleAgreement() {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Generating sample agreement PDF...") }
            try {
                val doc = pdfEngine.createSampleAgreementPdf()
                val id = repository.saveDocument(doc)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        statusBannerMessage = "Created sample 3-page agreement.",
                        activeEditor = ActiveEditorScreen.Viewer(id)
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Unable to create sample PDF."
                    )
                }
            }
        }
    }

    suspend fun renderPage(
        document: DocumentEntity,
        pageIndex: Int,
        targetWidthPx: Int = 1080
    ): ViewerPagePreviewState {
        val password = localState.value.unlockedPasswords[document.id]
        val cacheKey = "${document.id}_${document.updatedAt}_${pageIndex}_${targetWidthPx}_${password.orEmpty().hashCode()}"
        bitmapCache.get(cacheKey)?.let { cached ->
            return ViewerPagePreviewState.Ready(cached, document.pageCount.coerceAtLeast(1))
        }
        return when (val result = pdfEngine.renderPageBitmap(File(document.filePath), pageIndex, targetWidthPx, password)) {
            is PageRenderResult.Success -> {
                bitmapCache.put(cacheKey, result.bitmap)
                if (document.pageCount == 0 && result.pageCount > 0) {
                    repository.updateDocument(document.copy(pageCount = result.pageCount))
                }
                ViewerPagePreviewState.Ready(result.bitmap, result.pageCount)
            }
            PageRenderResult.Locked -> {
                if (password != null) {
                    localState.update { it.copy(unlockedPasswords = it.unlockedPasswords - document.id) }
                }
                ViewerPagePreviewState.Locked
            }
            is PageRenderResult.Error -> ViewerPagePreviewState.Error(result.message)
        }
    }

    fun verifyAndSetSessionPassword(document: DocumentEntity, password: String) {
        if (password.isEmpty()) return
        viewModelScope.launch {
            val resolvedPages = pdfEngine.verifyPdfPasswordAndPageCount(File(document.filePath), password)
            if (resolvedPages != null) {
                if (document.pageCount == 0 && resolvedPages > 0) {
                    repository.updateDocument(document.copy(pageCount = resolvedPages))
                }
                localState.update { state ->
                    state.copy(unlockedPasswords = state.unlockedPasswords + (document.id to password))
                }
            } else {
                localState.update { state ->
                    state.copy(
                        unlockedPasswords = state.unlockedPasswords - document.id,
                        errorMessage = "Incorrect PDF password."
                    )
                }
            }
        }
    }

    fun toggleMergeQueue(documentId: Long) {
        localState.update { state ->
            val current = state.mergeQueueIds
            val updated = if (documentId in current) current - documentId else current + documentId
            state.copy(mergeQueueIds = updated)
        }
    }

    fun moveMergeItem(index: Int, delta: Int) {
        localState.update { state ->
            val list = state.mergeQueueIds.toMutableList()
            val target = index + delta
            if (index in list.indices && target in list.indices) {
                val item = list.removeAt(index)
                list.add(target, item)
            }
            state.copy(mergeQueueIds = list)
        }
    }

    fun mergeQueuedDocuments(outputTitle: String) {
        val ids = localState.value.mergeQueueIds
        if (ids.size < 2) {
            localState.update { it.copy(errorMessage = "Select at least 2 PDFs to merge.") }
            return
        }
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Merging ${ids.size} documents...") }
            try {
                val docs = ids.mapNotNull { repository.getDocument(it) }
                if (docs.any { it.isEncrypted }) {
                    throw IllegalStateException("Unlock encrypted PDFs before merging.")
                }
                val merged = pdfEngine.mergePdfs(docs.map { File(it.filePath) }, outputTitle)
                val newId = repository.saveDocument(merged)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        mergeQueueIds = emptyList(),
                        activeTab = StudioTab.FILES,
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        statusBannerMessage = "Merged ${docs.size} PDFs into ${merged.title}.pdf"
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Merge failed."
                    )
                }
            }
        }
    }

    fun saveEditedPages(
        document: DocumentEntity,
        pageSpecs: List<PageEditSpec>,
        outputTitle: String,
        isExtractAction: Boolean
    ) {
        viewModelScope.launch {
            localState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = if (isExtractAction) "Extracting selected pages..." else "Saving updated pages..."
                )
            }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val result = pdfEngine.editOrExtractPages(
                    inputFile = File(document.filePath),
                    pageSpecs = pageSpecs,
                    outputTitle = outputTitle,
                    password = password
                )
                val newId = repository.saveDocument(result)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        statusBannerMessage = "Saved ${result.title}.pdf (${result.pageCount} pages)" +
                            encryptionPreservedSuffix(password)
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Page operation failed."
                    )
                }
            }
        }
    }

    fun splitDocumentInChunks(document: DocumentEntity, pagesPerChunk: Int) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Splitting document...") }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val parts = pdfEngine.splitIntoChunks(
                    inputFile = File(document.filePath),
                    pagesPerChunk = pagesPerChunk,
                    baseTitle = document.title,
                    password = password
                )
                parts.forEach { repository.saveDocument(it) }
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        activeEditor = null,
                        statusBannerMessage = "Split into ${parts.size} separate PDF files" +
                            encryptionPreservedSuffix(password)
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Split failed."
                    )
                }
            }
        }
    }

    fun saveSignatureTemplate(
        label: String,
        strokes: List<SignatureStroke>,
        colorArgb: Long,
        strokeWidthFactor: Float
    ) {
        if (strokes.isEmpty()) return
        val cleanLabel = WorkspacePathGuard.sanitizeDisplayTitle(label, fallback = "Signature", maxLen = 60)
        viewModelScope.launch {
            val entity = SignatureEntity(
                label = cleanLabel,
                strokesJson = SignatureStrokeCodec.encodeStrokes(strokes),
                colorArgb = colorArgb,
                strokeWidthFactor = strokeWidthFactor
            )
            repository.saveSignature(entity)
            localState.update { it.copy(statusBannerMessage = "Saved signature \"${entity.label}\".") }
        }
    }

    fun deleteSignatureTemplate(id: Long) {
        viewModelScope.launch {
            repository.deleteSignature(id)
        }
    }

    fun applySignatureToDocument(
        document: DocumentEntity,
        pageIndex: Int,
        strokes: List<SignatureStroke>,
        colorArgb: Int,
        strokeWidthFactor: Float,
        normCenterX: Float,
        normCenterY: Float,
        normWidth: Float,
        includeAuditStamp: Boolean,
        signerName: String,
        customAnnotation: String,
        outputTitle: String
    ) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Embedding signature into PDF...") }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val signedDoc = pdfEngine.signPdf(
                    inputFile = File(document.filePath),
                    pageIndex = pageIndex,
                    strokes = strokes,
                    colorArgb = colorArgb,
                    strokeWidthFactor = strokeWidthFactor,
                    normCenterX = normCenterX,
                    normCenterY = normCenterY,
                    normWidth = normWidth,
                    includeAuditStamp = includeAuditStamp,
                    signerName = signerName,
                    customAnnotation = customAnnotation,
                    outputTitle = outputTitle,
                    password = password
                )
                val newId = repository.saveDocument(signedDoc)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        statusBannerMessage = "Signed PDF saved with SHA-256 verification" +
                            encryptionPreservedSuffix(password)
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Signing failed."
                    )
                }
            }
        }
    }

    fun protectDocument(
        document: DocumentEntity,
        password: String,
        allowPrinting: Boolean,
        allowCopying: Boolean,
        outputTitle: String
    ) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Encrypting PDF (AES-128)...") }
            try {
                val lockedDoc = pdfEngine.protectPdfWithPassword(
                    inputFile = File(document.filePath),
                    userPassword = password,
                    allowPrinting = allowPrinting,
                    allowCopying = allowCopying,
                    outputTitle = outputTitle
                )
                val newId = repository.saveDocument(lockedDoc)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        unlockedPasswords = it.unlockedPasswords + (newId to password),
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        statusBannerMessage = "Password-protected PDF saved."
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Encryption failed."
                    )
                }
            }
        }
    }

    fun unlockAndSaveCopy(document: DocumentEntity, password: String) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Removing PDF encryption...") }
            try {
                val unlockedDoc = pdfEngine.unlockPdfWithPassword(
                    inputFile = File(document.filePath),
                    password = password,
                    outputTitle = "${document.title}_Unlocked"
                )
                val newId = repository.saveDocument(unlockedDoc)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        statusBannerMessage = "Saved unlocked PDF copy."
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = "Incorrect password or unable to decrypt."
                    )
                }
            }
        }
    }

    suspend fun inspectDocumentMetadata(document: DocumentEntity): Result<PdfMetadataInfo> {
        return try {
            val password = localState.value.unlockedPasswords[document.id]
            Result.success(proToolsEngine.inspectMetadata(File(document.filePath), password))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun searchDocumentPages(document: DocumentEntity, query: String): Result<List<PdfSearchHit>> {
        return try {
            val password = localState.value.unlockedPasswords[document.id]
            val cacheKey = "${document.id}_${document.updatedAt}_${document.hasOcrText}_${password.orEmpty().hashCode()}"
            val pageTexts = pageTextCache.get(cacheKey) ?: pdfEngine.extractPerPageText(
                inputFile = File(document.filePath),
                password = password,
                cachedOcrText = document.extractedText
            ).also { extracted ->
                pageTextCache.put(cacheKey, extracted)
            }
            Result.success(searchPageTexts(pageTexts, query))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun inspectAcroFormFields(document: DocumentEntity): Result<List<PdfFormFieldSpec>> {
        return try {
            val password = localState.value.unlockedPasswords[document.id]
            Result.success(proToolsEngine.inspectAcroFormFields(File(document.filePath), password))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun fillAcroForm(
        document: DocumentEntity,
        values: List<PdfFormFillValue>,
        flattenForm: Boolean,
        outputTitle: String
    ) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Saving filled PDF form...") }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val filledDoc = proToolsEngine.fillAcroFormAndSave(
                    inputFile = File(document.filePath),
                    values = values,
                    flattenForm = flattenForm,
                    outputTitle = outputTitle,
                    password = password
                )
                val newId = repository.saveDocument(filledDoc)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        statusBannerMessage = (
                            if (flattenForm) {
                                "Saved & flattened form PDF (${filledDoc.title}.pdf)"
                            } else {
                                "Saved editable filled PDF (${filledDoc.title}.pdf)"
                            }
                            ) + encryptionPreservedSuffix(password)
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Unable to fill PDF form."
                    )
                }
            }
        }
    }

    fun dismissPrivacyAudit() {
        localState.update { it.copy(lastPrivacyAudit = null) }
    }

    fun scrubDocumentMetadata(
        document: DocumentEntity,
        outputTitle: String,
        preserveDates: Boolean,
        stripScriptsAndLinks: Boolean = true
    ) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Scrubbing hidden PDF metadata & actions...") }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val result = proToolsEngine.scrubMetadataWithAudit(
                    inputFile = File(document.filePath),
                    outputTitle = outputTitle,
                    preserveDates = preserveDates,
                    stripScriptsAndLinks = stripScriptsAndLinks,
                    password = password
                )
                val newId = repository.saveDocument(result.document)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        lastPrivacyAudit = result.audit,
                        statusBannerMessage = if (password != null) {
                            "Scrubbed copy saved — password protection preserved."
                        } else {
                            null
                        }
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Metadata scrub failed."
                    )
                }
            }
        }
    }

    suspend fun detectPiiOnPage(document: DocumentEntity, pageIndex: Int): Result<List<PageMarkupBox>> {
        return try {
            val password = localState.value.unlockedPasswords[document.id]
            Result.success(proToolsEngine.detectPiiBoxesForPage(File(document.filePath), pageIndex, password))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun findKeywordsAllPages(
        document: DocumentEntity,
        query: String,
        kind: MarkupKind,
        highlightArgb: Long,
        caseSensitive: Boolean
    ): Result<List<PageMarkupBox>> {
        return try {
            val password = localState.value.unlockedPasswords[document.id]
            Result.success(
                proToolsEngine.findKeywordBoxesAllPages(
                    file = File(document.filePath),
                    query = query,
                    kind = kind,
                    highlightArgb = highlightArgb,
                    caseSensitive = caseSensitive,
                    password = password
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun applyDocumentMarkups(
        document: DocumentEntity,
        markups: List<PageMarkupBox>,
        outputTitle: String
    ) {
        viewModelScope.launch {
            localState.update {
                it.copy(isBusy = true, busyMessage = "Applying permanent redactions & markups...")
            }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val updated = proToolsEngine.applyMarkups(
                    inputFile = File(document.filePath),
                    markups = markups,
                    outputTitle = outputTitle,
                    password = password
                )
                val newId = repository.saveDocument(updated)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        statusBannerMessage = "Saved ${updated.title}.pdf with flattened redactions" +
                            encryptionPreservedSuffix(password)
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Markup failed."
                    )
                }
            }
        }
    }

    fun exportSearchableOcrPdf(document: DocumentEntity, outputTitle: String) {
        viewModelScope.launch {
            localState.update {
                it.copy(isBusy = true, busyMessage = "Building searchable OCR PDF layer...")
            }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val searchable = proToolsEngine.exportSearchableOcrPdf(
                    inputFile = File(document.filePath),
                    outputTitle = outputTitle,
                    password = password
                )
                val newId = repository.saveDocument(searchable)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        statusBannerMessage = "Saved searchable OCR PDF (${searchable.title}.pdf)" +
                            encryptionPreservedSuffix(password)
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Searchable PDF creation failed."
                    )
                }
            }
        }
    }

    fun applyWatermarkAndNumbers(
        document: DocumentEntity,
        config: StampConfig,
        outputTitle: String
    ) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Stamping watermarks & page numbers...") }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val stamped = proToolsEngine.applyWatermarkAndPageNumbers(
                    inputFile = File(document.filePath),
                    config = config,
                    outputTitle = outputTitle,
                    password = password
                )
                val newId = repository.saveDocument(stamped)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        statusBannerMessage = "Saved stamped PDF (${stamped.title}.pdf)" +
                            encryptionPreservedSuffix(password)
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Stamping failed."
                    )
                }
            }
        }
    }

    fun compressDocument(
        document: DocumentEntity,
        preset: CompressionPreset,
        outputTitle: String
    ) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Optimizing PDF (${preset.label})...") }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val result = proToolsEngine.compressPdf(
                    inputFile = File(document.filePath),
                    preset = preset,
                    outputTitle = outputTitle,
                    password = password
                )
                val newId = repository.saveDocument(result.document)
                val savedBytes = (result.originalBytes - result.compressedBytes).coerceAtLeast(0L)
                val pct = if (result.originalBytes > 0) ((savedBytes * 100) / result.originalBytes) else 0
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        activeEditor = ActiveEditorScreen.Viewer(newId),
                        statusBannerMessage = if (savedBytes > 0) {
                            "Compressed by $pct% (saved ${formatSize(savedBytes)}, ${result.imagesRecompressed} images optimized)" +
                                encryptionPreservedSuffix(password)
                        } else {
                            "Already compact (${formatSize(result.compressedBytes)} — vector structure preserved)" +
                                encryptionPreservedSuffix(password)
                        }
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Compression failed."
                    )
                }
            }
        }
    }

    suspend fun runOcrOnDocument(
        document: DocumentEntity,
        pageIndex: Int?,
        useDeepOcr: Boolean
    ): Result<OcrExtractionResult> {
        return try {
            val password = localState.value.unlockedPasswords[document.id]
            val res = pdfEngine.extractTextHybrid(
                inputFile = File(document.filePath),
                pageIndex = pageIndex,
                useDeepOcr = useDeepOcr,
                password = password
            )
            if (res.text.isNotBlank()) {
                val mergedText = if (pageIndex != null && document.pageCount > 1) {
                    mergeSinglePageOcrTranscript(
                        existingTranscript = document.extractedText,
                        pageIndex = pageIndex,
                        totalPages = document.pageCount,
                        pageText = res.text
                    )
                } else {
                    res.text
                }
                repository.updateDocument(
                    document.copy(
                        hasOcrText = true,
                        extractedText = mergedText,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            Result.success(res)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun runStandaloneImageOcr(uri: Uri) {
        val safeUri = filterSafeIncomingUris(listOf(uri)).firstOrNull() ?: return
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, busyMessage = "Running on-device ML Kit OCR...") }
            try {
                val text = pdfEngine.extractTextFromImageUri(safeUri)
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        standaloneOcrText = text.ifBlank { "No text detected in selected image." }
                    )
                }
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Image OCR failed."
                    )
                }
            }
        }
    }

    fun deleteDocument(document: DocumentEntity) {
        viewModelScope.launch {
            repository.deleteDocument(document)
            localState.update { state ->
                val closeIfOpen = when (val ed = state.activeEditor) {
                    is ActiveEditorScreen.Viewer -> ed.documentId == document.id
                    is ActiveEditorScreen.SplitReorder -> ed.documentId == document.id
                    is ActiveEditorScreen.SignDocument -> ed.documentId == document.id
                    is ActiveEditorScreen.OcrExtract -> ed.documentId == document.id
                    is ActiveEditorScreen.MarkupRedact -> ed.documentId == document.id
                    ActiveEditorScreen.CameraScanner, null -> false
                }
                state.copy(
                    activeEditor = if (closeIfOpen) null else state.activeEditor,
                    unlockedPasswords = state.unlockedPasswords - document.id,
                    statusBannerMessage = "Removed \"${document.title}\" from workspace."
                )
            }
        }
    }

    fun preparePdfExport(document: DocumentEntity) {
        localState.update {
            it.copy(
                pendingExportFilePath = document.filePath,
                pendingExportIsEncrypted = document.isEncrypted,
                pendingExportDeleteDocId = null
            )
        }
    }

    fun preparePdfExportAndRemove(document: DocumentEntity) {
        localState.update {
            it.copy(
                pendingExportFilePath = document.filePath,
                pendingExportIsEncrypted = document.isEncrypted,
                pendingExportDeleteDocId = document.id
            )
        }
    }

    fun prepareTextExport(text: String) {
        localState.update { it.copy(pendingExportText = text) }
    }

    fun completePdfExport(destUri: Uri?) {
        val path = localState.value.pendingExportFilePath
        val isEnc = localState.value.pendingExportIsEncrypted
        val deleteDocId = localState.value.pendingExportDeleteDocId
        val stripMetadata = uiState.value.privacySettings.stripMetadataOnExportDefault
        val stripActive = uiState.value.privacySettings.stripActiveContentOnExportDefault
        val shouldSanitizeExport = (stripMetadata || stripActive) && !isEnc
        localState.update {
            it.copy(
                pendingExportFilePath = null,
                pendingExportIsEncrypted = false,
                pendingExportDeleteDocId = null
            )
        }
        if (destUri == null || path == null) return

        viewModelScope.launch {
            var tempClean: File? = null
            try {
                val source = if (shouldSanitizeExport) {
                    proToolsEngine.createScrubbedExportTempCopy(
                        inputFile = File(path),
                        stripMetadata = stripMetadata,
                        stripScriptsAndLinks = stripActive
                    ).also { tempClean = it }
                } else {
                    File(path)
                }
                pdfEngine.exportFileToUri(source, destUri)

                var removedWorkingCopy = false
                if (deleteDocId != null) {
                    val doc = repository.getDocument(deleteDocId)
                    if (doc != null) {
                        repository.deleteDocument(doc)
                        removedWorkingCopy = true
                    }
                }

                localState.update { state ->
                    val closeIfDeleted = if (removedWorkingCopy && deleteDocId != null) {
                        when (val ed = state.activeEditor) {
                            is ActiveEditorScreen.Viewer -> ed.documentId == deleteDocId
                            is ActiveEditorScreen.SplitReorder -> ed.documentId == deleteDocId
                            is ActiveEditorScreen.SignDocument -> ed.documentId == deleteDocId
                            is ActiveEditorScreen.OcrExtract -> ed.documentId == deleteDocId
                            is ActiveEditorScreen.MarkupRedact -> ed.documentId == deleteDocId
                            ActiveEditorScreen.CameraScanner, null -> false
                        }
                    } else false

                    state.copy(
                        activeEditor = if (closeIfDeleted) null else state.activeEditor,
                        unlockedPasswords = if (removedWorkingCopy && deleteDocId != null) {
                            state.unlockedPasswords - deleteDocId
                        } else {
                            state.unlockedPasswords
                        },
                        statusBannerMessage = when {
                            removedWorkingCopy -> "Exported clean PDF and removed local working copy."
                            shouldSanitizeExport && stripActive -> "Exported sanitized PDF (metadata & scripts stripped, forms flattened)."
                            shouldSanitizeExport -> "Exported clean PDF (identifying metadata stripped)."
                            else -> "PDF saved to selected folder."
                        }
                    )
                }
            } catch (e: Exception) {
                localState.update { it.copy(errorMessage = e.message ?: "Export failed.") }
            } finally {
                withContext(Dispatchers.IO) { runCatching { tempClean?.delete() } }
            }
        }
    }

    fun completeTextExport(destUri: Uri?) {
        val text = localState.value.pendingExportText
        localState.update { it.copy(pendingExportText = null) }
        if (destUri == null || text == null) return
        viewModelScope.launch {
            try {
                pdfEngine.exportTextToUri(text, destUri)
                localState.update { it.copy(statusBannerMessage = "Exported file successfully.") }
            } catch (e: Exception) {
                localState.update { it.copy(errorMessage = e.message ?: "Export failed.") }
            }
        }
    }

    fun prepareImageExport(
        document: DocumentEntity,
        pageIndices: List<Int>,
        format: ExportImageFormat,
        widthPx: Int,
        onReadyToLaunchPicker: (suggestedFileName: String, isZip: Boolean, format: ExportImageFormat) -> Unit
    ) {
        viewModelScope.launch {
            localState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = if (pageIndices.size > 1) {
                        "Rendering ${pageIndices.size} clean ${format.name} pages..."
                    } else {
                        "Rendering clean ${format.name} image..."
                    }
                )
            }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val isZip = pageIndices.size > 1
                val file = if (isZip) {
                    proToolsEngine.renderPdfPagesToImageZip(
                        inputFile = File(document.filePath),
                        pageIndices = pageIndices,
                        format = format,
                        widthPx = widthPx,
                        baseName = document.title,
                        password = password,
                        forShare = false
                    )
                } else {
                    proToolsEngine.renderSinglePdfPageToImageFile(
                        inputFile = File(document.filePath),
                        pageIndex = pageIndices.first(),
                        format = format,
                        widthPx = widthPx,
                        baseName = document.title,
                        password = password,
                        forShare = false
                    )
                }
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        pendingBinaryExportFilePath = file.absolutePath
                    )
                }
                val suggestedName = if (isZip) {
                    "${document.title}_pages.zip"
                } else {
                    "${document.title}_p${pageIndices.first() + 1}.${format.extension}"
                }
                onReadyToLaunchPicker(suggestedName, isZip, format)
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Image rendering failed."
                    )
                }
            }
        }
    }

    fun abandonPendingExports() {
        val binaryPath = localState.value.pendingBinaryExportFilePath
        clearSystemFlowActive()
        localState.update {
            it.copy(
                pendingExportFilePath = null,
                pendingExportIsEncrypted = false,
                pendingExportDeleteDocId = null,
                pendingExportText = null,
                pendingBinaryExportFilePath = null
            )
        }
        if (binaryPath != null) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { File(binaryPath).delete() }
            }
        }
    }

    fun completeBinaryExport(destUri: Uri?) {
        val path = localState.value.pendingBinaryExportFilePath
        localState.update { it.copy(pendingBinaryExportFilePath = null) }
        if (path == null) return
        val sourceFile = File(path)
        if (destUri == null) {
            viewModelScope.launch(Dispatchers.IO) { runCatching { sourceFile.delete() } }
            return
        }
        viewModelScope.launch {
            try {
                pdfEngine.exportFileToUri(sourceFile, destUri)
                localState.update { it.copy(statusBannerMessage = "Saved clean EXIF-free image export.") }
            } catch (e: Exception) {
                localState.update { it.copy(errorMessage = e.message ?: "Image export failed.") }
            } finally {
                withContext(Dispatchers.IO) { runCatching { sourceFile.delete() } }
            }
        }
    }

    fun sharePdfAsImages(
        document: DocumentEntity,
        pageIndices: List<Int>,
        format: ExportImageFormat,
        widthPx: Int,
        onIntentReady: (Intent) -> Unit
    ) {
        viewModelScope.launch {
            localState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "Preparing clean ${format.name} for sharing..."
                )
            }
            try {
                val password = localState.value.unlockedPasswords[document.id]
                val isZip = pageIndices.size > 1
                val shareFile = if (isZip) {
                    proToolsEngine.renderPdfPagesToImageZip(
                        inputFile = File(document.filePath),
                        pageIndices = pageIndices,
                        format = format,
                        widthPx = widthPx,
                        baseName = document.title,
                        password = password,
                        forShare = true
                    )
                } else {
                    proToolsEngine.renderSinglePdfPageToImageFile(
                        inputFile = File(document.filePath),
                        pageIndex = pageIndices.first(),
                        format = format,
                        widthPx = widthPx,
                        baseName = document.title,
                        password = password,
                        forShare = true
                    )
                }
                val uri = FileProvider.getUriForFile(
                    getApplication(),
                    "${getApplication<Application>().packageName}.fileprovider",
                    shareFile
                )
                val mime = if (isZip) "application/zip" else format.mimeType
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, shareFile.name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                localState.update { it.copy(isBusy = false, busyMessage = "") }
                onIntentReady(intent)
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: "Unable to share images."
                    )
                }
            }
        }
    }

    fun prepareAndSharePdf(document: DocumentEntity, onIntentReady: (Intent) -> Unit) {
        viewModelScope.launch {
            val stripMetadata = uiState.value.privacySettings.stripMetadataOnExportDefault
            val stripActive = uiState.value.privacySettings.stripActiveContentOnExportDefault
            val shouldSanitizeShare = (stripMetadata || stripActive) && !document.isEncrypted
            try {
                val shareIntent = withContext(Dispatchers.IO) {
                    val sourceFile = File(document.filePath)
                    if (!sourceFile.exists()) {
                        throw IllegalStateException("Document file not found on device.")
                    }
                    if (shouldSanitizeShare) {
                        val exportsDir = File(getApplication<Application>().cacheDir, "exports").apply { mkdirs() }
                        pruneOldTempFiles(exportsDir)
                        val cleanName = WorkspacePathGuard.sanitizeFileName(document.title, fallback = "CleanDraft_Doc")
                        val shareFile = File(exportsDir, "${cleanName}_clean_${WorkspacePathGuard.nextUniqueSuffix()}.pdf")
                        var temp: File? = null
                        try {
                            temp = proToolsEngine.createScrubbedExportTempCopy(
                                inputFile = sourceFile,
                                stripMetadata = stripMetadata,
                                stripScriptsAndLinks = stripActive
                            )
                            temp.copyTo(shareFile, overwrite = true)
                        } catch (t: Throwable) {
                            runCatching { shareFile.delete() }
                            throw t
                        } finally {
                            temp?.delete()
                        }
                        val uri = FileProvider.getUriForFile(
                            getApplication(),
                            "${getApplication<Application>().packageName}.fileprovider",
                            shareFile
                        )
                        Intent(Intent.ACTION_SEND).apply {
                            type = "application/pdf"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, "${document.title}.pdf")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    } else {
                        pdfEngine.buildSharePdfIntent(sourceFile, document.title)
                    }
                }
                onIntentReady(shareIntent)
            } catch (e: Exception) {
                localState.update { it.copy(errorMessage = e.message ?: "Unable to share PDF.") }
            }
        }
    }

    fun buildPortableWorkspaceManifestJson(onReady: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val docs = repository.getAllDocumentsSnapshot()
                val sigs = repository.getAllSignaturesSnapshot()
                val formattedJson = withContext(Dispatchers.Default) {
                    val root = JSONObject().apply {
                        put("schemaVersion", 1)
                        put("exportedAt", System.currentTimeMillis())
                        put("documents", JSONArray().apply {
                            docs.forEach { d ->
                                put(JSONObject().apply {
                                    put("title", d.title)
                                    put("pageCount", d.pageCount)
                                    put("fileSizeBytes", d.fileSizeBytes)
                                    put("sha256", d.sha256)
                                    put("status", d.status)
                                    put("isEncrypted", d.isEncrypted)
                                    put("isSigned", d.isSigned)
                                    if (d.isEncrypted) {
                                        put("extractedText", "")
                                        put("ocrTextOmittedForEncryptedDoc", d.hasOcrText)
                                    } else {
                                        put("extractedText", d.extractedText)
                                    }
                                    put("updatedAt", d.updatedAt)
                                })
                            }
                        })
                        put("signatures", JSONArray().apply {
                            sigs.forEach { s ->
                                put(JSONObject().apply {
                                    put("label", s.label)
                                    put("colorArgb", s.colorArgb)
                                    put("strokeWidthFactor", s.strokeWidthFactor.toDouble())
                                    put("strokes", JSONArray(s.strokesJson))
                                })
                            }
                        })
                    }
                    root.toString(2)
                }
                onReady(formattedJson)
            } catch (e: Exception) {
                localState.update { it.copy(errorMessage = e.message ?: "Unable to export workspace JSON.") }
            }
        }
    }

    fun clearBitmapCache() {
        bitmapCache.evictAll()
        pageTextCache.evictAll()
        viewModelScope.launch(Dispatchers.IO) {
            val cache = getApplication<Application>().cacheDir
            File(cache, "pdf_tmp").deleteRecursively()
            File(cache, "exports").deleteRecursively()
            File(cache, "cam_scans").deleteRecursively()
            localState.update { it.copy(statusBannerMessage = "Cleared preview render & export caches.") }
        }
    }

    private fun encryptionPreservedSuffix(password: String?): String =
        if (password != null) " — password protection preserved." else ""

    private fun filterSafeIncomingUris(uris: List<Uri>): List<Uri> {
        if (uris.isEmpty()) return emptyList()
        val safe = uris.filter { WorkspacePathGuard.isSafeIncomingUri(it, getApplication()) }
        if (safe.size < uris.size) {
            localState.update { it.copy(errorMessage = "Blocked unsafe file URI.") }
        }
        return safe
    }

    private fun cleanupCameraScanFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val camDir = File(getApplication<Application>().cacheDir, "cam_scans")
        viewModelScope.launch(Dispatchers.IO) {
            uris.forEach { uri ->
                if (uri.scheme == "file") {
                    val p = uri.path ?: return@forEach
                    val file = File(p)
                    if (WorkspacePathGuard.isPathWithinDirectory(file, camDir) && file.exists()) {
                        runCatching { file.delete() }
                    }
                }
            }
        }
    }

    fun prepareAndShareOcrText(title: String, text: String, onIntentReady: (Intent) -> Unit) {
        viewModelScope.launch {
            try {
                val intent = pdfEngine.buildShareTextIntent(title, text)
                onIntentReady(intent)
            } catch (e: Exception) {
                localState.update { it.copy(errorMessage = e.message ?: "Unable to share extracted text.") }
            }
        }
    }

    private fun pruneOldTempFiles(dir: File, maxAgeMs: Long = 12L * 60 * 60 * 1000) {
        if (!dir.exists()) return
        val cutoff = System.currentTimeMillis() - maxAgeMs
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }
}
