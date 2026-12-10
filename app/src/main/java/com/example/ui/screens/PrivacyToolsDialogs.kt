package com.example.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.example.pdf.ExportImageFormat
import com.example.pdf.PhotoPrivacyInspection
import com.example.pdf.ScanFilterMode
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun ScanFilterOptionsDialog(
    imageCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (title: String, filterMode: ScanFilterMode) -> Unit
) {
    var title by remember { mutableStateOf("Scanned_Document") }
    var selectedMode by remember { mutableStateOf(ScanFilterMode.DOCUMENT_CRISP) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scan $imageCount Photo(s) to PDF") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "All GPS, camera serials, and EXIF blocks are stripped automatically before building your PDF.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("PDF Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Document Filter", style = MaterialTheme.typography.labelMedium)
                ScanFilterMode.entries.forEach { mode ->
                    val selected = selectedMode == mode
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
                            .clickable { selectedMode = mode }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = selected, onClick = { selectedMode = mode })
                            Spacer(Modifier.width(6.dp))
                            Column {
                                Text(mode.label, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    mode.description,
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
            Button(onClick = { onConfirm(title, selectedMode) }) {
                Text("Create Clean PDF")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun PhotoExifScrubberDialog(
    inspections: List<PhotoPrivacyInspection>,
    onDismiss: () -> Unit,
    onSaveClean: (ExportImageFormat) -> Unit,
    onShareClean: (ExportImageFormat) -> Unit
) {
    var selectedFormat by remember { mutableStateOf(ExportImageFormat.JPG) }
    val withMarkersCount = inspections.count { it.hasExifOrXmpHeader }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Photo EXIF & GPS Scrubber") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    if (withMarkersCount > 0) {
                        "Detected EXIF/XMP metadata headers in $withMarkersCount of ${inspections.size} photo(s). Re-encoding creates fresh pixel-only images with zero GPS, device model, or capture timestamps."
                    } else {
                        "Re-encodes ${inspections.size} selected photo(s) cleanly on-device to guarantee zero EXIF, GPS, or XMP tracking tags."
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
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        inspections.take(6).forEach { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = item.displayName.take(22),
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    text = "${item.widthPx}x${item.heightPx} • ${if (item.hasExifOrXmpHeader) "EXIF found" else "Clean"}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.hasExifOrXmpHeader) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
                                )
                            }
                        }
                        if (inspections.size > 6) {
                            Text(
                                text = "+ ${inspections.size - 6} more photo(s)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Text("Clean Output Format", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExportImageFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = selectedFormat == fmt,
                            onClick = { selectedFormat = fmt },
                            label = { Text(fmt.label) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onShareClean(selectedFormat) }) {
                    Text("Share")
                }
                Button(onClick = { onSaveClean(selectedFormat) }) {
                    Text(if (inspections.size > 1) "Save ZIP" else "Save Clean")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun IncomingImagesChoiceDialog(
    imageCount: Int,
    onDismiss: () -> Unit,
    onScrubExif: () -> Unit,
    onConvertToPdf: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$imageCount Image(s) Opened in CleanDraft") },
        text = {
            Text(
                "Choose whether to strip hidden EXIF/GPS metadata as clean photos, or combine them into a new PDF.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onScrubExif) {
                    Text("Strip EXIF")
                }
                Button(onClick = onConvertToPdf) {
                    Text("Make PDF")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
