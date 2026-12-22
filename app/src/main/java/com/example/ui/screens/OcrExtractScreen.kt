package com.example.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.DocumentEntity
import com.example.ui.CleanDraftViewModel
import com.example.ui.components.ClipboardPrivacyHelper
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OcrExtractScreen(
    document: DocumentEntity,
    viewModel: CleanDraftViewModel,
    onExportText: (String, String) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pageCount = document.pageCount.coerceAtLeast(1)

    var scanAllPages by rememberSaveable(document.id) { mutableStateOf(true) }
    var pageIndex by rememberSaveable(document.id) { mutableIntStateOf(0) }
    var useDeepMlKitOcr by rememberSaveable(document.id) { mutableStateOf(true) }
    var isScanning by remember { mutableStateOf(false) }
    var extractedText by rememberSaveable(document.id) { mutableStateOf(document.extractedText) }
    var statusLabel by remember {
        mutableStateOf(
            if (document.hasOcrText) "Loaded cached OCR transcript from local Room database."
            else "Ready to extract embedded PDF text or run offline ML Kit OCR."
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("OCR Text Recognition", style = MaterialTheme.typography.titleMedium)
                        Text(
                            document.title,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = scanAllPages,
                            onClick = { scanAllPages = true },
                            label = { Text("All Pages ($pageCount)") }
                        )
                        FilterChip(
                            selected = !scanAllPages,
                            onClick = { scanAllPages = false },
                            label = { Text("Single Page") }
                        )
                    }

                    if (!scanAllPages) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            IconButton(onClick = { if (pageIndex > 0) pageIndex-- }, enabled = pageIndex > 0) {
                                Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous page")
                            }
                            Text("Page ${pageIndex + 1} of $pageCount", style = MaterialTheme.typography.titleSmall)
                            IconButton(onClick = { if (pageIndex < pageCount - 1) pageIndex++ }, enabled = pageIndex < pageCount - 1) {
                                Icon(Icons.Rounded.ChevronRight, contentDescription = "Next page")
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Deep On-Device ML Kit OCR", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Recommended for scanned PDFs & image-only pages",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = useDeepMlKitOcr, onCheckedChange = { useDeepMlKitOcr = it })
                    }

                    Button(
                        onClick = {
                            scope.launch {
                                isScanning = true
                                statusLabel = "Scanning on-device..."
                                val result = viewModel.runOcrOnDocument(
                                    document = document,
                                    pageIndex = if (scanAllPages) null else pageIndex,
                                    useDeepOcr = useDeepMlKitOcr
                                )
                                isScanning = false
                                result.onSuccess { res ->
                                    extractedText = res.text
                                    val engineLabel = if (res.usedOnDeviceOcr) "ML Kit OCR" else "Embedded PDF text"
                                    statusLabel = "Indexed ${res.pagesScanned} page(s) via $engineLabel."
                                }.onFailure { err ->
                                    statusLabel = err.message ?: "Extraction failed."
                                }
                            }
                        },
                        enabled = !isScanning,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("run_ocr_button")
                    ) {
                        if (isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(Icons.Rounded.DocumentScanner, contentDescription = null)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(if (isScanning) "Extracting Text..." else "Extract & Index Text")
                    }

                    OutlinedButton(
                        onClick = {
                            viewModel.exportSearchableOcrPdf(
                                document = document,
                                outputTitle = "${document.title}_Searchable"
                            )
                        },
                        enabled = !isScanning,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("export_searchable_pdf_button")
                    ) {
                        Text("Save as Searchable PDF (OCR Scanned Pages)")
                    }

                    Text(
                        text = "Scanned pages receive an invisible searchable text layer; pages with existing digital text stay lossless.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (extractedText.isNotBlank()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val outcome = ClipboardPrivacyHelper.copySensitiveText(context, "OCR Text", extractedText)
                            statusLabel = outcome.message
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy")
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.prepareAndShareOcrText(document.title, extractedText) { sendIntent ->
                                // Mark the system flow so the vault doesn't background-lock
                                // while the share chooser / target app is in the foreground.
                                viewModel.markSystemFlowActive()
                                try {
                                    context.startActivity(Intent.createChooser(sendIntent, "Share extracted text"))
                                } catch (_: Exception) {
                                    viewModel.clearSystemFlowActive()
                                    statusLabel = "No compatible app available to share text."
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Share")
                    }
                    OutlinedButton(
                        onClick = { onExportText(extractedText, "${document.title}_OCR.txt") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(".TXT")
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
                ) {
                    SelectionContainer {
                        Text(
                            text = extractedText,
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}
