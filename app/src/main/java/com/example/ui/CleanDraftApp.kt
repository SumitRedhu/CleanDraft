package com.example.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CallMerge
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.CallMerge
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.pdf.ExportImageFormat
import com.example.ui.components.BiometricLockHelper
import com.example.ui.components.ClipboardPrivacyHelper
import com.example.ui.screens.CameraScanScreen
import com.example.ui.screens.DocumentViewerScreen
import com.example.ui.screens.FilesScreen
import com.example.ui.screens.IncomingImagesChoiceDialog
import com.example.ui.screens.MarkdownToPdfDialog
import com.example.ui.screens.MarkupRedactScreen
import com.example.ui.screens.MergeStudioScreen
import com.example.ui.screens.OcrExtractScreen
import com.example.ui.screens.PhotoExifScrubberDialog
import com.example.ui.screens.PrivacyAuditSummaryDialog
import com.example.ui.screens.PrivacyShieldScreen
import com.example.ui.screens.RedactionVerificationDialog
import com.example.ui.screens.SavedSignaturesScreen
import com.example.ui.screens.ScanFilterOptionsDialog
import com.example.ui.screens.SignDocumentScreen
import com.example.ui.screens.SplitReorderScreen
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanDraftApp(
    viewModel: CleanDraftViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val saveableStateHolder = rememberSaveableStateHolder()
    var lockError by remember { mutableStateOf<String?>(null) }

    val importPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.clearSystemFlowActive()
        viewModel.importPdfs(uris, addToMergeQueue = false)
    }

    val importMergeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.clearSystemFlowActive()
        viewModel.importPdfs(uris, addToMergeQueue = true)
    }

    val scanImagesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        viewModel.clearSystemFlowActive()
        if (uris.isNotEmpty()) {
            viewModel.queueImagesForScanFilter(uris)
        }
    }

    val cleanPhotosLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        viewModel.clearSystemFlowActive()
        if (uris.isNotEmpty()) {
            viewModel.inspectPhotosForScrub(uris)
        }
    }

    val sha256FileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        viewModel.clearSystemFlowActive()
        if (uri != null) {
            viewModel.verifyLocalFileSha256(uri)
        }
    }

    val photoOcrLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        viewModel.clearSystemFlowActive()
        if (uri != null) {
            viewModel.runStandaloneImageOcr(uri)
        }
    }

    val createPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        viewModel.clearSystemFlowActive()
        viewModel.completePdfExport(uri)
    }

    val createTextLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        viewModel.clearSystemFlowActive()
        viewModel.completeTextExport(uri)
    }

    val createJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        viewModel.clearSystemFlowActive()
        viewModel.completeTextExport(uri)
    }

    val createPngLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("image/png")
    ) { uri ->
        viewModel.clearSystemFlowActive()
        viewModel.completeBinaryExport(uri)
    }

    val createJpgLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("image/jpeg")
    ) { uri ->
        viewModel.clearSystemFlowActive()
        viewModel.completeBinaryExport(uri)
    }

    val createZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        viewModel.clearSystemFlowActive()
        viewModel.completeBinaryExport(uri)
    }

    val importMarkdownLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        viewModel.clearSystemFlowActive()
        if (uri != null) {
            viewModel.importMarkdownOrTextFile(uri)
        }
    }

    fun launchSystemPicker(block: () -> Unit) {
        viewModel.markSystemFlowActive()
        try {
            block()
        } catch (_: Exception) {
            viewModel.abandonPendingExports()
            viewModel.showMessage("No compatible file or photo picker app available on this device.", isError = true)
        }
    }

    fun launchShareChooser(intent: Intent, title: String) {
        // The system chooser (and the share target app) move to the foreground.
        // Without marking the system flow, the vault background-locks and purges
        // session passwords while the user is still mid-share — mirroring what
        // launchSystemPicker() does for the pickers.
        viewModel.markSystemFlowActive()
        try {
            context.startActivity(Intent.createChooser(intent, title))
        } catch (_: Exception) {
            // The chooser never launched, so the suppression window would only
            // shield a later, unrelated backgrounding — clear it again.
            viewModel.clearSystemFlowActive()
            viewModel.showMessage("No compatible app available to share this item.", isError = true)
        }
    }

    LaunchedEffect(uiState.statusBannerMessage, uiState.errorMessage) {
        val msg = uiState.errorMessage ?: uiState.statusBannerMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessages()
        }
    }

    LaunchedEffect(uiState.isAppUnlocked) {
        if (uiState.isAppUnlocked == false) {
            val activity = context as? FragmentActivity
            if (activity != null && BiometricLockHelper.canAuthenticate(context)) {
                viewModel.markSystemFlowActive()
                BiometricLockHelper.authenticate(
                    activity = activity,
                    onSuccess = {
                        lockError = null
                        viewModel.setAppUnlocked(true)
                    },
                    onError = { err ->
                        viewModel.clearSystemFlowActive()
                        lockError = err
                    },
                    onFailure = { err ->
                        lockError = err
                    }
                )
            } else {
                viewModel.setAppUnlocked(true)
            }
        }
    }

    when (uiState.isAppUnlocked) {
        null -> {
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxSize()
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                }
            }
            return
        }
        false -> {
            AppLockOverlay(
                errorMessage = lockError,
                onUnlockClick = {
                    val activity = context as? FragmentActivity
                    if (activity != null && BiometricLockHelper.canAuthenticate(context)) {
                        viewModel.markSystemFlowActive()
                        BiometricLockHelper.authenticate(
                            activity = activity,
                            onSuccess = {
                                lockError = null
                                viewModel.setAppUnlocked(true)
                            },
                            onError = { err ->
                                viewModel.clearSystemFlowActive()
                                lockError = err
                            },
                            onFailure = { err ->
                                lockError = err
                            }
                        )
                    } else {
                        lockError = null
                        viewModel.setAppUnlocked(true)
                    }
                }
            )
            return
        }
        true -> Unit
    }

    saveableStateHolder.SaveableStateProvider("unlocked_workspace") {
    Box(modifier = Modifier.fillMaxSize()) {
        val activeEditor = uiState.activeEditor
        val editorDoc = remember(activeEditor, uiState.documents) {
            val id = when (activeEditor) {
                is ActiveEditorScreen.Viewer -> activeEditor.documentId
                is ActiveEditorScreen.SplitReorder -> activeEditor.documentId
                is ActiveEditorScreen.SignDocument -> activeEditor.documentId
                is ActiveEditorScreen.OcrExtract -> activeEditor.documentId
                is ActiveEditorScreen.MarkupRedact -> activeEditor.documentId
                ActiveEditorScreen.CameraScanner, null -> null
            }
            id?.let { docId -> uiState.documents.firstOrNull { it.id == docId } }
        }

        if (activeEditor is ActiveEditorScreen.CameraScanner) {
            saveableStateHolder.SaveableStateProvider(key = "editor_camera_scanner") {
                CameraScanScreen(
                    onBeforeSystemPrompt = { viewModel.markSystemFlowActive() },
                    onAfterSystemPrompt = { viewModel.clearSystemFlowActive() },
                    onFallbackToGallery = {
                        viewModel.closeEditor()
                        launchSystemPicker {
                            scanImagesLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                    },
                    onPagesCaptured = { uris ->
                        viewModel.closeEditor()
                        viewModel.queueImagesForScanFilter(uris)
                    },
                    onCancel = { viewModel.closeEditor() }
                )
            }
        } else if (activeEditor != null && editorDoc != null) {
            // Each editor owns its rememberSaveable state, so moving between tools
            // or backing out to the viewer never discards in-progress work
            // (redaction boxes, signature placements, split orders, ...).
            saveableStateHolder.SaveableStateProvider(key = editorStateKey(activeEditor)) {
                when (activeEditor) {
                    is ActiveEditorScreen.Viewer -> DocumentViewerScreen(
                        document = editorDoc,
                        uiState = uiState,
                        viewModel = viewModel,
                        onBack = { viewModel.closeEditor() },
                        onExportPdf = { doc ->
                            if (viewModel.preparePdfExport(doc)) {
                                launchSystemPicker {
                                    createPdfLauncher.launch("${doc.title}.pdf")
                                }
                            }
                        },
                        onExportAndRemovePdf = { doc ->
                            if (viewModel.preparePdfExportAndRemove(doc)) {
                                launchSystemPicker {
                                    createPdfLauncher.launch("${doc.title}.pdf")
                                }
                            }
                        },
                        onSharePdf = { doc ->
                            viewModel.prepareAndSharePdf(doc) { intent ->
                                launchShareChooser(intent, "Share ${doc.title}.pdf")
                            }
                        },
                        onExportImagesSave = { doc, pageIndices, format, widthPx ->
                            viewModel.prepareImageExport(doc, pageIndices, format, widthPx) { name, isZip, fmt ->
                                launchSystemPicker {
                                    when {
                                        isZip -> createZipLauncher.launch(name)
                                        fmt == ExportImageFormat.PNG -> createPngLauncher.launch(name)
                                        else -> createJpgLauncher.launch(name)
                                    }
                                }
                            }
                        },
                        onExportImagesShare = { doc, pageIndices, format, widthPx ->
                            viewModel.sharePdfAsImages(doc, pageIndices, format, widthPx) { intent ->
                                launchShareChooser(intent, "Share clean images")
                            }
                        }
                    )
                    is ActiveEditorScreen.SplitReorder -> SplitReorderScreen(
                        document = editorDoc,
                        viewModel = viewModel,
                        onBack = { viewModel.openEditor(ActiveEditorScreen.Viewer(editorDoc.id)) }
                    )
                    is ActiveEditorScreen.SignDocument -> SignDocumentScreen(
                        document = editorDoc,
                        uiState = uiState,
                        viewModel = viewModel,
                        onBack = { viewModel.openEditor(ActiveEditorScreen.Viewer(editorDoc.id)) }
                    )
                    is ActiveEditorScreen.OcrExtract -> OcrExtractScreen(
                        document = editorDoc,
                        viewModel = viewModel,
                        onExportText = { text, fileName ->
                            viewModel.prepareTextExport(text)
                            launchSystemPicker {
                                createTextLauncher.launch(fileName)
                            }
                        },
                        onBack = { viewModel.openEditor(ActiveEditorScreen.Viewer(editorDoc.id)) }
                    )
                    is ActiveEditorScreen.MarkupRedact -> MarkupRedactScreen(
                        document = editorDoc,
                        viewModel = viewModel,
                        onBack = { viewModel.openEditor(ActiveEditorScreen.Viewer(editorDoc.id)) }
                    )
                    ActiveEditorScreen.CameraScanner -> Unit
                }
            }
        } else {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useNavRail = maxWidth >= 600.dp

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "CleanDraft",
                                        style = MaterialTheme.typography.headlineSmall
                                    )
                                    Surface(
                                        color = MaterialTheme.colorScheme.tertiaryContainer,
                                        shape = MaterialTheme.shapes.extraSmall
                                    ) {
                                        Text(
                                            text = "LOCAL ONLY",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        )
                    },
                    bottomBar = {
                        if (!useNavRail) {
                            NavigationBar {
                                StudioTab.entries.forEach { tab ->
                                    val selected = uiState.activeTab == tab
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { viewModel.selectTab(tab) },
                                        icon = {
                                            Icon(
                                                imageVector = tabIcon(tab, selected),
                                                contentDescription = tab.label
                                            )
                                        },
                                        label = { Text(tab.label, maxLines = 1) },
                                        modifier = Modifier.testTag("nav_${tab.name.lowercase()}")
                                    )
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (useNavRail) {
                            NavigationRail(modifier = Modifier.fillMaxHeight()) {
                                StudioTab.entries.forEach { tab ->
                                    val selected = uiState.activeTab == tab
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = { viewModel.selectTab(tab) },
                                        icon = {
                                            Icon(
                                                imageVector = tabIcon(tab, selected),
                                                contentDescription = tab.label
                                            )
                                        },
                                        label = { Text(tab.label) },
                                        modifier = Modifier.testTag("nav_${tab.name.lowercase()}")
                                    )
                                }
                            }
                        }

                        AnimatedContent(
                            targetState = uiState.activeTab,
                            label = "StudioTabTransition",
                            modifier = Modifier.weight(1f)
                        ) { tab ->
                            // Per-tab keys keep each tab's rememberSaveable state alive
                            // while the user hops between Files, Merge, Signatures and
                            // Privacy; without a key the drawing pad, search queries
                            // and other transient state would reset on every switch.
                            saveableStateHolder.SaveableStateProvider(key = "tab_${tab.name}") {
                                when (tab) {
                                    StudioTab.FILES -> FilesScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                        onImportPdfClick = {
                                            launchSystemPicker {
                                                importPdfLauncher.launch(arrayOf("application/pdf"))
                                            }
                                        },
                                        onCameraScanClick = {
                                            viewModel.openEditor(ActiveEditorScreen.CameraScanner)
                                        },
                                        onScanImagesClick = {
                                            launchSystemPicker {
                                                scanImagesLauncher.launch(
                                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                )
                                            }
                                        },
                                        onPhotoOcrClick = {
                                            launchSystemPicker {
                                                photoOcrLauncher.launch(
                                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                )
                                            }
                                        },
                                        onCleanPhotosClick = {
                                            launchSystemPicker {
                                                cleanPhotosLauncher.launch(
                                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                )
                                            }
                                        }
                                    )
                                    StudioTab.MERGE -> MergeStudioScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                        onImportToMergeClick = {
                                            launchSystemPicker {
                                                importMergeLauncher.launch(arrayOf("application/pdf"))
                                            }
                                        }
                                    )
                                    StudioTab.SIGNATURES -> SavedSignaturesScreen(
                                        uiState = uiState,
                                        viewModel = viewModel
                                    )
                                    StudioTab.PRIVACY -> PrivacyShieldScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                        onExportWorkspaceManifest = { includeOcr ->
                                            viewModel.buildPortableWorkspaceManifestJson(
                                                includeOcrTranscripts = includeOcr
                                            ) { json ->
                                                viewModel.prepareTextExport(json)
                                                launchSystemPicker {
                                                    createJsonLauncher.launch("CleanDraft_Local_Backup.json")
                                                }
                                            }
                                        },
                                        onPickPhotosToScrub = {
                                            launchSystemPicker {
                                                cleanPhotosLauncher.launch(
                                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                )
                                            }
                                        },
                                        onPickFileForSha256 = {
                                            launchSystemPicker {
                                                sha256FileLauncher.launch(arrayOf("*/*"))
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 72.dp)
        )

        if (uiState.isBusy) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    tonalElevation = 6.dp
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(36.dp))
                        Text(
                            text = uiState.busyMessage.ifBlank { "Processing PDF..." },
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                }
            }
        }

        val standaloneOcr = uiState.standaloneOcrText
        if (standaloneOcr != null) {
            AlertDialog(
                onDismissRequest = { viewModel.dismissStandaloneOcr() },
                title = { Text("Extracted Photo Text (OCR)") },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        SelectionContainer {
                            Text(
                                text = standaloneOcr,
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val result = ClipboardPrivacyHelper.copySensitiveText(context, "OCR Text", standaloneOcr)
                            viewModel.dismissStandaloneOcr()
                            viewModel.showMessage(result.message, isError = !result.success)
                        }
                    ) {
                        Text("Copy & Close")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            viewModel.prepareTextExport(standaloneOcr)
                            viewModel.dismissStandaloneOcr()
                            launchSystemPicker {
                                createTextLauncher.launch("Scanned_OCR_Text.txt")
                            }
                        }
                    ) {
                        Text("Save .TXT")
                    }
                }
            )
        }

        if (uiState.showMarkdownDialog) {
            MarkdownToPdfDialog(
                initialTitle = uiState.markdownDraftTitle,
                initialContent = uiState.markdownDraftContent,
                onImportFileClick = {
                    launchSystemPicker {
                        importMarkdownLauncher.launch(arrayOf("text/plain", "text/markdown", "text/*", "application/octet-stream"))
                    }
                },
                onDismiss = { viewModel.closeMarkdownDialog() },
                onConvert = { title, content, options ->
                    viewModel.createPdfFromMarkdown(title, content, options)
                }
            )
        }

        if (uiState.pendingScanImageUris.isNotEmpty()) {
            ScanFilterOptionsDialog(
                imageCount = uiState.pendingScanImageUris.size,
                onDismiss = { viewModel.dismissScanFilterDialog() },
                onConfirm = { title, filterMode ->
                    val uris = uiState.pendingScanImageUris.map { Uri.parse(it) }
                    viewModel.createPdfFromImages(uris, title, filterMode)
                }
            )
        }

        if (uiState.photoScrubInspections.isNotEmpty()) {
            PhotoExifScrubberDialog(
                inspections = uiState.photoScrubInspections,
                onDismiss = { viewModel.dismissPhotoScrubber() },
                onSaveClean = { format ->
                    viewModel.prepareCleanPhotoExport(format) { name, isZip, fmt ->
                        launchSystemPicker {
                            when {
                                isZip -> createZipLauncher.launch(name)
                                fmt == ExportImageFormat.PNG -> createPngLauncher.launch(name)
                                else -> createJpgLauncher.launch(name)
                            }
                        }
                    }
                },
                onShareClean = { format ->
                    viewModel.shareCleanPhotos(format) { intent ->
                        launchShareChooser(intent, "Share EXIF-free photo")
                    }
                }
            )
        }

        if (uiState.incomingChoiceImageUris.isNotEmpty()) {
            IncomingImagesChoiceDialog(
                imageCount = uiState.incomingChoiceImageUris.size,
                onDismiss = { viewModel.dismissIncomingImagesChoice() },
                onScrubExif = { viewModel.chooseIncomingImagesAsScrub() },
                onConvertToPdf = { viewModel.chooseIncomingImagesAsPdf() }
            )
        }

        val auditSummary = uiState.lastPrivacyAudit
        if (auditSummary != null) {
            PrivacyAuditSummaryDialog(
                audit = auditSummary,
                onDismiss = { viewModel.dismissPrivacyAudit() }
            )
        }

        val redactionVerification = uiState.lastRedactionVerification
        if (redactionVerification != null) {
            RedactionVerificationDialog(
                verification = redactionVerification,
                onDismiss = { viewModel.dismissRedactionVerification() }
            )
        }
    }
    }
}

