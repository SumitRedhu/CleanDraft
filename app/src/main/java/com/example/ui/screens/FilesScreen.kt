package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CallMerge
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.DocumentEntity
import com.example.ui.ActiveEditorScreen
import com.example.ui.CleanDraftUiState
import com.example.ui.CleanDraftViewModel
import com.example.ui.DocumentFilter
import com.example.ui.StudioTab
import com.example.ui.ViewerPagePreviewState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun FilesScreen(
    uiState: CleanDraftUiState,
    viewModel: CleanDraftViewModel,
    onImportPdfClick: () -> Unit,
    onCameraScanClick: () -> Unit,
    onScanImagesClick: () -> Unit,
    onPhotoOcrClick: () -> Unit,
    onCleanPhotosClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var docPendingDelete by remember { mutableStateOf<DocumentEntity?>(null) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    val selectedIds = uiState.selectedDocumentIds
    val selectionActive = selectedIds.isNotEmpty()
    val filteredDocs = remember(uiState.documents, uiState.documentFilter, uiState.searchQuery) {
        uiState.filteredDocuments
    }

    BackHandler(enabled = selectionActive) {
        viewModel.clearDocumentSelection()
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                StudioHeroBanner(
                    docCount = uiState.documents.size,
                    onImportPdfClick = onImportPdfClick,
                    onScanImagesClick = onScanImagesClick
                )
            }

            item {
                QuickActionStrip(
                    onImportPdf = onImportPdfClick,
                    onCameraScan = onCameraScanClick,
                    onScanPhotos = onScanImagesClick,
                    onOpenMerge = { viewModel.selectTab(StudioTab.MERGE) },
                    onPhotoOcr = onPhotoOcrClick,
                    onMarkdownToPdf = { viewModel.openMarkdownDialog() },
                    onCleanPhotos = onCleanPhotosClick
                )
            }

            item {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = viewModel::updateSearchQuery,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("files_search_input"),
                    placeholder = { Text("Search filenames, OCR text, or SHA-256...") },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = "Search") },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.updateSearchQuery("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium
                )
            }

            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (filteredDocs.isNotEmpty()) {
                        item {
                            FilterChip(
                                selected = selectionActive,
                                onClick = {
                                    if (selectionActive) viewModel.clearDocumentSelection()
                                    else viewModel.selectAllFilteredDocuments()
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.CheckBox,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text(if (selectionActive) "Cancel Select" else "Select") },
                                modifier = Modifier.testTag("toggle_multi_select")
                            )
                        }
                    }
                    items(DocumentFilter.entries) { filter ->
                        FilterChip(
                            selected = uiState.documentFilter == filter,
                            onClick = { viewModel.selectDocumentFilter(filter) },
                            label = { Text(filter.label) },
                            modifier = Modifier.testTag("filter_${filter.name.lowercase()}")
                        )
                    }
                }
            }

            if (selectionActive) {
                item {
                    BatchSelectionBar(
                        selectedCount = selectedIds.size,
                        onSelectAll = { viewModel.selectAllFilteredDocuments() },
                        onClear = { viewModel.clearDocumentSelection() },
                        onBatchScrub = { viewModel.batchScrubSelectedMetadata() },
                        onBatchCompress = { viewModel.batchCompressSelected() },
                        onBatchMerge = { viewModel.batchQueueSelectedForMerge() },
                        onBatchDelete = { showBatchDeleteConfirm = true }
                    )
                }
            }

            if (filteredDocs.isEmpty()) {
                item {
                    EmptyFilesCard(
                        hasAnyDocuments = uiState.documents.isNotEmpty(),
                        onImportPdfClick = onImportPdfClick,
                        onCreateSampleClick = { viewModel.createSampleAgreement() },
                        onResetFilterClick = {
                            viewModel.updateSearchQuery("")
                            viewModel.selectDocumentFilter(DocumentFilter.ALL)
                        }
                    )
                }
            } else {
                items(filteredDocs, key = { it.id }) { doc ->
                    val isSelected = doc.id in selectedIds
                    DocumentFileCard(
                        document = doc,
                        viewModel = viewModel,
                        selectionActive = selectionActive,
                        isSelected = isSelected,
                        onOpenViewer = {
                            if (selectionActive) viewModel.toggleDocumentSelection(doc.id)
                            else viewModel.openEditor(ActiveEditorScreen.Viewer(doc.id))
                        },
                        onLongPressSelect = { viewModel.toggleDocumentSelection(doc.id) },
                        onOpenSign = { viewModel.openEditor(ActiveEditorScreen.SignDocument(doc.id)) },
                        onOpenRedact = { viewModel.openEditor(ActiveEditorScreen.MarkupRedact(doc.id)) },
                        onOpenSplit = { viewModel.openEditor(ActiveEditorScreen.SplitReorder(doc.id)) },
                        onOpenOcr = { viewModel.openEditor(ActiveEditorScreen.OcrExtract(doc.id)) },
                        onDelete = { docPendingDelete = doc }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(72.dp)) }
        }
    }

    val pendingDelete = docPendingDelete
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = { docPendingDelete = null },
            title = { Text("Remove Working Copy?") },
            text = {
                Text(
                    "\"${pendingDelete.title}\" and its cached OCR index will be permanently removed from CleanDraft's local workspace.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteDocument(pendingDelete)
                        docPendingDelete = null
                    },
                    modifier = Modifier.testTag("confirm_delete_doc_button")
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { docPendingDelete = null }) { Text("Cancel") }
            }
        )
    }

    if (showBatchDeleteConfirm && selectedIds.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = { Text("Remove ${selectedIds.size} Working Copy(s)?") },
            text = {
                Text(
                    "All ${selectedIds.size} selected PDFs and their cached OCR indexes will be permanently removed from CleanDraft's local workspace.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showBatchDeleteConfirm = false
                        viewModel.batchDeleteSelected()
                    },
                    modifier = Modifier.testTag("confirm_batch_delete_button")
                ) {
                    Text("Delete All")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun BatchSelectionBar(
    selectedCount: Int,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onBatchScrub: () -> Unit,
    onBatchCompress: () -> Unit,
    onBatchMerge: () -> Unit,
    onBatchDelete: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.secondary, MaterialTheme.shapes.medium)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$selectedCount document(s) selected",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onSelectAll) { Text("Select All") }
                    TextButton(onClick = onClear) { Text("Clear") }
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilledTonalButton(
                        onClick = onBatchScrub,
                        modifier = Modifier.testTag("batch_scrub_button")
                    ) {
                        Icon(Icons.Outlined.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Scrub")
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = onBatchCompress,
                        modifier = Modifier.testTag("batch_compress_button")
                    ) {
                        Icon(Icons.Outlined.Compress, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Compress")
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = onBatchMerge,
                        enabled = selectedCount >= 2,
                        modifier = Modifier.testTag("batch_merge_button")
                    ) {
                        Icon(Icons.Rounded.CallMerge, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Merge")
                    }
                }
                item {
                    OutlinedButton(
                        onClick = onBatchDelete,
                        modifier = Modifier.testTag("batch_delete_button")
                    ) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Delete")
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioHeroBanner(
    docCount: Int,
    onImportPdfClick: () -> Unit,
    onScanImagesClick: () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.large)
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Image(
                painter = painterResource(id = R.drawable.img_studio_banner_1796836894985),
                contentDescription = "CleanDraft editorial workspace illustration",
                contentScale = ContentScale.Crop,
                alpha = 0.24f,
                modifier = Modifier
                    .matchParentSize()
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(
                            text = "ZERO-SNOOPING WORKSPACE • $docCount FILES",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                Text(
                    text = "Merge, Split, Sign & Scan",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Lossless PDF editing, cryptographic signatures, password locking, and on-device OCR — stored privately on your device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Button(
                        onClick = onImportPdfClick,
                        modifier = Modifier.testTag("import_pdf_button")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import PDF")
                    }
                    FilledTonalButton(
                        onClick = onScanImagesClick,
                        modifier = Modifier.testTag("scan_images_button")
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Photos to PDF")
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickActionStrip(
    onImportPdf: () -> Unit,
    onCameraScan: () -> Unit,
    onScanPhotos: () -> Unit,
    onOpenMerge: () -> Unit,
    onPhotoOcr: () -> Unit,
    onMarkdownToPdf: () -> Unit,
    onCleanPhotos: () -> Unit
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            QuickTile(
                icon = Icons.Outlined.PhotoCamera,
                label = "Camera",
                tint = MaterialTheme.colorScheme.primary,
                onClick = onCameraScan,
                modifier = Modifier.width(82.dp).testTag("quick_camera_tile")
            )
        }
        item {
            QuickTile(
                icon = Icons.Rounded.CallMerge,
                label = "Merge",
                tint = MaterialTheme.colorScheme.secondary,
                onClick = onOpenMerge,
                modifier = Modifier.width(82.dp).testTag("quick_merge_tile")
            )
        }
        item {
            QuickTile(
                icon = Icons.Outlined.EditNote,
                label = "MD -> PDF",
                tint = MaterialTheme.colorScheme.primary,
                onClick = onMarkdownToPdf,
                modifier = Modifier.width(82.dp).testTag("quick_markdown_tile")
            )
        }
        item {
            QuickTile(
                icon = Icons.Outlined.CleaningServices,
                label = "Clean Photo",
                tint = MaterialTheme.colorScheme.tertiary,
                onClick = onCleanPhotos,
                modifier = Modifier.width(86.dp).testTag("quick_clean_photo_tile")
            )
        }
        item {
            QuickTile(
                icon = Icons.Outlined.DocumentScanner,
                label = "Photo OCR",
                tint = MaterialTheme.colorScheme.tertiary,
                onClick = onPhotoOcr,
                modifier = Modifier.width(82.dp).testTag("quick_photo_ocr_tile")
            )
        }
        item {
            QuickTile(
                icon = Icons.Outlined.PhotoLibrary,
                label = "Scan PDF",
                tint = MaterialTheme.colorScheme.primary,
                onClick = onScanPhotos,
                modifier = Modifier.width(82.dp).testTag("quick_scan_tile")
            )
        }
        item {
            QuickTile(
                icon = Icons.Outlined.Description,
                label = "Open File",
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = onImportPdf,
                modifier = Modifier.width(82.dp).testTag("quick_open_tile")
            )
        }
    }
}

@Composable
private fun QuickTile(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = modifier
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EmptyFilesCard(
    hasAnyDocuments: Boolean,
    onImportPdfClick: () -> Unit,
    onCreateSampleClick: () -> Unit,
    onResetFilterClick: () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.large)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_empty_documents_1796836895216),
                contentDescription = "Empty workspace illustration",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(210.dp)
                    .height(155.dp)
                    .clip(MaterialTheme.shapes.medium)
            )
            Text(
                text = if (hasAnyDocuments) "No matching documents" else "Your offline document studio is ready",
                style = MaterialTheme.typography.headlineSmall
            )
            Text(
                text = if (hasAnyDocuments) {
                    "Try clearing your search or filter to view all local documents."
                } else {
                    "Import PDFs from your device, convert photos to PDF, or generate a 3-page sample agreement to test signing, splitting, and OCR."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (hasAnyDocuments) {
                OutlinedButton(onClick = onResetFilterClick) {
                    Text("Reset Filters")
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onCreateSampleClick,
                        modifier = Modifier.testTag("create_sample_button")
                    ) {
                        Text("Create Sample PDF")
                    }
                    OutlinedButton(onClick = onImportPdfClick) {
                        Text("Import PDF")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocumentFileCard(
    document: DocumentEntity,
    viewModel: CleanDraftViewModel,
    selectionActive: Boolean,
    isSelected: Boolean,
    onOpenViewer: () -> Unit,
    onLongPressSelect: () -> Unit,
    onOpenSign: () -> Unit,
    onOpenRedact: () -> Unit,
    onOpenSplit: () -> Unit,
    onOpenOcr: () -> Unit,
    onDelete: () -> Unit
) {
    var thumb by remember(document.id, document.updatedAt) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(document.id, document.updatedAt) {
        if (!document.isEncrypted) {
            val res = viewModel.renderPage(document, 0, targetWidthPx = 240)
            if (res is ViewerPagePreviewState.Ready) {
                thumb = res.bitmap
            }
        } else {
            thumb = null
        }
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
            else MaterialTheme.colorScheme.surface
        ),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.medium
            )
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                onClick = onOpenViewer,
                onLongClick = onLongPressSelect
            )
            .testTag("doc_card_${document.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .width(64.dp)
                        .height(84.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (document.isEncrypted) {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = "Encrypted PDF",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    } else if (thumb != null) {
                        Image(
                            bitmap = thumb!!.asImageBitmap(),
                            contentDescription = "${document.title} preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            Icons.Outlined.Description,
                            contentDescription = "PDF file",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = document.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (selectionActive) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = { onLongPressSelect() }
                            )
                        } else {
                            IconButton(
                                onClick = onDelete,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.DeleteOutline,
                                    contentDescription = "Delete document",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    Text(
                        text = buildString {
                            if (document.pageCount > 0) append("${document.pageCount} pg • ")
                            append(formatSize(document.fileSizeBytes))
                            append(" • ")
                            append(formatShortDate(document.updatedAt))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        StatusBadge(
                            text = document.status,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        if (document.isSigned) {
                            StatusBadge(
                                text = "SIGNED",
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        if (document.hasOcrText) {
                            StatusBadge(
                                text = "OCR",
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }

                    Text(
                        text = "SHA-256: ${document.sha256.take(16)}…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (!document.isEncrypted) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        AssistChip(
                            onClick = onOpenSign,
                            label = { Text("Sign") },
                            leadingIcon = { Icon(Icons.Rounded.Draw, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = onOpenRedact,
                            label = { Text("Redact") },
                            leadingIcon = { Icon(Icons.Rounded.Verified, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = onOpenSplit,
                            label = { Text("Split") },
                            leadingIcon = { Icon(Icons.Rounded.ContentCut, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = onOpenOcr,
                            label = { Text("OCR") },
                            leadingIcon = { Icon(Icons.Rounded.DocumentScanner, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(
    text: String,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

internal fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    return String.format(Locale.US, "%.1f MB", kb / 1024.0)
}

internal fun formatShortDate(millis: Long): String =
    SimpleDateFormat("MMM d", Locale.US).format(Date(millis))
