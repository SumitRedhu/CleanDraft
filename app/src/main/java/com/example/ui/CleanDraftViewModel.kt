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
import com.example.data.local.SecureFileWiper
import com.example.data.local.SignatureEntity
import com.example.data.local.VaultCipherException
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
import kotlinx.coroutines.CancellationException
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
import java.io.File

class CleanDraftViewModel(application: Application) : AndroidViewModel(application) {

    private class BusyOutcome(
        val afterUpdate: () -> Unit = {},
        val transform: (CleanDraftUiState) -> CleanDraftUiState = { it }
    )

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
            SecureFileWiper.wipeDirectoryContents(File(cache, "pdf_tmp"))
            SecureFileWiper.sweepStaleFiles(File(cache, "exports"), maxAgeMs = 15L * 60L * 1000L)
            SecureFileWiper.sweepStaleFiles(File(cache, "cam_scans"), maxAgeMs = 15L * 60L * 1000L)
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

    private fun launchBusy(
        busyMessage: String,
        defaultErrorMessage: String,
        onStart: (CleanDraftUiState) -> CleanDraftUiState = { it },
        onFinally: suspend () -> Unit = {},
        block: suspend () -> BusyOutcome
    ) {
        viewModelScope.launch {
            localState.update { onStart(it).copy(isBusy = true, busyMessage = busyMessage) }
            try {
                val outcome = block()
                localState.update { current ->
                    outcome.transform(current.copy(isBusy = false, busyMessage = ""))
                }
                outcome.afterUpdate()
            } catch (ce: CancellationException) {
                localState.update { it.copy(isBusy = false, busyMessage = "") }
                throw ce
            } catch (e: Exception) {
                localState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = "",
                        errorMessage = e.message ?: defaultErrorMessage
                    )
                }
            } finally {
                onFinally()
            }
        }
    }

    private suspend fun saveDocumentFailSafeTranscript(doc: DocumentEntity): Pair<Long, Boolean> {
        return try {
            repository.saveDocument(doc) to true
        } catch (_: VaultCipherException) {
            val id = repository.saveDocument(doc.copy(hasOcrText = false, extractedText = ""))
            id to false
        }
    }

    private fun lockAppState(
        state: CleanDraftUiState,
        encryptedDocIds: Set<Long>
    ): CleanDraftUiState {
        val protectedDocIds = encryptedDocIds + state.unlockedPasswords.keys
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

    private fun currentEncryptedDocIds(): Set<Long> =
        uiState.value.documents.filter { it.isEncrypted }.mapTo(mutableSetOf()) { it.id }

    private fun purgeSensitiveSessionCaches() {
        bitmapCache.evictAll()
        pageTextCache.evictAll()
        ClipboardPrivacyHelper.clearSensitiveClipIfStillOurs(getApplication())
        viewModelScope.launch(Dispatchers.IO) {
            val cache = getApplication<Application>().cacheDir
            SecureFileWiper.wipeDirectoryContents(File(cache, "pdf_tmp"))
            SecureFileWiper.wipeDirectoryContents(File(cache, "exports"))
        }
    }

    fun setAppUnlocked(unlocked: Boolean) {
        if (unlocked) {
            systemFlowLockPolicy.clearSystemFlowActive()
            localState.update { it.copy(isAppUnlocked = true) }
        } else {
            purgeSensitiveSessionCaches()
            val encryptedIds = currentEncryptedDocIds()
            localState.update { lockAppState(it, encryptedIds) }
        }
    }

    fun markSystemFlowActive() = systemFlowLockPolicy.markSystemFlowActive()

    fun clearSystemFlowActive() = systemFlowLockPolicy.clearSystemFlowActive()

    fun onActivityPaused() = systemFlowLockPolicy.onActivityPaused()

    fun onActivityResumed() = systemFlowLockPolicy.onActivityResumed()

    fun onAppBackgrounded() {
        val shouldLock = systemFlowLockPolicy.onAppBackgrounded(
            biometricLockEnabled = uiState.value.privacySettings.biometricLockEnabled
        )
        if (shouldLock) {
            purgeSensitiveSessionCaches()
            val encryptedIds = currentEncryptedDocIds()
            localState.update { lockAppState(it, encryptedIds) }
        }
    }

    fun onAppForegrounded() {
        val shouldLock = systemFlowLockPolicy.onAppForegrounded(
            biometricLockEnabled = uiState.value.privacySettings.biometricLockEnabled
        )
        if (shouldLock) {
            purgeSensitiveSessionCaches()
            val encryptedIds = currentEncryptedDocIds()
            localState.update { lockAppState(it, encryptedIds) }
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

    fun setParanoidRasterExportDefault(enabled: Boolean) {
        viewModelScope.launch {
            privacyPrefs.setParanoidRasterExportDefault(enabled)
            localState.update {
                it.copy(
                    statusBannerMessage = if (enabled) {
                        "Paranoid raster export enabled — unlocked PDFs will flatten to static page images on export/share (preserving AES-256 encryption)."
                    } else {
                        "Paranoid raster export disabled."
                    }
                )
            }
        }
    }

    fun panicWipeWorkspace(clearForegroundClipboard: Boolean = true) {
        // Phase 1 (immediate, main thread): clear in-memory session passwords,
        // active editor state, caches, and pending exports before wiping disk/DB.
        localState.update(::clearTransientStateOnPanicWipe)
        purgeSensitiveSessionCaches()
        if (clearForegroundClipboard) {
            ClipboardPrivacyHelper.clearClipboardOnPanicWipe(getApplication())
        }

        launchBusy(
            busyMessage = "Wiping workspace files, caches, and SQLite pages...",
            defaultErrorMessage = "Panic wipe encountered an error."
        ) {
            withContext(Dispatchers.IO) {
                val app = getApplication<Application>()
                repository.wipeAllWorkspaceFilesAndRecords {
                    database.purgeAndCompactAllTables()
                }
                val cache = app.cacheDir
                SecureFileWiper.wipeDirectoryContents(File(cache, "pdf_tmp"))
                SecureFileWiper.wipeDirectoryContents(File(cache, "exports"))
                SecureFileWiper.wipeDirectoryContents(File(cache, "cam_scans"))
                VaultTranscriptCipher.destroyAndroidKeyStoreKey()
            }
            BusyOutcome {
                clearTransientStateOnPanicWipe(it).copy(
                    statusBannerMessage = "Panic wipe complete: all workspace PDFs, signatures, caches, and SQLite pages wiped."
                )
            }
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
        launchBusy(
            busyMessage = "Scrubbing metadata from ${selected.size} PDF(s)...",
            defaultErrorMessage = "Batch sanitize failed."
        ) {
            var scrubbedCount = 0
            var skippedLocked = 0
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
            BusyOutcome { state ->
                state.copy(
                    selectedDocumentIds = emptySet(),
                    statusBannerMessage = "Sanitized $scrubbedCount PDF(s)$suffix."
                )
            }
        }
    }

    fun batchCompressSelected(preset: CompressionPreset = CompressionPreset.BALANCED) {
        val selected = localState.value.selectedDocumentIds
        if (selected.isEmpty()) return
        launchBusy(
            busyMessage = "Compressing ${selected.size} PDF(s)...",
            defaultErrorMessage = "Batch compress failed."
        ) {
            var count = 0
            var totalSaved = 0L
            var skippedLocked = 0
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
            BusyOutcome { state ->
                state.copy(
                    selectedDocumentIds = emptySet(),
                    statusBannerMessage = "Compressed $count PDF(s) • saved ${formatSize(totalSaved)}$suffix."
                )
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
        launchBusy(
            busyMessage = "Importing ${safeUris.size} PDF(s)...",
            defaultErrorMessage = "Failed to import PDF."
        ) {
            val importedIds = safeUris.map { uri ->
                val entity = pdfEngine.importPdfFromUri(uri)
                repository.saveDocument(entity)
            }
            BusyOutcome { state ->
                state.copy(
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
        launchBusy(
            busyMessage = "Converting ${uris.size} image(s) (${filterMode.label}, EXIF stripped)...",
            defaultErrorMessage = "Image-to-PDF conversion failed.",
            onStart = { it.copy(pendingScanImageUris = emptyList()) },
            onFinally = { cleanupCameraScanFiles(uris) }
        ) {
            val doc = pdfEngine.createPdfFromImages(uris, title, filterMode)
            val id = repository.saveDocument(doc)
            BusyOutcome { state ->
                state.copy(
                    statusBannerMessage = "Created ${doc.title}.pdf (${doc.pageCount} pages, EXIF removed).",
                    activeEditor = ActiveEditorScreen.Viewer(id)
                )
            }
        }
    }

    fun inspectPhotosForScrub(uris: List<Uri>) {
        if (uris.isEmpty()) return
        launchBusy(
            busyMessage = "Inspecting photo EXIF/GPS headers...",
            defaultErrorMessage = "Unable to inspect photos."
        ) {
            val inspections = privacyToolsEngine.inspectPhotosForExif(uris)
            if (inspections.isEmpty()) {
                throw IllegalStateException("No readable photos found.")
            }
            BusyOutcome { state -> state.copy(photoScrubInspections = inspections) }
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
        launchBusy(
            busyMessage = "Scrubbing EXIF/GPS & re-encoding ${uris.size} photo(s)...",
            defaultErrorMessage = "Photo scrub failed."
        ) {
            val file = privacyToolsEngine.scrubPhotosToCleanOutput(uris, format, forShare = false)
            val isZip = uris.size > 1
            val suggestedName = if (isZip) {
                "CleanDraft_Photos_Clean.zip"
            } else {
                val base = inspections.first().displayName.substringBeforeLast('.').ifBlank { "Clean_Photo" }
                "${base}_clean.${format.extension}"
            }
            BusyOutcome(
                transform = { state ->
                    state.copy(
                        photoScrubInspections = emptyList(),
                        pendingBinaryExportFilePath = file.absolutePath
                    )
                },
                afterUpdate = { onReady(suggestedName, isZip, format) }
            )
        }
    }

    fun shareCleanPhotos(
        format: ExportImageFormat,
        onIntentReady: (Intent) -> Unit
    ) {
        val inspections = localState.value.photoScrubInspections
        if (inspections.isEmpty()) return
        val uris = inspections.map { Uri.parse(it.uriString) }
        launchBusy(
            busyMessage = "Preparing EXIF-free photo(s) to share...",
            defaultErrorMessage = "Unable to share clean photos."
        ) {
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
            BusyOutcome(
                transform = { it.copy(photoScrubInspections = emptyList()) },
                afterUpdate = { onIntentReady(intent) }
            )
        }
    }

    fun verifyLocalFileSha256(uri: Uri) {
        val safeUri = filterSafeIncomingUris(listOf(uri)).firstOrNull() ?: return
        launchBusy(
            busyMessage = "Computing local SHA-256 checksum...",
            defaultErrorMessage = "Checksum calculation failed."
        ) {
            val result = privacyToolsEngine.computeFileSha256(safeUri)
            BusyOutcome { it.copy(sha256FileCheck = result) }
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
        launchBusy(
            busyMessage = "Reading Markdown / text file...",
            defaultErrorMessage = "Unable to read text file."
        ) {
            val imported = markdownPdfEngine.readTextFromUri(safeUri)
            BusyOutcome {
                it.copy(
                    showMarkdownDialog = true,
                    markdownDraftTitle = imported.title,
                    markdownDraftContent = imported.content
                )
            }
        }
    }

    fun createPdfFromMarkdown(
        title: String,
        content: String,
        options: MarkdownPdfOptions
    ) {
        launchBusy(
            busyMessage = "Typesetting clean PDF...",
            defaultErrorMessage = "Markdown to PDF conversion failed."
        ) {
            val doc = markdownPdfEngine.createPdfFromMarkdown(content, title, options)
            val id = repository.saveDocument(doc)
            BusyOutcome {
                it.copy(
                    showMarkdownDialog = false,
                    markdownDraftTitle = "",
                    markdownDraftContent = "",
                    statusBannerMessage = "Created ${doc.title}.pdf (${doc.pageCount} pages, metadata-free).",
                    activeEditor = ActiveEditorScreen.Viewer(id)
                )
            }
        }
    }

    fun createSampleAgreement() {
        launchBusy(
            busyMessage = "Generating sample agreement PDF...",
            defaultErrorMessage = "Unable to create sample PDF."
        ) {
            val doc = pdfEngine.createSampleAgreementPdf()
            val id = repository.saveDocument(doc)
            BusyOutcome {
                it.copy(
                    statusBannerMessage = "Created sample 3-page agreement.",
                    activeEditor = ActiveEditorScreen.Viewer(id)
                )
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
        launchBusy(
            busyMessage = "Merging ${ids.size} documents...",
            defaultErrorMessage = "Merge failed."
        ) {
            val docs = ids.mapNotNull { repository.getDocument(it) }
            if (docs.any { it.isEncrypted }) {
                throw IllegalStateException("Unlock encrypted PDFs before merging.")
            }
            val merged = pdfEngine.mergePdfs(docs.map { File(it.filePath) }, outputTitle)
            val newId = repository.saveDocument(merged)
            BusyOutcome {
                it.copy(
                    mergeQueueIds = emptyList(),
                    activeTab = StudioTab.FILES,
                    activeEditor = ActiveEditorScreen.Viewer(newId),
                    statusBannerMessage = "Merged ${docs.size} PDFs into ${merged.title}.pdf"
                )
            }
        }
    }

    fun saveEditedPages(
        document: DocumentEntity,
        pageSpecs: List<PageEditSpec>,
        outputTitle: String,
        isExtractAction: Boolean
    ) {
        launchBusy(
            busyMessage = if (isExtractAction) "Extracting selected pages..." else "Saving updated pages...",
            defaultErrorMessage = "Page operation failed."
        ) {
            val password = localState.value.unlockedPasswords[document.id]
            val result = pdfEngine.editOrExtractPages(
                inputFile = File(document.filePath),
                pageSpecs = pageSpecs,
                outputTitle = outputTitle,
                password = password
            )
            val newId = repository.saveDocument(result)
            BusyOutcome {
                it.copy(
                    activeEditor = ActiveEditorScreen.Viewer(newId),
                    statusBannerMessage = "Saved ${result.title}.pdf (${result.pageCount} pages)" +
                        encryptionPreservedSuffix(password)
                )
            }
        }
    }

    fun splitDocumentInChunks(document: DocumentEntity, pagesPerChunk: Int) {
        launchBusy(
            busyMessage = "Splitting document...",
            defaultErrorMessage = "Split failed."
        ) {
            val password = localState.value.unlockedPasswords[document.id]
            val parts = pdfEngine.splitIntoChunks(
                inputFile = File(document.filePath),
                pagesPerChunk = pagesPerChunk,
                baseTitle = document.title,
                password = password
            )
            parts.forEach { repository.saveDocument(it) }
            BusyOutcome {
                it.copy(
                    activeEditor = null,
                    statusBannerMessage = "Split into ${parts.size} separate PDF files" +
                        encryptionPreservedSuffix(password)
                )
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
        launchBusy(
            busyMessage = "Embedding signature into PDF...",
            defaultErrorMessage = "Signing failed."
        ) {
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
            BusyOutcome {
                it.copy(
                    activeEditor = ActiveEditorScreen.Viewer(newId),
                    statusBannerMessage = "Signed PDF saved with SHA-256 verification" +
                        encryptionPreservedSuffix(password)
                )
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
        launchBusy(
            busyMessage = "Encrypting PDF (AES-256)...",
            defaultErrorMessage = "Encryption failed."
        ) {
            val lockedDoc = pdfEngine.protectPdfWithPassword(
                inputFile = File(document.filePath),
                userPassword = password,
                allowPrinting = allowPrinting,
                allowCopying = allowCopying,
                outputTitle = outputTitle
            )
            val newId = repository.saveDocument(lockedDoc)
            BusyOutcome {
                it.copy(
                    unlockedPasswords = it.unlockedPasswords + (newId to password),
                    activeEditor = ActiveEditorScreen.Viewer(newId),
                    statusBannerMessage = "AES-256 password-protected PDF saved."
                )
            }
        }
    }

    fun unlockAndSaveCopy(document: DocumentEntity, password: String) {
        launchBusy(
            busyMessage = "Removing PDF encryption...",
            defaultErrorMessage = "Incorrect password or unable to decrypt."
        ) {
            val unlockedDoc = pdfEngine.unlockPdfWithPassword(
                inputFile = File(document.filePath),
                password = password,
                outputTitle = "${document.title}_Unlocked"
            )
            val newId = repository.saveDocument(unlockedDoc)
            BusyOutcome {
                it.copy(
                    activeEditor = ActiveEditorScreen.Viewer(newId),
                    statusBannerMessage = "Saved unlocked PDF copy."
                )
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
        launchBusy(
            busyMessage = "Saving filled PDF form...",
            defaultErrorMessage = "Unable to fill PDF form."
        ) {
            val password = localState.value.unlockedPasswords[document.id]
            val filledDoc = proToolsEngine.fillAcroFormAndSave(
                inputFile = File(document.filePath),
                values = values,
                flattenForm = flattenForm,
                outputTitle = outputTitle,
                password = password
            )
            val newId = repository.saveDocument(filledDoc)
            BusyOutcome {
                it.copy(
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
        }
    }

    fun dismissPrivacyAudit() {
        localState.update { it.copy(lastPrivacyAudit = null) }
    }

    fun dismissRedactionVerification() {
        localState.update { it.copy(lastRedactionVerification = null) }
    }

    fun scrubDocumentMetadata(
        document: DocumentEntity,
        outputTitle: String,
        preserveDates: Boolean,
        stripScriptsAndLinks: Boolean = true
    ) {
        launchBusy(
            busyMessage = "Scrubbing hidden PDF metadata & actions...",
            defaultErrorMessage = "Metadata scrub failed."
        ) {
            val password = localState.value.unlockedPasswords[document.id]
            val result = proToolsEngine.scrubMetadataWithAudit(
                inputFile = File(document.filePath),
                outputTitle = outputTitle,
                preserveDates = preserveDates,
                stripScriptsAndLinks = stripScriptsAndLinks,
                password = password
            )
            val newId = repository.saveDocument(result.document)
            BusyOutcome {
                it.copy(
                    activeEditor = ActiveEditorScreen.Viewer(newId),
                    lastPrivacyAudit = result.audit,
                    statusBannerMessage = if (password != null) {
                        "Scrubbed copy saved — password protection preserved."
                    } else {
                        null
                    }
                )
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

    suspend fun detectPiiAllPages(document: DocumentEntity): Result<List<PageMarkupBox>> {
        return try {
            val password = localState.value.unlockedPasswords[document.id]
            Result.success(proToolsEngine.detectPiiBoxesAllPages(File(document.filePath), password))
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
        val hasRedactions = markups.any { it.kind == MarkupKind.BLACKOUT }
        launchBusy(
            busyMessage = if (hasRedactions) {
                "Burning permanent redactions & verifying output..."
            } else {
                "Applying highlights to PDF..."
            },
            defaultErrorMessage = "Markup failed."
        ) {
            val password = localState.value.unlockedPasswords[document.id]
            val result = proToolsEngine.applyMarkupsWithVerification(
                inputFile = File(document.filePath),
                markups = markups,
                outputTitle = outputTitle,
                password = password
            )
            val newId = repository.saveDocument(result.document)
            BusyOutcome {
                it.copy(
                    activeEditor = ActiveEditorScreen.Viewer(newId),
                    lastRedactionVerification = if (hasRedactions) result.verification else null,
                    statusBannerMessage = when {
                        hasRedactions && password != null ->
                            "Saved ${result.document.title}.pdf — AES-256 protection preserved."
                        !hasRedactions ->
                            "Saved ${result.document.title}.pdf with highlights" + encryptionPreservedSuffix(password)
                        else -> null
                    }
                )
            }
        }
    }

    fun exportSearchableOcrPdf(document: DocumentEntity, outputTitle: String) {
        launchBusy(
            busyMessage = "Building searchable OCR PDF layer...",
            defaultErrorMessage = "Searchable PDF creation failed."
        ) {
            val password = localState.value.unlockedPasswords[document.id]
            val ocrResult = proToolsEngine.exportSearchableOcrPdf(
                inputFile = File(document.filePath),
                outputTitle = outputTitle,
                password = password
            )
            val (newId, transcriptPersisted) = saveDocumentFailSafeTranscript(ocrResult.document)
            val baseBanner = when {
                ocrResult.ocrPagesCount == 0 ->
                    "All ${ocrResult.preservedVectorPagesCount} page(s) already have searchable text — kept original vector quality."
                ocrResult.preservedVectorPagesCount > 0 ->
                    "Added OCR layer to ${ocrResult.ocrPagesCount} scanned page(s); kept ${ocrResult.preservedVectorPagesCount} text page(s) vector."
                else ->
                    "Saved searchable OCR PDF (${ocrResult.document.title}.pdf)."
            }
            val keyWarning = if (!transcriptPersisted && ocrResult.document.hasOcrText) {
                " Note: Android Keystore unavailable, so OCR transcript wasn't cached in SQLite."
            } else {
                ""
            }
            BusyOutcome {
                it.copy(
                    activeEditor = ActiveEditorScreen.Viewer(newId),
                    statusBannerMessage = baseBanner + encryptionPreservedSuffix(password) + keyWarning
                )
            }
        }
    }

    fun applyWatermarkAndNumbers(
        document: DocumentEntity,
        config: StampConfig,
        outputTitle: String
    ) {
        launchBusy(
            busyMessage = "Stamping watermarks & page numbers...",
            defaultErrorMessage = "Stamping failed."
        ) {
            val password = localState.value.unlockedPasswords[document.id]
            val stamped = proToolsEngine.applyWatermarkAndPageNumbers(
                inputFile = File(document.filePath),
                config = config,
                outputTitle = outputTitle,
                password = password
            )
            val newId = repository.saveDocument(stamped)
            BusyOutcome {
                it.copy(
                    activeEditor = ActiveEditorScreen.Viewer(newId),
                    statusBannerMessage = "Saved stamped PDF (${stamped.title}.pdf)" +
                        encryptionPreservedSuffix(password)
                )
            }
        }
    }

    fun compressDocument(
        document: DocumentEntity,
        preset: CompressionPreset,
        outputTitle: String
    ) {
        launchBusy(
            busyMessage = "Optimizing PDF (${preset.label})...",
            defaultErrorMessage = "Compression failed."
        ) {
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
            BusyOutcome {
                it.copy(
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
                try {
                    repository.updateDocument(
                        document.copy(
                            hasOcrText = true,
                            extractedText = mergedText,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                } catch (_: VaultCipherException) {
                    localState.update {
                        it.copy(
                            errorMessage = "OCR succeeded in memory, but Android Keystore could not encrypt the transcript—omitted from disk."
                        )
                    }
                }
            }
            Result.success(res)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun runStandaloneImageOcr(uri: Uri) {
        val safeUri = filterSafeIncomingUris(listOf(uri)).firstOrNull() ?: return
        launchBusy(
            busyMessage = "Running on-device ML Kit OCR...",
            defaultErrorMessage = "Image OCR failed."
        ) {
            val text = pdfEngine.extractTextFromImageUri(safeUri)
            BusyOutcome {
                it.copy(standaloneOcrText = text.ifBlank { "No text detected in selected image." })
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
                    statusBannerMessage = "Wiped & removed \"${document.title}\" from workspace."
                )
            }
        }
    }

    fun preparePdfExport(document: DocumentEntity): Boolean =
        preparePdfExportInternal(document = document, deleteAfterExport = false)

    fun preparePdfExportAndRemove(document: DocumentEntity): Boolean =
        preparePdfExportInternal(document = document, deleteAfterExport = true)

    private fun preparePdfExportInternal(document: DocumentEntity, deleteAfterExport: Boolean): Boolean {
        val settings = uiState.value.privacySettings
        val plan = resolvePdfExportPlan(
            isEncrypted = document.isEncrypted,
            sessionPassword = localState.value.unlockedPasswords[document.id],
            stripMetadata = settings.stripMetadataOnExportDefault,
            stripActive = settings.stripActiveContentOnExportDefault,
            paranoidRaster = settings.paranoidRasterExportDefault,
            actionVerb = "exporting"
        )
        if (plan.action == PdfExportAction.BLOCK_LOCKED) {
            localState.update { it.copy(errorMessage = plan.blockReason) }
            return false
        }
        localState.update {
            it.copy(
                pendingExportDocId = document.id,
                pendingExportFilePath = document.filePath,
                pendingExportIsEncrypted = document.isEncrypted,
                pendingExportDeleteDocId = if (deleteAfterExport) document.id else null
            )
        }
        return true
    }

    fun prepareTextExport(text: String) {
        localState.update { it.copy(pendingExportText = text) }
    }

    fun completePdfExport(destUri: Uri?) {
        val docId = localState.value.pendingExportDocId
        val path = localState.value.pendingExportFilePath
        val isEnc = localState.value.pendingExportIsEncrypted
        val deleteDocId = localState.value.pendingExportDeleteDocId
        val sessionPassword = docId?.let { localState.value.unlockedPasswords[it] }
        val settings = uiState.value.privacySettings
        val stripMetadata = settings.stripMetadataOnExportDefault
        val stripActive = settings.stripActiveContentOnExportDefault
        val paranoidRaster = settings.paranoidRasterExportDefault
        localState.update {
            it.copy(
                pendingExportDocId = null,
                pendingExportFilePath = null,
                pendingExportIsEncrypted = false,
                pendingExportDeleteDocId = null
            )
        }
        if (destUri == null || path == null) return

        val plan = resolvePdfExportPlan(
            isEncrypted = isEnc,
            sessionPassword = sessionPassword,
            stripMetadata = stripMetadata,
            stripActive = stripActive,
            paranoidRaster = paranoidRaster,
            actionVerb = "exporting",
            relockedMidFlow = true
        )
        if (plan.action == PdfExportAction.BLOCK_LOCKED) {
            localState.update { it.copy(errorMessage = plan.blockReason) }
            return
        }

        viewModelScope.launch {
            var tempClean: File? = null
            try {
                val source = when (plan.action) {
                    PdfExportAction.PARANOID_RASTER -> proToolsEngine.createRasterizedExportTempCopy(
                        inputFile = File(path),
                        password = plan.password
                    ).also { tempClean = it }
                    PdfExportAction.SCRUBBED -> proToolsEngine.createScrubbedExportTempCopy(
                        inputFile = File(path),
                        stripMetadata = stripMetadata,
                        stripScriptsAndLinks = stripActive,
                        password = plan.password
                    ).also { tempClean = it }
                    PdfExportAction.RAW_PASSTHROUGH -> File(path)
                    PdfExportAction.BLOCK_LOCKED -> error("Unreachable")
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
                            removedWorkingCopy && plan.action == PdfExportAction.PARANOID_RASTER && isEnc ->
                                "Exported paranoid rasterized PDF (AES-256) and securely wiped local working copy."
                            removedWorkingCopy ->
                                "Exported clean PDF and securely wiped local working copy."
                            plan.action == PdfExportAction.PARANOID_RASTER && isEnc ->
                                "Exported paranoid rasterized PDF (all pages flattened & re-encrypted with AES-256)."
                            plan.action == PdfExportAction.PARANOID_RASTER ->
                                "Exported paranoid rasterized PDF (all pages flattened to static images)."
                            plan.action == PdfExportAction.SCRUBBED && stripActive && isEnc ->
                                "Exported sanitized AES-256 PDF (metadata & scripts stripped, forms flattened)."
                            plan.action == PdfExportAction.SCRUBBED && stripActive ->
                                "Exported sanitized PDF (metadata & scripts stripped, forms flattened)."
                            plan.action == PdfExportAction.SCRUBBED && isEnc ->
                                "Exported clean AES-256 PDF (identifying metadata stripped)."
                            plan.action == PdfExportAction.SCRUBBED ->
                                "Exported clean PDF (identifying metadata stripped)."
                            else -> "PDF saved to selected folder."
                        }
                    )
                }
            } catch (e: Exception) {
                localState.update { it.copy(errorMessage = e.message ?: "Export failed.") }
            } finally {
                withContext(Dispatchers.IO) { SecureFileWiper.secureDelete(tempClean) }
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
        launchBusy(
            busyMessage = if (pageIndices.size > 1) {
                "Rendering ${pageIndices.size} clean ${format.name} pages..."
            } else {
                "Rendering clean ${format.name} image..."
            },
            defaultErrorMessage = "Image rendering failed."
        ) {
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
            val suggestedName = if (isZip) {
                "${document.title}_pages.zip"
            } else {
                "${document.title}_p${pageIndices.first() + 1}.${format.extension}"
            }
            BusyOutcome(
                transform = { it.copy(pendingBinaryExportFilePath = file.absolutePath) },
                afterUpdate = { onReadyToLaunchPicker(suggestedName, isZip, format) }
            )
        }
    }

    fun abandonPendingExports() {
        val binaryPath = localState.value.pendingBinaryExportFilePath
        clearSystemFlowActive()
        localState.update {
            it.copy(
                pendingExportDocId = null,
                pendingExportFilePath = null,
                pendingExportIsEncrypted = false,
                pendingExportDeleteDocId = null,
                pendingExportText = null,
                pendingBinaryExportFilePath = null
            )
        }
        if (binaryPath != null) {
            viewModelScope.launch(Dispatchers.IO) {
                SecureFileWiper.secureDelete(File(binaryPath))
            }
        }
    }

    fun completeBinaryExport(destUri: Uri?) {
        val path = localState.value.pendingBinaryExportFilePath
        localState.update { it.copy(pendingBinaryExportFilePath = null) }
        if (path == null) return
        val sourceFile = File(path)
        if (destUri == null) {
            viewModelScope.launch(Dispatchers.IO) { SecureFileWiper.secureDelete(sourceFile) }
            return
        }
        viewModelScope.launch {
            try {
                pdfEngine.exportFileToUri(sourceFile, destUri)
                localState.update { it.copy(statusBannerMessage = "Saved clean EXIF-free image export.") }
            } catch (e: Exception) {
                localState.update { it.copy(errorMessage = e.message ?: "Image export failed.") }
            } finally {
                withContext(Dispatchers.IO) { SecureFileWiper.secureDelete(sourceFile) }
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
        launchBusy(
            busyMessage = "Preparing clean ${format.name} for sharing...",
            defaultErrorMessage = "Unable to share images."
        ) {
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
            BusyOutcome(afterUpdate = { onIntentReady(intent) })
        }
    }

    fun prepareAndSharePdf(document: DocumentEntity, onIntentReady: (Intent) -> Unit) {
        viewModelScope.launch {
            val settings = uiState.value.privacySettings
            val stripMetadata = settings.stripMetadataOnExportDefault
            val stripActive = settings.stripActiveContentOnExportDefault
            val paranoidRaster = settings.paranoidRasterExportDefault
            val plan = resolvePdfExportPlan(
                isEncrypted = document.isEncrypted,
                sessionPassword = localState.value.unlockedPasswords[document.id],
                stripMetadata = stripMetadata,
                stripActive = stripActive,
                paranoidRaster = paranoidRaster,
                actionVerb = "sharing"
            )
            if (plan.action == PdfExportAction.BLOCK_LOCKED) {
                localState.update { it.copy(errorMessage = plan.blockReason) }
                return@launch
            }
            try {
                val shareIntent = withContext(Dispatchers.IO) {
                    val sourceFile = File(document.filePath)
                    if (!sourceFile.exists()) {
                        throw IllegalStateException("Document file not found on device.")
                    }
                    if (plan.action == PdfExportAction.PARANOID_RASTER || plan.action == PdfExportAction.SCRUBBED) {
                        val exportsDir = File(getApplication<Application>().cacheDir, "exports").apply { mkdirs() }
                        SecureFileWiper.sweepStaleFiles(exportsDir, maxAgeMs = 12L * 60L * 60L * 1000L)
                        val cleanName = WorkspacePathGuard.sanitizeFileName(document.title, fallback = "CleanDraft_Doc")
                        val shareFile = File(exportsDir, "${cleanName}_clean_${WorkspacePathGuard.nextUniqueSuffix()}.pdf")
                        var temp: File? = null
                        try {
                            temp = if (plan.action == PdfExportAction.PARANOID_RASTER) {
                                proToolsEngine.createRasterizedExportTempCopy(
                                    inputFile = sourceFile,
                                    password = plan.password
                                )
                            } else {
                                proToolsEngine.createScrubbedExportTempCopy(
                                    inputFile = sourceFile,
                                    stripMetadata = stripMetadata,
                                    stripScriptsAndLinks = stripActive,
                                    password = plan.password
                                )
                            }
                            temp.copyTo(shareFile, overwrite = true)
                        } catch (t: Throwable) {
                            SecureFileWiper.secureDelete(shareFile)
                            throw t
                        } finally {
                            SecureFileWiper.secureDelete(temp)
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

    fun buildPortableWorkspaceManifestJson(
        includeOcrTranscripts: Boolean = false,
        onReady: (String) -> Unit
    ) {
        viewModelScope.launch {
            try {
                val docs = repository.getAllDocumentsSnapshot()
                val sigs = repository.getAllSignaturesSnapshot()
                val formattedJson = withContext(Dispatchers.Default) {
                    buildPortableManifestJsonString(
                        docs = docs,
                        sigs = sigs,
                        includeOcrTranscripts = includeOcrTranscripts
                    )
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
            SecureFileWiper.wipeDirectoryContents(File(cache, "pdf_tmp"))
            SecureFileWiper.wipeDirectoryContents(File(cache, "exports"))
            SecureFileWiper.wipeDirectoryContents(File(cache, "cam_scans"))
            localState.update { it.copy(statusBannerMessage = "Securely wiped preview, temp & export caches.") }
        }
    }

    private fun encryptionPreservedSuffix(password: String?): String =
        if (password != null) " — AES-256 protection preserved." else ""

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
                        SecureFileWiper.secureDelete(file)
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

    internal enum class PdfExportAction {
        RAW_PASSTHROUGH,
        SCRUBBED,
        PARANOID_RASTER,
        BLOCK_LOCKED
    }

    internal data class PdfExportPlan(
        val action: PdfExportAction,
        val password: String?,
        val blockReason: String? = null
    )

    companion object {
        internal fun clearTransientStateOnPanicWipe(state: CleanDraftUiState): CleanDraftUiState =
            state.copy(
                activeEditor = null,
                searchQuery = "",
                documentFilter = DocumentFilter.ALL,
                errorMessage = null,
                standaloneOcrText = null,
                mergeQueueIds = emptyList(),
                selectedDocumentIds = emptySet(),
                unlockedPasswords = emptyMap(),
                pendingExportDocId = null,
                pendingExportFilePath = null,
                pendingExportIsEncrypted = false,
                pendingExportDeleteDocId = null,
                pendingExportText = null,
                pendingBinaryExportFilePath = null,
                showMarkdownDialog = false,
                markdownDraftTitle = "",
                markdownDraftContent = "",
                pendingScanImageUris = emptyList(),
                photoScrubInspections = emptyList(),
                incomingChoiceImageUris = emptyList(),
                sha256FileCheck = null,
                lastPrivacyAudit = null,
                lastRedactionVerification = null
            )

        internal fun resolvePdfExportPlan(
            isEncrypted: Boolean,
            sessionPassword: String?,
            stripMetadata: Boolean,
            stripActive: Boolean,
            paranoidRaster: Boolean,
            actionVerb: String = "exporting",
            relockedMidFlow: Boolean = false
        ): PdfExportPlan {
            val cleanPassword = sessionPassword?.takeIf { it.isNotEmpty() }
            val needsSanitization = paranoidRaster || stripMetadata || stripActive
            if (isEncrypted && needsSanitization && cleanPassword == null) {
                val reason = if (relockedMidFlow) {
                    if (paranoidRaster) {
                        "Export blocked: PDF locked before export completed. Unlock it again to export in Paranoid Rasterize mode."
                    } else {
                        "Export blocked: PDF locked before export completed. Unlock it again to export with Privacy Scrubbing enabled."
                    }
                } else {
                    if (paranoidRaster) {
                        "Unlock this password-protected PDF first before $actionVerb in Paranoid Rasterize mode."
                    } else {
                        "Unlock this password-protected PDF first before $actionVerb with Privacy Scrubbing enabled."
                    }
                }
                return PdfExportPlan(
                    action = PdfExportAction.BLOCK_LOCKED,
                    password = null,
                    blockReason = reason
                )
            }
            val action = when {
                paranoidRaster -> PdfExportAction.PARANOID_RASTER
                stripMetadata || stripActive -> PdfExportAction.SCRUBBED
                else -> PdfExportAction.RAW_PASSTHROUGH
            }
            return PdfExportPlan(
                action = action,
                password = if (isEncrypted) cleanPassword else null
            )
        }

        private fun escapeJsonString(raw: String): String = buildString(raw.length + 16) {
            append('"')
            for (ch in raw) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) {
                        append("\\u%04x".format(ch.code))
                    } else {
                        append(ch)
                    }
                }
            }
            append('"')
        }

        internal fun buildPortableManifestJsonString(
            docs: List<DocumentEntity>,
            sigs: List<SignatureEntity>,
            includeOcrTranscripts: Boolean,
            exportedAt: Long = System.currentTimeMillis()
        ): String = buildString {
            append("{\n")
            append("  \"schemaVersion\": 2,\n")
            append("  \"exportedAt\": ").append(exportedAt).append(",\n")
            append("  \"ocrTranscriptsIncluded\": ").append(includeOcrTranscripts).append(",\n")
            append("  \"documents\": [")
            docs.forEachIndexed { idx, d ->
                if (idx > 0) append(',')
                append("\n    {\n")
                append("      \"title\": ").append(escapeJsonString(d.title)).append(",\n")
                append("      \"pageCount\": ").append(d.pageCount).append(",\n")
                append("      \"fileSizeBytes\": ").append(d.fileSizeBytes).append(",\n")
                append("      \"sha256\": ").append(escapeJsonString(d.sha256)).append(",\n")
                append("      \"status\": ").append(escapeJsonString(d.status)).append(",\n")
                append("      \"isEncrypted\": ").append(d.isEncrypted).append(",\n")
                append("      \"isSigned\": ").append(d.isSigned).append(",\n")
                when {
                    d.isEncrypted -> {
                        append("      \"extractedText\": \"\",\n")
                        append("      \"ocrTextOmittedForEncryptedDoc\": ").append(d.hasOcrText).append(",\n")
                    }
                    includeOcrTranscripts -> {
                        append("      \"extractedText\": ").append(escapeJsonString(d.extractedText)).append(",\n")
                        append("      \"ocrTextIncluded\": ").append(d.extractedText.isNotEmpty()).append(",\n")
                    }
                    else -> {
                        append("      \"extractedText\": \"\",\n")
                        append("      \"ocrTextIncluded\": false,\n")
                        append("      \"ocrTextOmittedByDefault\": ").append(d.hasOcrText).append(",\n")
                    }
                }
                append("      \"updatedAt\": ").append(d.updatedAt).append('\n')
                append("    }")
            }
            if (docs.isNotEmpty()) append('\n').append("  ")
            append("],\n")
            append("  \"signatures\": [")
            sigs.forEachIndexed { idx, s ->
                if (idx > 0) append(',')
                val strokes = s.strokesJson.trim().ifEmpty { "[]" }
                append("\n    {\n")
                append("      \"label\": ").append(escapeJsonString(s.label)).append(",\n")
                append("      \"colorArgb\": ").append(s.colorArgb).append(",\n")
                append("      \"strokeWidthFactor\": ").append(s.strokeWidthFactor.toDouble()).append(",\n")
                append("      \"strokes\": ").append(strokes).append('\n')
                append("    }")
            }
            if (sigs.isNotEmpty()) append('\n').append("  ")
            append("]\n")
            append('}')
        }
    }
}