@Composable
private fun AppLockOverlay(
    errorMessage: String?,
    onUnlockClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Fingerprint,
                contentDescription = "App locked",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(64.dp)
            )
            Spacer(Modifier.height(16.dp))
            Text("CleanDraft Locked", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                text = errorMessage ?: "Verify with your fingerprint, face, or device PIN to access your local documents.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = onUnlockClick,
                modifier = Modifier.testTag("unlock_app_button")
            ) {
                Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Unlock App")
            }
        }
    }
}

private fun tabIcon(tab: StudioTab, selected: Boolean) = when (tab) {
    StudioTab.FILES -> if (selected) Icons.Rounded.FolderCopy else Icons.Outlined.FolderCopy
    StudioTab.MERGE -> if (selected) Icons.Rounded.CallMerge else Icons.Outlined.CallMerge
    StudioTab.SIGNATURES -> if (selected) Icons.Rounded.Draw else Icons.Outlined.Draw
    StudioTab.PRIVACY -> if (selected) Icons.Rounded.Shield else Icons.Outlined.Shield
}

/**
 * Stable saveable-state key per editor destination. Editors keep their own
 * rememberSaveable state, so switching tools or documents never discards
 * in-progress work (redaction boxes, signature placements, split orders, ...).
 */
private fun editorStateKey(editor: ActiveEditorScreen): String = when (editor) {
    is ActiveEditorScreen.Viewer -> "editor_viewer"
    is ActiveEditorScreen.SplitReorder -> "editor_split_reorder"
    is ActiveEditorScreen.SignDocument -> "editor_sign_document"
    is ActiveEditorScreen.OcrExtract -> "editor_ocr_extract"
    is ActiveEditorScreen.MarkupRedact -> "editor_markup_redact"
    ActiveEditorScreen.CameraScanner -> "editor_camera_scanner"
}
