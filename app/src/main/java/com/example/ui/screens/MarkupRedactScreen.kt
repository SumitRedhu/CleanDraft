package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.HideSource
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.data.local.DocumentEntity
import com.example.pdf.HighlightTint
import com.example.pdf.MarkupKind
import com.example.pdf.PageMarkupBox
import com.example.ui.CleanDraftViewModel
import com.example.ui.ViewerPagePreviewState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarkupRedactScreen(
    document: DocumentEntity,
    viewModel: CleanDraftViewModel,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val scope = rememberCoroutineScope()
    val pageCount = document.pageCount.coerceAtLeast(1)
    var pageIndex by rememberSaveable(document.id) { mutableIntStateOf(0) }
    var pageBitmap by remember(document.id) { mutableStateOf<Bitmap?>(null) }
    var previewError by remember(document.id, pageIndex) { mutableStateOf<String?>(null) }

    var activeKind by rememberSaveable(document.id) { mutableStateOf(MarkupKind.BLACKOUT) }
    var activeHighlight by rememberSaveable(document.id) { mutableStateOf(HighlightTint.AMBER) }
    val currentKind by rememberUpdatedState(activeKind)
    val currentHighlight by rememberUpdatedState(activeHighlight)
    val boxesSaver = remember {
        Saver<List<PageMarkupBox>, String>(
            save = { list ->
                JSONArray().apply {
                    list.forEach { box ->
                        put(
                            JSONObject().apply {
                                put("id", box.id)
                                put("pageIndex", box.pageIndex)
                                put("kind", box.kind.name)
                                put("normLeft", box.normLeft.toDouble())
                                put("normTop", box.normTop.toDouble())
                                put("normRight", box.normRight.toDouble())
                                put("normBottom", box.normBottom.toDouble())
                                put("highlightArgb", box.highlightArgb)
                                put("label", box.label)
                            }
                        )
                    }
                }.toString()
            },
            restore = { raw ->
                runCatching {
                    val arr = JSONArray(raw)
                    buildList {
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            add(
                                PageMarkupBox(
                                    id = obj.getString("id"),
                                    pageIndex = obj.getInt("pageIndex"),
                                    kind = MarkupKind.valueOf(obj.getString("kind")),
                                    normLeft = obj.getDouble("normLeft").toFloat(),
                                    normTop = obj.getDouble("normTop").toFloat(),
                                    normRight = obj.getDouble("normRight").toFloat(),
                                    normBottom = obj.getDouble("normBottom").toFloat(),
                                    highlightArgb = obj.getLong("highlightArgb"),
                                    label = obj.optString("label", "")
                                )
                            )
                        }
                    }
                }.getOrDefault(emptyList())
            }
        )
    }
    var boxes by rememberSaveable(document.id, stateSaver = boxesSaver) { mutableStateOf(emptyList()) }
    var dragStartNorm by remember { mutableStateOf<Offset?>(null) }
    var dragCurrentNorm by remember { mutableStateOf<Offset?>(null) }

    var isScanningPii by remember { mutableStateOf(false) }
    var isFindingKeywords by remember { mutableStateOf(false) }
    var keywordQuery by rememberSaveable(document.id) { mutableStateOf("") }
    var keywordCaseSensitive by rememberSaveable(document.id) { mutableStateOf(false) }
    var piiStatusText by remember { mutableStateOf("Drag across any text to black out or highlight.") }
    var outputTitle by rememberSaveable(document.id) { mutableStateOf("${document.title}_Redacted") }

    LaunchedEffect(document.id, document.updatedAt, document.pageCount, pageIndex) {
        pageBitmap = null
        previewError = null
        when (val res = viewModel.renderPage(document, pageIndex, targetWidthPx = 1080)) {
            is ViewerPagePreviewState.Ready -> pageBitmap = res.bitmap
            is ViewerPagePreviewState.Error -> previewError = res.message
            ViewerPagePreviewState.Locked -> previewError = "Unlock PDF in viewer to preview this page."
            ViewerPagePreviewState.Loading -> Unit
        }
    }

    val currentPageBoxes = boxes.filter { it.pageIndex == pageIndex }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Redact & Highlight", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${boxes.size} markup(s) queued • blackouts flatten text permanently",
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
                Button(
                    onClick = {
                        viewModel.applyDocumentMarkups(
                            document = document,
                            markups = boxes,
                            outputTitle = outputTitle
                        )
                    },
                    enabled = boxes.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .testTag("apply_redaction_button")
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (boxes.isEmpty()) "Draw or Auto-Detect Markup First"
                        else "Apply ${boxes.size} Markup(s) to New PDF"
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = activeKind == MarkupKind.BLACKOUT,
                    onClick = { activeKind = MarkupKind.BLACKOUT },
                    label = { Text("Blackout Redact") },
                    leadingIcon = { Icon(Icons.Rounded.HideSource, contentDescription = null, modifier = Modifier.size(16.dp)) }
                )
                FilterChip(
                    selected = activeKind == MarkupKind.HIGHLIGHT,
                    onClick = { activeKind = MarkupKind.HIGHLIGHT },
                    label = { Text("Highlight") },
                    leadingIcon = { Icon(Icons.Rounded.Highlight, contentDescription = null, modifier = Modifier.size(16.dp)) }
                )
            }

            if (activeKind == MarkupKind.HIGHLIGHT) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Tint:", style = MaterialTheme.typography.labelMedium)
                    HighlightTint.entries.forEach { tint ->
                        val isSelected = activeHighlight == tint
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .semantics {
                                    contentDescription = "${tint.label} highlight tint"
                                    selected = isSelected
                                }
                                .clickable(role = Role.RadioButton) { activeHighlight = tint },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(Color(tint.argb).copy(alpha = 0.85f))
                                    .border(
                                        width = if (isSelected) 2.5.dp else 1.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Gray,
                                        shape = CircleShape
                                    )
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isScanningPii = true
                            piiStatusText = "Scanning page ${pageIndex + 1} on-device for emails, phones, SSNs, Aadhaar, PAN/GSTIN/IFSC, IBAN, MRZ & cards..."
                            val res = viewModel.detectPiiOnPage(document, pageIndex)
                            isScanningPii = false
                            res.onSuccess { found ->
                                if (found.isEmpty()) {
                                    piiStatusText = "No common PII patterns found on page ${pageIndex + 1}."
                                } else {
                                    boxes = boxes + found
                                    piiStatusText = "Added ${found.size} PII blackout box(es) on page ${pageIndex + 1}. Review before saving."
                                }
                            }.onFailure { err ->
                                piiStatusText = err.message ?: "PII scan failed."
                            }
                        }
                    },
                    enabled = !isScanningPii && !isFindingKeywords,
                    modifier = Modifier.weight(1f).testTag("scan_pii_button")
                ) {
                    if (isScanningPii) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(5.dp))
                    Text("Page PII", maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isScanningPii = true
                            piiStatusText = "Sweeping all $pageCount page(s) on-device for PII..."
                            val res = viewModel.detectPiiAllPages(document)
                            isScanningPii = false
                            res.onSuccess { found ->
                                if (found.isEmpty()) {
                                    piiStatusText = "No common PII patterns found across $pageCount page(s)."
                                } else {
                                    boxes = boxes + found
                                    val pagesHit = found.map { it.pageIndex }.distinct().size
                                    piiStatusText = "Added ${found.size} PII blackout box(es) across $pagesHit page(s). Tap Apply below to burn redactions."
                                }
                            }.onFailure { err ->
                                piiStatusText = err.message ?: "Whole-document PII sweep failed."
                            }
                        }
                    },
                    enabled = !isScanningPii && !isFindingKeywords,
                    modifier = Modifier.weight(1f).testTag("scan_all_pii_button")
                ) {
                    Text("All Pages PII", maxLines = 1)
                }

                IconButton(
                    onClick = {
                        val lastOnPage = boxes.lastOrNull { it.pageIndex == pageIndex }
                        if (lastOnPage != null) boxes = boxes - lastOnPage
                    },
                    enabled = currentPageBoxes.isNotEmpty()
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo last markup on page")
                }

                IconButton(
                    onClick = { boxes = boxes.filterNot { it.pageIndex == pageIndex } },
                    enabled = currentPageBoxes.isNotEmpty()
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear markups on page")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = keywordQuery,
                    onValueChange = { keywordQuery = it },
                    placeholder = { Text("Keywords across all pages (e.g. Name, ID)") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("keyword_redact_input")
                )
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isFindingKeywords = true
                            piiStatusText = "Searching all $pageCount page(s) for \"$keywordQuery\"..."
                            val res = viewModel.findKeywordsAllPages(
                                document = document,
                                query = keywordQuery,
                                kind = activeKind,
                                highlightArgb = activeHighlight.argb,
                                caseSensitive = keywordCaseSensitive
                            )
                            isFindingKeywords = false
                            res.onSuccess { found ->
                                if (found.isEmpty()) {
                                    piiStatusText = "No matches found for \"$keywordQuery\"."
                                } else {
                                    boxes = boxes + found
                                    val pagesAffected = found.map { it.pageIndex }.distinct().size
                                    piiStatusText = "Added ${found.size} ${activeKind.name.lowercase()} box(es) across $pagesAffected page(s)."
                                }
                            }.onFailure { err ->
                                piiStatusText = err.message ?: "Keyword search failed."
                            }
                        }
                    },
                    enabled = !isFindingKeywords && !isScanningPii && keywordQuery.trim().length >= 2,
                    modifier = Modifier.testTag("find_keyword_redact_button")
                ) {
                    if (isFindingKeywords) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.FindInPage, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(5.dp))
                    Text("Find All")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = piiStatusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                FilterChip(
                    selected = keywordCaseSensitive,
                    onClick = { keywordCaseSensitive = !keywordCaseSensitive },
                    label = { Text("Match Case", style = MaterialTheme.typography.labelSmall) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { if (pageIndex > 0) pageIndex-- }, enabled = pageIndex > 0) {
                    Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous page")
                }
                Text("Page ${pageIndex + 1} of $pageCount", style = MaterialTheme.typography.titleSmall)
                IconButton(onClick = { if (pageIndex < pageCount - 1) pageIndex++ }, enabled = pageIndex < pageCount - 1) {
                    Icon(Icons.Rounded.ChevronRight, contentDescription = "Next page")
                }
            }

            val bmp = pageBitmap
            val aspect = if (bmp != null) bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f) else 0.77f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect)
                    .clip(MaterialTheme.shapes.small)
                    .background(Color.White)
                    .border(1.5.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
                    .pointerInput(pageIndex) {
                        detectDragGestures(
                            onDragStart = { start ->
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                val h = size.height.toFloat().coerceAtLeast(1f)
                                val norm = Offset((start.x / w).coerceIn(0f, 1f), (start.y / h).coerceIn(0f, 1f))
                                dragStartNorm = norm
                                dragCurrentNorm = norm
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                val h = size.height.toFloat().coerceAtLeast(1f)
                                dragCurrentNorm = Offset(
                                    (change.position.x / w).coerceIn(0f, 1f),
                                    (change.position.y / h).coerceIn(0f, 1f)
                                )
                            },
                            onDragEnd = {
                                val s = dragStartNorm
                                val e = dragCurrentNorm
                                if (s != null && e != null) {
                                    val left = minOf(s.x, e.x)
                                    val right = maxOf(s.x, e.x)
                                    val top = minOf(s.y, e.y)
                                    val bottom = maxOf(s.y, e.y)
                                    if (right - left > 0.02f && bottom - top > 0.012f) {
                                        boxes = boxes + PageMarkupBox(
                                            id = "m_${System.nanoTime()}",
                                            pageIndex = pageIndex,
                                            kind = currentKind,
                                            normLeft = left,
                                            normTop = top,
                                            normRight = right,
                                            normBottom = bottom,
                                            highlightArgb = currentHighlight.argb
                                        )
                                    }
                                }
                                dragStartNorm = null
                                dragCurrentNorm = null
                            },
                            onDragCancel = {
                                dragStartNorm = null
                                dragCurrentNorm = null
                            }
                        )
                    }
            ) {
                if (previewError != null) {
                    Text(
                        text = previewError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.align(Alignment.Center).padding(16.dp)
                    )
                } else if (bmp == null) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                } else {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Page preview for redaction and highlight",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    currentPageBoxes.forEach { box ->
                        val rectTopLeft = Offset(box.normLeft * size.width, box.normTop * size.height)
                        val rectSize = Size(
                            (box.normRight - box.normLeft) * size.width,
                            (box.normBottom - box.normTop) * size.height
                        )
                        if (box.kind == MarkupKind.BLACKOUT) {
                            drawRect(color = Color.Black, topLeft = rectTopLeft, size = rectSize)
                            drawRect(
                                color = Color(0xFFC83E2B),
                                topLeft = rectTopLeft,
                                size = rectSize,
                                style = Stroke(width = 3f)
                            )
                        } else {
                            drawRect(color = Color(box.highlightArgb), topLeft = rectTopLeft, size = rectSize)
                        }
                    }

                    val s = dragStartNorm
                    val e = dragCurrentNorm
                    if (s != null && e != null) {
                        val l = minOf(s.x, e.x) * size.width
                        val t = minOf(s.y, e.y) * size.height
                        val r = maxOf(s.x, e.x) * size.width
                        val b = maxOf(s.y, e.y) * size.height
                        val previewColor = if (activeKind == MarkupKind.BLACKOUT) {
                            Color.Black.copy(alpha = 0.72f)
                        } else {
                            Color(activeHighlight.argb)
                        }
                        drawRect(
                            color = previewColor,
                            topLeft = Offset(l, t),
                            size = Size(r - l, b - t)
                        )
                    }
                }
            }

            OutlinedTextField(
                value = outputTitle,
                onValueChange = { outputTitle = it },
                label = { Text("Output Document Title") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(24.dp))
        }
    }
}
