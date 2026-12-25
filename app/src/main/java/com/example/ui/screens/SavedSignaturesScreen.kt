package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.pdf.SignatureStroke
import com.example.pdf.SignatureStrokeCodec
import com.example.ui.CleanDraftUiState
import com.example.ui.CleanDraftViewModel
import com.example.ui.components.SignatureDrawCanvas
import com.example.ui.components.SignaturePreviewBox

@Composable
fun SavedSignaturesScreen(
    uiState: CleanDraftUiState,
    viewModel: CleanDraftViewModel,
    modifier: Modifier = Modifier
) {
    val strokesSaver = remember {
        Saver<List<SignatureStroke>, String>(
            save = { SignatureStrokeCodec.encodeStrokes(it) },
            restore = { SignatureStrokeCodec.decodeStrokes(it) }
        )
    }
    var strokes by rememberSaveable(stateSaver = strokesSaver) { mutableStateOf(emptyList()) }
    var selectedColorArgb by rememberSaveable { mutableLongStateOf(0xFF15181EL) }
    var strokeWidthFactor by rememberSaveable { mutableFloatStateOf(0.012f) }
    var label by rememberSaveable { mutableStateOf("") }

    val inkOptions = listOf(
        "Obsidian" to 0xFF15181EL,
        "Cobalt" to 0xFF1E40AFL,
        "Vermilion" to 0xFFC83E2BL
    )

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Saved Signatures",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = "Draw crisp vector signatures stored locally in Room as resolution-independent stroke paths.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.large)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "New Signature Pad",
                            style = MaterialTheme.typography.titleMedium
                        )

                        SignatureDrawCanvas(
                            strokes = strokes,
                            onStrokesChanged = { strokes = it },
                            inkColor = Color(selectedColorArgb),
                            strokeWidthFactor = strokeWidthFactor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(185.dp)
                                .testTag("signature_pad_canvas")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                inkOptions.forEach { (name, argb) ->
                                    val isSelected = selectedColorArgb == argb
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .semantics {
                                                contentDescription = "$name ink color"
                                                selected = isSelected
                                            }
                                            .clickable(role = Role.RadioButton) { selectedColorArgb = argb },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(Color(argb))
                                                .border(
                                                    width = if (isSelected) 3.dp else 1.dp,
                                                    color = if (isSelected) MaterialTheme.colorScheme.primary else Color.LightGray,
                                                    shape = CircleShape
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = { if (strokes.isNotEmpty()) strokes = strokes.dropLast(1) },
                                    enabled = strokes.isNotEmpty()
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo stroke", modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Undo")
                                }
                                OutlinedButton(
                                    onClick = { strokes = emptyList() },
                                    enabled = strokes.isNotEmpty()
                                ) {
                                    Icon(Icons.Rounded.Clear, contentDescription = "Clear pad", modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Clear")
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Pen Weight", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(88.dp))
                            Slider(
                                value = strokeWidthFactor,
                                onValueChange = { strokeWidthFactor = it },
                                valueRange = 0.006f..0.024f,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        OutlinedTextField(
                            value = label,
                            onValueChange = { label = it },
                            label = { Text("Signature Label (e.g. Full Name, Initials)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = {
                                viewModel.saveSignatureTemplate(
                                    label = label.ifBlank { "My Signature" },
                                    strokes = strokes,
                                    colorArgb = selectedColorArgb,
                                    strokeWidthFactor = strokeWidthFactor
                                )
                                strokes = emptyList()
                                label = ""
                            },
                            enabled = strokes.isNotEmpty(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("save_signature_button")
                        ) {
                            Text("Save Signature")
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Saved Signatures (${uiState.signatures.size})",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            if (uiState.signatures.isEmpty()) {
                item {
                    Text(
                        text = "No saved signatures yet. Draw above and tap Save so you can reuse your signature on any PDF.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(uiState.signatures, key = { it.id }) { sig ->
                    val decoded = remember(sig.strokesJson) { SignatureStrokeCodec.decodeStrokes(sig.strokesJson) }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(120.dp)
                                    .height(54.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(Color.White)
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
                            ) {
                                SignaturePreviewBox(
                                    strokes = decoded,
                                    inkColor = Color(sig.colorArgb),
                                    strokeWidthFactor = sig.strokeWidthFactor,
                                    modifier = Modifier.fillMaxSize().padding(4.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(sig.label, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Added ${formatShortDate(sig.createdAt)} • Vector JSON",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { viewModel.deleteSignatureTemplate(sig.id) }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete signature")
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(72.dp)) }
        }
    }
}
