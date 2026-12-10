package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Slider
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.data.local.DocumentEntity
import com.example.pdf.SignatureStroke
import com.example.pdf.SignatureStrokeCodec
import com.example.ui.CleanDraftUiState
import com.example.ui.CleanDraftViewModel
import com.example.ui.ViewerPagePreviewState
import com.example.ui.components.SignatureDrawCanvas
import com.example.ui.components.SignaturePreviewBox
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignDocumentScreen(
    document: DocumentEntity,
    uiState: CleanDraftUiState,
    viewModel: CleanDraftViewModel,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val pageCount = document.pageCount.coerceAtLeast(1)
    var pageIndex by rememberSaveable(document.id) { mutableIntStateOf((pageCount - 1).coerceAtLeast(0)) }
    var pageBitmap by remember(document.id) { mutableStateOf<Bitmap?>(null) }
    var previewError by remember(document.id, pageIndex) { mutableStateOf<String?>(null) }

    val strokesSaver = remember {
        Saver<List<SignatureStroke>, String>(
            save = { SignatureStrokeCodec.encodeStrokes(it) },
            restore = { SignatureStrokeCodec.decodeStrokes(it) }
        )
    }
    var activeStrokes by rememberSaveable(document.id, stateSaver = strokesSaver) { mutableStateOf(emptyList()) }
    var activeColorArgb by rememberSaveable(document.id) { mutableLongStateOf(0xFF15181EL) }
    var activeStrokeWidth by rememberSaveable(document.id) { mutableFloatStateOf(0.012f) }
    var selectedSigId by rememberSaveable(document.id) { mutableStateOf<Long?>(null) }

    var normCenterX by rememberSaveable(document.id) { mutableFloatStateOf(0.62f) }
    var normCenterY by rememberSaveable(document.id) { mutableFloatStateOf(0.76f) }
    var normWidth by rememberSaveable(document.id) { mutableFloatStateOf(0.32f) }

    var includeAuditStamp by rememberSaveable(document.id) { mutableStateOf(true) }
    var signerName by rememberSaveable(document.id) { mutableStateOf("") }
    var customAnnotation by rememberSaveable(document.id) { mutableStateOf("") }
    var outputTitle by rememberSaveable(document.id) { mutableStateOf("${document.title}_Signed") }
    var showQuickDrawDialog by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.signatures) {
        if (activeStrokes.isEmpty() && uiState.signatures.isNotEmpty()) {
            val first = uiState.signatures.first()
            selectedSigId = first.id
            activeStrokes = SignatureStrokeCodec.decodeStrokes(first.strokesJson)
            activeColorArgb = first.colorArgb
            activeStrokeWidth = first.strokeWidthFactor
        }
    }

    val activePassword = uiState.unlockedPasswords[document.id]
    LaunchedEffect(document.id, document.updatedAt, pageIndex, activePassword) {
        pageBitmap = null
        previewError = null
        when (val res = viewModel.renderPage(document, pageIndex, targetWidthPx = 1080)) {
            is ViewerPagePreviewState.Ready -> pageBitmap = res.bitmap
            is ViewerPagePreviewState.Error -> previewError = res.message
            ViewerPagePreviewState.Locked -> previewError = "Unlock PDF in viewer to preview this page."
            ViewerPagePreviewState.Loading -> Unit
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Sign & Stamp PDF", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Tap or drag on page to place signature",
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
                        viewModel.applySignatureToDocument(
                            document = document,
                            pageIndex = pageIndex,
                            strokes = activeStrokes,
                            colorArgb = activeColorArgb.toInt(),
                            strokeWidthFactor = activeStrokeWidth,
                            normCenterX = normCenterX,
                            normCenterY = normCenterY,
                            normWidth = normWidth,
                            includeAuditStamp = includeAuditStamp,
                            signerName = signerName,
                            customAnnotation = customAnnotation,
                            outputTitle = outputTitle
                        )
                    },
                    enabled = activeStrokes.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .testTag("apply_signature_button")
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (activeStrokes.isEmpty()) "Draw or Select a Signature First"
                        else "Embed Signature on Page ${pageIndex + 1}"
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Signature Picker Row
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                item {
                    OutlinedButton(onClick = { showQuickDrawDialog = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Draw Signature")
                    }
                }
                items(uiState.signatures, key = { it.id }) { sig ->
                    FilterChip(
                        selected = selectedSigId == sig.id,
                        onClick = {
                            selectedSigId = sig.id
                            activeStrokes = SignatureStrokeCodec.decodeStrokes(sig.strokesJson)
                            activeColorArgb = sig.colorArgb
                            activeStrokeWidth = sig.strokeWidthFactor
                        },
                        label = { Text(sig.label) }
                    )
                }
            }

            // Page Switcher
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

            // Interactive Page Canvas
            val bmp = pageBitmap
            val aspect = if (bmp != null) bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f) else 0.77f
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect)
                    .clip(MaterialTheme.shapes.small)
                    .background(Color.White)
                    .border(1.5.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
                    .pointerInput(Unit) {
                        detectTapGestures { pos ->
                            normCenterX = (pos.x / size.width.toFloat()).coerceIn(0.1f, 0.9f)
                            normCenterY = (pos.y / size.height.toFloat()).coerceIn(0.1f, 0.9f)
                        }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            normCenterX = (normCenterX + dragAmount.x / size.width.toFloat()).coerceIn(0.1f, 0.9f)
                            normCenterY = (normCenterY + dragAmount.y / size.height.toFloat()).coerceIn(0.1f, 0.9f)
                        }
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
                        contentDescription = "Signing page preview",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (activeStrokes.isNotEmpty()) {
                    val density = LocalDensity.current
                    val boxWidthPx = with(density) { maxWidth.toPx() }
                    val boxHeightPx = with(density) { maxHeight.toPx() }
                    val overlayW = maxWidth * normWidth
                    val overlayH = overlayW * (300f / 720f)
                    val offsetX = (normCenterX * boxWidthPx - with(density) { overlayW.toPx() } / 2f).roundToInt()
                    val offsetY = (normCenterY * boxHeightPx - with(density) { overlayH.toPx() } / 2f).roundToInt()

                    Box(
                        modifier = Modifier
                            .offset { IntOffset(offsetX, offsetY) }
                            .width(overlayW)
                            .height(overlayH)
                            .border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.06f), RoundedCornerShape(6.dp))
                            .padding(2.dp)
                    ) {
                        SignaturePreviewBox(
                            strokes = activeStrokes,
                            inkColor = Color(activeColorArgb),
                            strokeWidthFactor = activeStrokeWidth,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sig Size", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(68.dp))
                Slider(
                    value = normWidth,
                    onValueChange = { normWidth = it },
                    valueRange = 0.16f..0.55f,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Include Signer Date & Audit Stamp", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = includeAuditStamp, onCheckedChange = { includeAuditStamp = it })
            }

            OutlinedTextField(
                value = signerName,
                onValueChange = { signerName = it },
                label = { Text("Signer Name (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = customAnnotation,
                onValueChange = { customAnnotation = it },
                label = { Text("Title / Note Stamp (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = outputTitle,
                onValueChange = { outputTitle = it },
                label = { Text("Signed Document Title") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    if (showQuickDrawDialog) {
        var tempStrokes by remember { mutableStateOf<List<SignatureStroke>>(emptyList()) }
        var tempColor by remember { mutableLongStateOf(0xFF15181EL) }
        var saveTemplate by remember { mutableStateOf(true) }
        var tempLabel by remember { mutableStateOf("Quick Signature") }

        AlertDialog(
            onDismissRequest = { showQuickDrawDialog = false },
            title = { Text("Draw Signature") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SignatureDrawCanvas(
                        strokes = tempStrokes,
                        onStrokesChanged = { tempStrokes = it },
                        inkColor = Color(tempColor),
                        strokeWidthFactor = 0.012f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(170.dp)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(
                            "Obsidian" to 0xFF15181EL,
                            "Cobalt" to 0xFF1E40AFL,
                            "Vermilion" to 0xFFC83E2BL
                        ).forEach { (name, argb) ->
                            val isSelected = tempColor == argb
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .semantics {
                                        contentDescription = "$name ink color"
                                        selected = isSelected
                                    }
                                    .clickable(role = Role.RadioButton) { tempColor = argb },
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    color = Color(argb),
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .border(
                                            width = if (isSelected) 2.5.dp else 1.dp,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.LightGray,
                                            shape = CircleShape
                                        )
                                ) {}
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { tempStrokes = emptyList() }) { Text("Clear") }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Save for Future Documents", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = saveTemplate, onCheckedChange = { saveTemplate = it })
                    }
                    if (saveTemplate) {
                        OutlinedTextField(
                            value = tempLabel,
                            onValueChange = { tempLabel = it },
                            label = { Text("Label") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        activeStrokes = tempStrokes
                        activeColorArgb = tempColor
                        activeStrokeWidth = 0.012f
                        selectedSigId = null
                        if (saveTemplate && tempStrokes.isNotEmpty()) {
                            viewModel.saveSignatureTemplate(tempLabel, tempStrokes, tempColor, 0.012f)
                        }
                        showQuickDrawDialog = false
                    },
                    enabled = tempStrokes.isNotEmpty()
                ) {
                    Text("Use Signature")
                }
            },
            dismissButton = {
                TextButton(onClick = { showQuickDrawDialog = false }) { Text("Cancel") }
            }
        )
    }
}
