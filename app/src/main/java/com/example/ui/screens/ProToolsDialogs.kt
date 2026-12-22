package com.example.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.DocumentEntity
import com.example.pdf.CompressionPreset
import com.example.pdf.ExportImageFormat
import com.example.pdf.ExportImageResolution
import com.example.pdf.PageNumberPosition
import com.example.pdf.PdfFormFieldSpec
import com.example.pdf.PdfFormFieldType
import com.example.pdf.PdfFormFillValue
import com.example.pdf.PdfMetadataInfo
import com.example.pdf.PrivacyAuditSummary
import com.example.pdf.RedactionVerificationResult
import com.example.pdf.StampConfig
import com.example.ui.CleanDraftViewModel
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WatermarkAndNumbersDialog(
    document: DocumentEntity,
    onDismiss: () -> Unit,
    onApply: (StampConfig, String) -> Unit
) {
    var watermarkText by remember { mutableStateOf("CONFIDENTIAL") }
    var opacity by remember { mutableFloatStateOf(0.22f) }
    var angle by remember { mutableFloatStateOf(38f) }
    var addPageNumbers by remember { mutableStateOf(true) }
    var position by remember { mutableStateOf(PageNumberPosition.BOTTOM_CENTER) }
    var startNum by remember { mutableIntStateOf(1) }
    var outputTitle by remember(document.id) { mutableStateOf("${document.title}_Stamped") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Watermark & Page Numbers") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = watermarkText,
                    onValueChange = { watermarkText = it },
                    label = { Text("Diagonal Watermark (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (watermarkText.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Opacity", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(64.dp))
                        Slider(
                            value = opacity,
                            onValueChange = { opacity = it },
                            valueRange = 0.08f..0.55f,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Angle", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(64.dp))
                        Slider(
                            value = angle,
                            onValueChange = { angle = it },
                            valueRange = -45f..60f,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Stamp Page Numbers", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = addPageNumbers, onCheckedChange = { addPageNumbers = it })
                }

                if (addPageNumbers) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        PageNumberPosition.entries.forEach { pos ->
                            FilterChip(
                                selected = position == pos,
                                onClick = { position = pos },
                                label = { Text(pos.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Start at page:", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { if (startNum > 1) startNum-- }) { Text("-") }
                        Text("$startNum", style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = { startNum++ }) { Text("+") }
                    }
                }

                OutlinedTextField(
                    value = outputTitle,
                    onValueChange = { outputTitle = it },
                    label = { Text("Output Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onApply(
                        StampConfig(
                            watermarkText = watermarkText,
                            watermarkOpacity = opacity,
                            watermarkAngleDeg = angle,
                            addPageNumbers = addPageNumbers,
                            pageNumberPosition = position,
                            startNumber = startNum
                        ),
                        outputTitle
                    )
                },
                enabled = watermarkText.isNotBlank() || addPageNumbers
            ) {
                Text("Stamp PDF")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun CompressPdfDialog(
    document: DocumentEntity,
    onDismiss: () -> Unit,
    onCompress: (CompressionPreset, String) -> Unit
) {
    var selectedPreset by remember { mutableStateOf(CompressionPreset.BALANCED) }
    var outputTitle by remember(document.id) { mutableStateOf("${document.title}_Compressed") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Smart PDF Compression") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Current file size: ${formatSize(document.fileSizeBytes)}. Recompresses embedded images while preserving vector text.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                CompressionPreset.entries.forEach { preset ->
                    val selected = selectedPreset == preset
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                        else MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant,
                                MaterialTheme.shapes.small
                            )
                            .clip(MaterialTheme.shapes.small)
                            .clickable { selectedPreset = preset }
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = selected, onClick = { selectedPreset = preset })
                            Spacer(Modifier.width(6.dp))
                            Column {
                                Text(preset.label, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    preset.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = outputTitle,
                    onValueChange = { outputTitle = it },
                    label = { Text("Output Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onCompress(selectedPreset, outputTitle) }) {
                Text("Compress")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun MetadataInspectorDialog(
    document: DocumentEntity,
    viewModel: CleanDraftViewModel,
    hasSessionPassword: Boolean = false,
    onDismiss: () -> Unit,
    onScrubSave: (outputTitle: String, preserveDates: Boolean, stripScriptsAndLinks: Boolean) -> Unit
) {
    var loading by remember(document.id) { mutableStateOf(true) }
    var info by remember(document.id) { mutableStateOf<PdfMetadataInfo?>(null) }
    var errorText by remember(document.id) { mutableStateOf<String?>(null) }
    var preserveDates by remember { mutableStateOf(false) }
    var stripScriptsAndLinks by remember { mutableStateOf(true) }
    var outputTitle by remember(document.id) { mutableStateOf("${document.title}_Clean") }

    LaunchedEffect(document.id) {
        loading = true
        val res = viewModel.inspectDocumentMetadata(document)
        loading = false
        res.onSuccess { info = it }.onFailure { errorText = it.message }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("PDF Privacy & Security Inspector") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (loading) {
                    CircularProgressIndicator()
                } else if (errorText != null) {
                    Text(errorText!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                } else {
                    val m = info!!
                    Text(
                        text = when {
                            m.hasActiveRisks -> "Embedded actions, links, scripts, or form fields detected alongside metadata. Sanitize before sharing untrusted PDFs."
                            m.hasIdentifyingFields -> "Identifying metadata detected. Stripping protects privacy, though it removes author credits and original timestamps."
                            else -> "No author tags, XMP blocks, JavaScript, or interactive actions detected."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            MetadataRow("Title", m.title)
                            MetadataRow("Author", m.author)
                            MetadataRow("Creator", m.creator)
                            MetadataRow("Producer", m.producer)
                            MetadataRow("Keywords", m.keywords)
                            MetadataRow("Created", m.creationDate)
                            MetadataRow("Modified", m.modDate)
                            MetadataRow("XMP Block", if (m.hasXmpMetadata) "Present" else "None")
                            MetadataRow("JavaScript", if (m.hasJavaScript) "Detected" else "None")
                            MetadataRow("Auto Actions", if (m.hasOpenOrAdditionalActions) "Present" else "None")
                            MetadataRow("Links / Annots", "${m.annotationAndLinkCount}")
                            MetadataRow("Form Fields", "${m.formFieldCount}")
                            MetadataRow("Bookmarks", if (m.hasBookmarks) "Preserved" else "None")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Strip scripts, forms & tracking links",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = stripScriptsAndLinks,
                            onCheckedChange = { stripScriptsAndLinks = it }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Keep creation/mod dates (legal trail)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Switch(checked = preserveDates, onCheckedChange = { preserveDates = it })
                    }

                    OutlinedTextField(
                        value = outputTitle,
                        onValueChange = { outputTitle = it },
                        label = { Text("Clean Copy Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onScrubSave(outputTitle, preserveDates, stripScriptsAndLinks) },
                enabled = !loading && errorText == null && (!document.isEncrypted || hasSessionPassword)
            ) {
                Text("Sanitize & Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun MetadataRow(key: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            text = key,
            fontFamily = JetBrainsMonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value.ifBlank { "—" },
            fontFamily = JetBrainsMonoFontFamily,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
fun ExportImagesDialog(
    document: DocumentEntity,
    currentPageIndex: Int,
    totalPages: Int,
    onDismiss: () -> Unit,
    onExportSave: (pageIndices: List<Int>, format: ExportImageFormat, widthPx: Int) -> Unit,
    onExportShare: (pageIndices: List<Int>, format: ExportImageFormat, widthPx: Int) -> Unit
) {
    var exportAllPages by remember { mutableStateOf(false) }
    var selectedFormat by remember { mutableStateOf(ExportImageFormat.PNG) }
    var selectedResolution by remember { mutableStateOf(ExportImageResolution.HIGH) }

    val targetIndices = remember(exportAllPages, currentPageIndex, totalPages) {
        if (exportAllPages && totalPages > 1) {
            (0 until totalPages).toList()
        } else {
            listOf(currentPageIndex.coerceIn(0, (totalPages - 1).coerceAtLeast(0)))
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export Clean Images") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Renders pages freshly on-device with zero EXIF, GPS, camera tags, or hidden PDF metadata.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text("Pages", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !exportAllPages,
                        onClick = { exportAllPages = false },
                        label = { Text("Page ${currentPageIndex + 1} (.${selectedFormat.extension})") }
                    )
                    if (totalPages > 1) {
                        FilterChip(
                            selected = exportAllPages,
                            onClick = { exportAllPages = true },
                            label = { Text("All $totalPages Pages (.zip)") }
                        )
                    }
                }

                Text("Format", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExportImageFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = selectedFormat == fmt,
                            onClick = { selectedFormat = fmt },
                            label = { Text(fmt.label) }
                        )
                    }
                }

                Text("Resolution", style = MaterialTheme.typography.labelMedium)
                ExportImageResolution.entries.forEach { res ->
                    val selected = selectedResolution == res
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                        else MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant,
                                MaterialTheme.shapes.small
                            )
                            .clip(MaterialTheme.shapes.small)
                            .clickable { selectedResolution = res }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = selected, onClick = { selectedResolution = res })
                            Spacer(Modifier.width(6.dp))
                            Column {
                                Text(res.label, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    res.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = {
                        onExportShare(targetIndices, selectedFormat, selectedResolution.widthPx)
                    }
                ) {
                    Text("Share")
                }
                Button(
                    onClick = {
                        onExportSave(targetIndices, selectedFormat, selectedResolution.widthPx)
                    }
                ) {
                    Text(if (targetIndices.size > 1) "Save ZIP" else "Save ${selectedFormat.name}")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun PdfFormFillerDialog(
    document: DocumentEntity,
    viewModel: CleanDraftViewModel,
    onDismiss: () -> Unit,
    onSaveFilled: (values: List<PdfFormFillValue>, flattenForm: Boolean, outputTitle: String) -> Unit
) {
    var loading by remember(document.id) { mutableStateOf(true) }
    var fields by remember(document.id) { mutableStateOf<List<PdfFormFieldSpec>>(emptyList()) }
    var errorText by remember(document.id) { mutableStateOf<String?>(null) }
    var flattenForm by remember(document.id) { mutableStateOf(false) }
    var outputTitle by remember(document.id) { mutableStateOf("${document.title}_Filled") }

    val textValues = remember(document.id) { mutableStateMapOf<String, String>() }
    val checkValues = remember(document.id) { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(document.id) {
        loading = true
        val res = viewModel.inspectAcroFormFields(document)
        loading = false
        res.onSuccess { list ->
            fields = list
            list.forEach { spec ->
                textValues[spec.fullyQualifiedName] = spec.currentValue
                checkValues[spec.fullyQualifiedName] = spec.isChecked
            }
        }.onFailure { errorText = it.message ?: "Unable to read PDF form fields." }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Fill PDF Form Fields") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when {
                    loading -> CircularProgressIndicator()
                    errorText != null -> Text(
                        text = errorText!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                    fields.isEmpty() -> Text(
                        text = "No interactive AcroForm fields were found in this PDF. Use Sign or Markup/Redact to fill flat documents.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    else -> {
                        Text(
                            text = "${fields.size} interactive field(s) detected on-device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        fields.forEach { spec ->
                            when (spec.type) {
                                PdfFormFieldType.CHECKBOX -> {
                                    val checked = checkValues[spec.fullyQualifiedName] ?: spec.isChecked
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(MaterialTheme.shapes.small)
                                            .clickable(enabled = !spec.isReadOnly) {
                                                checkValues[spec.fullyQualifiedName] = !checked
                                            }
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = spec.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Checkbox(
                                            checked = checked,
                                            enabled = !spec.isReadOnly,
                                            onCheckedChange = { checkValues[spec.fullyQualifiedName] = it }
                                        )
                                    }
                                }
                                PdfFormFieldType.CHOICE -> {
                                    val selected = textValues[spec.fullyQualifiedName] ?: spec.currentValue
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(spec.label, style = MaterialTheme.typography.labelMedium)
                                        if (spec.options.isNotEmpty()) {
                                            spec.options.forEach { option ->
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(MaterialTheme.shapes.small)
                                                        .clickable(enabled = !spec.isReadOnly) {
                                                            textValues[spec.fullyQualifiedName] = option
                                                        }
                                                        .padding(vertical = 2.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    RadioButton(
                                                        selected = selected == option,
                                                        enabled = !spec.isReadOnly,
                                                        onClick = { textValues[spec.fullyQualifiedName] = option }
                                                    )
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(option, style = MaterialTheme.typography.bodySmall)
                                                }
                                            }
                                        } else {
                                            OutlinedTextField(
                                                value = selected,
                                                onValueChange = { textValues[spec.fullyQualifiedName] = it },
                                                enabled = !spec.isReadOnly,
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                                PdfFormFieldType.TEXT -> {
                                    val value = textValues[spec.fullyQualifiedName] ?: spec.currentValue
                                    OutlinedTextField(
                                        value = value,
                                        onValueChange = { textValues[spec.fullyQualifiedName] = it },
                                        label = { Text(spec.label) },
                                        enabled = !spec.isReadOnly,
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Flatten form (lock filled values permanently)",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = flattenForm,
                                onCheckedChange = { flattenForm = it },
                                modifier = Modifier.testTag("flatten_form_switch")
                            )
                        }

                        OutlinedTextField(
                            value = outputTitle,
                            onValueChange = { outputTitle = it },
                            label = { Text("Output Title") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val values = fields.map { spec ->
                        PdfFormFillValue(
                            fullyQualifiedName = spec.fullyQualifiedName,
                            textValue = textValues[spec.fullyQualifiedName] ?: spec.currentValue,
                            isChecked = checkValues[spec.fullyQualifiedName] ?: spec.isChecked
                        )
                    }
                    onSaveFilled(values, flattenForm, outputTitle)
                },
                enabled = !loading && errorText == null && fields.isNotEmpty(),
                modifier = Modifier.testTag("save_filled_form_button")
            ) {
                Text("Save Filled PDF")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun PrivacyAuditSummaryDialog(
    audit: PrivacyAuditSummary,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sanitization Audit Report") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Saved clean copy \"${audit.outputTitle}.pdf\" on-device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        MetadataRow("Metadata Fields", "${audit.metadataFieldsRemoved} stripped")
                        MetadataRow(
                            "XMP Metadata",
                            when {
                                audit.xmpRemoved -> "Present -> Stripped"
                                audit.after.hasXmpMetadata -> "Preserved"
                                else -> "Clean (None)"
                            }
                        )
                        MetadataRow(
                            "Scripts / Actions",
                            if (audit.actionsOrJsRemoved) "Active -> Removed"
                            else if (audit.after.hasJavaScript || audit.after.hasOpenOrAdditionalActions) "Kept"
                            else "Clean (None)"
                        )
                        MetadataRow(
                            "Links / Annots",
                            "${audit.before.annotationAndLinkCount} -> ${audit.after.annotationAndLinkCount}"
                        )
                        MetadataRow(
                            "Form Fields",
                            "${audit.before.formFieldCount} -> ${audit.after.formFieldCount}"
                        )
                        MetadataRow(
                            "Dates",
                            if (audit.preservedDates) "Kept (Legal trail)" else "Scrubbed"
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.testTag("dismiss_privacy_audit_button")
            ) {
                Text("Done")
            }
        }
    )
}

@Composable
fun RedactionVerificationDialog(
    verification: RedactionVerificationResult,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (verification.verifiedZeroRecoverableText) {
                    "Redaction Verified"
                } else {
                    "Redaction Saved — Check Summary"
                }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (verification.verifiedZeroRecoverableText) {
                        "Verified: 0 recoverable text fragments remain on ${verification.redactedPagesCount} blackout-flattened page(s) in \"${verification.outputTitle}.pdf\"."
                    } else {
                        "Saved \"${verification.outputTitle}.pdf\". Re-check unredacted text extraction summary below."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (verification.verifiedZeroRecoverableText) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        MetadataRow("Redacted Pages", "${verification.redactedPagesCount} flattened")
                        MetadataRow(
                            "Recoverable Text",
                            "${verification.redactedPagesRecoverableChars} chars"
                        )
                        if (verification.highlightOnlyPagesCount > 0) {
                            MetadataRow(
                                "Highlight Pages",
                                "${verification.highlightOnlyPagesCount} (vector kept)"
                            )
                        }
                        MetadataRow(
                            "Other Pages PII",
                            if (verification.remainingPiiLinesOnUnredactedPages == 0) {
                                "0 lines detected"
                            } else {
                                "${verification.remainingPiiLinesOnUnredactedPages} (${verification.remainingPiiCategories.joinToString()})"
                            }
                        )
                    }
                }
                if (verification.remainingPiiLinesOnUnredactedPages > 0) {
                    Text(
                        text = "Tip: Additional PII patterns were found on untouched pages. Review before sharing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.testTag("dismiss_redaction_verification_button")
            ) {
                Text("Done")
            }
        }
    )
}
