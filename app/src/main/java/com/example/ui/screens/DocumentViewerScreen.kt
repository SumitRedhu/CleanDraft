package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.BrandingWatermark
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.HideSource
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.DocumentEntity
import com.example.pdf.ExportImageFormat
import com.example.pdf.PdfSearchHit
import com.example.ui.ActiveEditorScreen
import com.example.ui.CleanDraftUiState
import com.example.ui.CleanDraftViewModel
import com.example.ui.ViewerPagePreviewState
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentViewerScreen(
    document: DocumentEntity,
    uiState: CleanDraftUiState,
    viewModel: CleanDraftViewModel,
    onBack: () -> Unit,
    onExportPdf: (DocumentEntity) -> Unit,
    onExportAndRemovePdf: (DocumentEntity) -> Unit,
    onSharePdf: (DocumentEntity) -> Unit,
    onExportImagesSave: (DocumentEntity, List<Int>, ExportImageFormat, Int) -> Unit,
    onExportImagesShare: (DocumentEntity, List<Int>, ExportImageFormat, Int) -> Unit
) {
    BackHandler(onBack = onBack)

    var currentPage by rememberSaveable(document.id) { mutableIntStateOf(0) }
    var previewState by remember(document.id) { mutableStateOf<ViewerPagePreviewState>(ViewerPagePreviewState.Loading) }
    var showProtectDialog by remember { mutableStateOf(false) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var showWatermarkDialog by remember { mutableStateOf(false) }
    var showCompressDialog by remember { mutableStateOf(false) }
    var showMetadataDialog by remember { mutableStateOf(false) }
    var showExportImagesDialog by remember { mutableStateOf(false) }
    var showFormDialog by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var unlockInput by remember { mutableStateOf("") }

    var showSearchBar by rememberSaveable(document.id) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(document.id) { mutableStateOf("") }
    var searchHits by remember(document.id, document.updatedAt) { mutableStateOf<List<PdfSearchHit>>(emptyList()) }
    var activeHitIndex by remember(document.id) { mutableIntStateOf(0) }
    var isSearching by remember { mutableStateOf(false) }

    var zoomScale by remember(currentPage, document.id) { mutableFloatStateOf(1f) }
    var panOffset by remember(currentPage, document.id) { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, offsetChange, _ ->
        val nextScale = (zoomScale * zoomChange).coerceIn(1f, 3.5f)
        zoomScale = nextScale
        panOffset = if (nextScale <= 1.02f) Offset.Zero else panOffset + offsetChange
    }

    val activePassword = uiState.unlockedPasswords[document.id]
    val canEditDoc = !document.isEncrypted || activePassword != null

    LaunchedEffect(activePassword) {
        if (activePassword != null) {
            unlockInput = ""
        }
    }

    LaunchedEffect(document.id, document.updatedAt, currentPage, activePassword) {
        previewState = ViewerPagePreviewState.Loading
        previewState = viewModel.renderPage(document, currentPage, targetWidthPx = 1280)
    }

    LaunchedEffect(showSearchBar, searchQuery, document.id, document.updatedAt, activePassword, canEditDoc) {
        if (!showSearchBar || !canEditDoc || searchQuery.trim().isEmpty()) {
            searchHits = emptyList()
            activeHitIndex = 0
            isSearching = false
            return@LaunchedEffect
        }
        isSearching = true
        delay(180)
        val res = viewModel.searchDocumentPages(document, searchQuery)
        isSearching = false
        res.onSuccess { hits ->
            searchHits = hits
            activeHitIndex = 0
            if (hits.isNotEmpty()) {
                currentPage = hits.first().pageIndex
            }
        }.onFailure {
            searchHits = emptyList()
            activeHitIndex = 0
        }
    }

    val totalPages = when (val s = previewState) {
        is ViewerPagePreviewState.Ready -> s.pageCount
        else -> document.pageCount.coerceAtLeast(1)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = document.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "${document.status} • ${formatSize(document.fileSizeBytes)} • SHA256:${document.sha256.take(8)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("viewer_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to files")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showSearchBar = !showSearchBar },
                        enabled = canEditDoc,
                        modifier = Modifier.testTag("viewer_search_toggle")
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = "Search inside PDF")
                    }
                    IconButton(onClick = { onExportPdf(document) }) {
                        Icon(Icons.Outlined.SaveAlt, contentDescription = "Save PDF copy")
                    }
                    IconButton(onClick = { onSharePdf(document) }) {
                        Icon(Icons.Outlined.Share, contentDescription = "Share PDF")
                    }
                    Box {
                        IconButton(
                            onClick = { showMoreMenu = true },
                            modifier = Modifier.testTag("viewer_more_menu")
                        ) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "More document actions")
                        }
                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Export & Remove Working Copy") },
                                leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
                                onClick = {
                                    showMoreMenu = false
                                    onExportAndRemovePdf(document)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Fill PDF Form") },
                                leadingIcon = { Icon(Icons.Outlined.EditNote, contentDescription = null) },
                                enabled = canEditDoc,
                                onClick = {
                                    showMoreMenu = false
                                    showFormDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Inspect & Scrub Metadata") },
                                leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                                enabled = canEditDoc,
                                onClick = {
                                    showMoreMenu = false
                                    showMetadataDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(if (document.isEncrypted) "Decrypt Copy" else "Encrypt with Password") },
                                leadingIcon = {
                                    Icon(
                                        if (document.isEncrypted) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    showMoreMenu = false
                                    if (document.isEncrypted) showUnlockDialog = true
                                    else showProtectDialog = true
                                }
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ViewerToolButton(
                        icon = Icons.Rounded.Draw,
                        label = "Sign",
                        enabled = canEditDoc,
                        onClick = { viewModel.openEditor(ActiveEditorScreen.SignDocument(document.id)) }
                    )
                    ViewerToolButton(
                        icon = Icons.Rounded.HideSource,
                        label = "Redact",
                        enabled = canEditDoc,
                        onClick = { viewModel.openEditor(ActiveEditorScreen.MarkupRedact(document.id)) }
                    )
                    ViewerToolButton(
                        icon = Icons.Rounded.ContentCut,
                        label = "Split",
                        enabled = canEditDoc,
                        onClick = { viewModel.openEditor(ActiveEditorScreen.SplitReorder(document.id)) }
                    )
                    ViewerToolButton(
                        icon = Icons.Rounded.DocumentScanner,
                        label = "OCR",
                        enabled = canEditDoc,
                        onClick = { viewModel.openEditor(ActiveEditorScreen.OcrExtract(document.id)) }
                    )
                    ViewerToolButton(
                        icon = Icons.Outlined.EditNote,
                        label = "Form",
                        enabled = canEditDoc,
                        onClick = { showFormDialog = true }
                    )
                    ViewerToolButton(
                        icon = Icons.Rounded.BrandingWatermark,
                        label = "Stamp",
                        enabled = canEditDoc,
                        onClick = { showWatermarkDialog = true }
                    )
                    ViewerToolButton(
                        icon = Icons.Outlined.Compress,
                        label = "Compress",
                        enabled = canEditDoc,
                        onClick = { showCompressDialog = true }
                    )
                    ViewerToolButton(
                        icon = Icons.Outlined.Image,
                        label = "Images",
                        enabled = canEditDoc,
                        onClick = { showExportImagesDialog = true }
                    )
                    ViewerToolButton(
                        icon = Icons.Outlined.Info,
                        label = "Metadata",
                        enabled = canEditDoc,
                        onClick = { showMetadataDialog = true }
                    )
                    ViewerToolButton(
                        icon = Icons.Rounded.Lock,
                        label = if (document.isEncrypted) "Decrypt" else "Encrypt",
                        enabled = true,
                        onClick = {
                            if (document.isEncrypted) showUnlockDialog = true
                            else showProtectDialog = true
                        }
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            if (showSearchBar) {
                Surface(
                    tonalElevation = 2.dp,
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("Search text in document...") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("viewer_search_input")
                            )
                            IconButton(
                                onClick = {
                                    if (searchHits.isNotEmpty()) {
                                        val prev = (activeHitIndex - 1 + searchHits.size) % searchHits.size
                                        activeHitIndex = prev
                                        currentPage = searchHits[prev].pageIndex
                                    }
                                },
                                enabled = searchHits.isNotEmpty(),
                                modifier = Modifier.testTag("viewer_search_prev")
                            ) {
                                Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous match")
                            }
                            IconButton(
                                onClick = {
                                    if (searchHits.isNotEmpty()) {
                                        val next = (activeHitIndex + 1) % searchHits.size
                                        activeHitIndex = next
                                        currentPage = searchHits[next].pageIndex
                                    }
                                },
                                enabled = searchHits.isNotEmpty(),
                                modifier = Modifier.testTag("viewer_search_next")
                            ) {
                                Icon(Icons.Rounded.ChevronRight, contentDescription = "Next match")
                            }
                            IconButton(
                                onClick = {
                                    searchQuery = ""
                                    showSearchBar = false
                                }
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Close search")
                            }
                        }

                        if (searchQuery.trim().isNotEmpty()) {
                            val statusText = when {
                                isSearching -> "Searching pages locally..."
                                searchHits.isEmpty() -> "No matches found (try OCR if this PDF is a photo scan)."
                                else -> {
                                    val hit = searchHits[activeHitIndex.coerceIn(0, searchHits.lastIndex)]
                                    "Match ${activeHitIndex + 1}/${searchHits.size} • p.${hit.pageIndex + 1}: ${hit.snippet}"
                                }
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                when (val state = previewState) {
                    ViewerPagePreviewState.Loading -> CircularProgressIndicator()
                    ViewerPagePreviewState.Locked -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Lock,
                                contentDescription = "Locked PDF",
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text("Password-Protected PDF", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "Enter the PDF password to preview pages, extract OCR text, or save an unlocked copy.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedTextField(
                                value = unlockInput,
                                onValueChange = { unlockInput = it },
                                label = { Text("Document Password") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = {
                                        if (unlockInput.isNotBlank()) {
                                            viewModel.verifyAndSetSessionPassword(document, unlockInput)
                                        }
                                    }
                                ) { Text("Preview") }
                                OutlinedButton(
                                    onClick = {
                                        if (unlockInput.isNotBlank()) {
                                            viewModel.unlockAndSaveCopy(document, unlockInput)
                                        }
                                    }
                                ) { Text("Save Unlocked Copy") }
                            }
                        }
                    }
                    is ViewerPagePreviewState.Error -> {
                        Text(
                            text = state.message,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    is ViewerPagePreviewState.Ready -> {
                        val bmp: Bitmap = state.bitmap
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Page ${currentPage + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(MaterialTheme.shapes.small)
                                .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
                                .graphicsLayer(
                                    scaleX = zoomScale,
                                    scaleY = zoomScale,
                                    translationX = panOffset.x,
                                    translationY = panOffset.y
                                )
                                .transformable(transformState)
                        )
                    }
                }
            }

            if (totalPages > 0 && previewState is ViewerPagePreviewState.Ready) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = { if (currentPage > 0) currentPage-- },
                        enabled = currentPage > 0
                    ) {
                        Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous page")
                    }

                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        items(totalPages) { idx ->
                            val selected = idx == currentPage
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(role = Role.Button) { currentPage = idx }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "${idx + 1}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                    )
                                }
                            }
                        }
                    }

                    IconButton(
                        onClick = { if (currentPage < totalPages - 1) currentPage++ },
                        enabled = currentPage < totalPages - 1
                    ) {
                        Icon(Icons.Rounded.ChevronRight, contentDescription = "Next page")
                    }
                }
            }
        }
    }

    if (showWatermarkDialog) {
        WatermarkAndNumbersDialog(
            document = document,
            onDismiss = { showWatermarkDialog = false },
            onApply = { cfg, title ->
                showWatermarkDialog = false
                viewModel.applyWatermarkAndNumbers(document, cfg, title)
            }
        )
    }

    if (showCompressDialog) {
        CompressPdfDialog(
            document = document,
            onDismiss = { showCompressDialog = false },
            onCompress = { preset, title ->
                showCompressDialog = false
                viewModel.compressDocument(document, preset, title)
            }
        )
    }

    if (showMetadataDialog) {
        MetadataInspectorDialog(
            document = document,
            viewModel = viewModel,
            hasSessionPassword = activePassword != null,
            onDismiss = { showMetadataDialog = false },
            onScrubSave = { title, preserveDates, stripScriptsAndLinks ->
                showMetadataDialog = false
                viewModel.scrubDocumentMetadata(document, title, preserveDates, stripScriptsAndLinks)
            }
        )
    }

    if (showFormDialog) {
        PdfFormFillerDialog(
            document = document,
            viewModel = viewModel,
            onDismiss = { showFormDialog = false },
            onSaveFilled = { values, flattenForm, outTitle ->
                showFormDialog = false
                viewModel.fillAcroForm(document, values, flattenForm, outTitle)
            }
        )
    }

    if (showExportImagesDialog) {
        ExportImagesDialog(
            document = document,
            currentPageIndex = currentPage,
            totalPages = totalPages,
            onDismiss = { showExportImagesDialog = false },
            onExportSave = { pageIndices, format, widthPx ->
                showExportImagesDialog = false
                onExportImagesSave(document, pageIndices, format, widthPx)
            },
            onExportShare = { pageIndices, format, widthPx ->
                showExportImagesDialog = false
                onExportImagesShare(document, pageIndices, format, widthPx)
            }
        )
    }

    if (showProtectDialog) {
        ProtectPdfDialog(
            defaultTitle = "${document.title}_Locked",
            onDismiss = { showProtectDialog = false },
            onConfirm = { password, allowPrint, allowCopy, outTitle ->
                showProtectDialog = false
                viewModel.protectDocument(document, password, allowPrint, allowCopy, outTitle)
            }
        )
    }

    if (showUnlockDialog) {
        var pass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showUnlockDialog = false },
            title = { Text("Decrypt & Save Unlocked Copy") },
            text = {
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = { Text("Enter PDF Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUnlockDialog = false
                        viewModel.unlockAndSaveCopy(document, pass)
                    },
                    enabled = pass.isNotBlank()
                ) { Text("Unlock") }
            },
            dismissButton = {
                TextButton(onClick = { showUnlockDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ViewerToolButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .defaultMinSize(minWidth = 52.dp, minHeight = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
            modifier = Modifier.size(21.dp)
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        )
    }
}

@Composable
private fun ProtectPdfDialog(
    defaultTitle: String,
    onDismiss: () -> Unit,
    onConfirm: (password: String, allowPrinting: Boolean, allowCopying: Boolean, outputTitle: String) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var outTitle by remember { mutableStateOf(defaultTitle) }
    var allowPrinting by remember { mutableStateOf(true) }
    var allowCopying by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Encrypt PDF with Password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Protects this document with 256-bit AES PDF encryption before exporting or sharing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = outTitle,
                    onValueChange = { outTitle = it },
                    label = { Text("Output Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password (min 6 chars)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Allow Printing", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = allowPrinting, onCheckedChange = { allowPrinting = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Allow Text Copy", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = allowCopying, onCheckedChange = { allowCopying = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(password, allowPrinting, allowCopying, outTitle) },
                enabled = password.length >= 6
            ) { Text("Encrypt PDF") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
