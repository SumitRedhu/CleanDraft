package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.pdf.MarkdownFontStyle
import com.example.pdf.MarkdownPaperSize
import com.example.pdf.MarkdownPdfOptions
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun MarkdownToPdfDialog(
    initialTitle: String,
    initialContent: String,
    onImportFileClick: () -> Unit,
    onDismiss: () -> Unit,
    onConvert: (title: String, content: String, options: MarkdownPdfOptions) -> Unit
) {
    var title by rememberSaveable(initialTitle) { mutableStateOf(initialTitle.ifBlank { "CleanDraft_Note" }) }
    var content by rememberSaveable(initialContent) { mutableStateOf(initialContent) }
    var paperSize by rememberSaveable { mutableStateOf(MarkdownPaperSize.A4) }
    var fontStyle by rememberSaveable { mutableStateOf(MarkdownFontStyle.SANS) }
    var includePageNumbers by rememberSaveable { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Markdown / TXT to Clean PDF") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Typesets Markdown (# headings, **bold**, *italic*, lists, > quotes, ```code```) or plain text locally with zero PDF metadata.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onImportFileClick,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("import_markdown_file_button")
                    ) {
                        Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import .md/.txt")
                    }
                    TextButton(
                        onClick = {
                            if (title.isBlank() || title == "CleanDraft_Note") {
                                title = "Project_Brief"
                            }
                            content = SAMPLE_MARKDOWN
                        }
                    ) {
                        Icon(Icons.Outlined.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sample")
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Document Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Markdown or Plain Text") },
                    placeholder = { Text("# Title\n\nWrite or paste **Markdown** here...") },
                    textStyle = TextStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    ),
                    minLines = 5,
                    maxLines = 8,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("markdown_content_input")
                )

                Text("Typography", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MarkdownFontStyle.entries.forEach { style ->
                        FilterChip(
                            selected = fontStyle == style,
                            onClick = { fontStyle = style },
                            label = { Text(style.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MarkdownPaperSize.entries.forEach { size ->
                            FilterChip(
                                selected = paperSize == size,
                                onClick = { paperSize = size },
                                label = { Text(size.label) }
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("Page #", style = MaterialTheme.typography.labelMedium)
                        Switch(
                            checked = includePageNumbers,
                            onCheckedChange = { includePageNumbers = it }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConvert(
                        title,
                        content,
                        MarkdownPdfOptions(
                            paperSize = paperSize,
                            fontStyle = fontStyle,
                            includePageNumbers = includePageNumbers
                        )
                    )
                },
                enabled = content.isNotBlank(),
                modifier = Modifier.testTag("convert_markdown_pdf_button")
            ) {
                Text("Create PDF")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private val SAMPLE_MARKDOWN = """
# Offline Privacy Specification

CleanDraft converts **Markdown** and plain `.txt` files directly on your device without uploading a single byte.

## Key Principles
- Zero internet permissions in the Android manifest
- Stripped *Author*, *Creator*, and XMP metadata blocks
- Crisp multi-page typography for A4 and Letter

> Privacy should be the default output, not an afterthought.

---

### Checksum Example
```
sha256sum CleanDraft_Note.pdf
status: offline-verified
```
""".trimIndent()
