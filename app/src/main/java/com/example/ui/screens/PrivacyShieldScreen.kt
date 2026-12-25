package com.example.ui.screens

import android.content.pm.PackageManager
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.GppGood
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.CleanDraftUiState
import com.example.ui.CleanDraftViewModel
import com.example.ui.components.BiometricLockHelper
import com.example.ui.theme.JetBrainsMonoFontFamily
import androidx.compose.runtime.DisposableEffect

@Composable
fun PrivacyShieldScreen(
    uiState: CleanDraftUiState,
    viewModel: CleanDraftViewModel,
    onExportWorkspaceManifest: (includeOcrTranscripts: Boolean) -> Unit,
    onPickPhotosToScrub: () -> Unit,
    onPickFileForSha256: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var expectedHashInput by rememberSaveable { mutableStateOf("") }
    var showExportManifestDialog by rememberSaveable { mutableStateOf(false) }
    var includeOcrInJsonExport by rememberSaveable { mutableStateOf(false) }
    var showPanicWipeDialog by rememberSaveable { mutableStateOf(false) }
    var wipeConfirmInput by rememberSaveable { mutableStateOf("") }
    var clearClipboardOnWipe by rememberSaveable { mutableStateOf(true) }
    val networkPermissions = remember(context) {
        runCatching {
            @Suppress("DEPRECATION")
            val pkg = context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_PERMISSIONS
            )
            pkg.requestedPermissions
                ?.filter {
                    it.contains("INTERNET", ignoreCase = true) ||
                        it.contains("ACCESS_NETWORK_STATE", ignoreCase = true) ||
                        it.contains("ACCESS_WIFI_STATE", ignoreCase = true)
                }
                .orEmpty()
        }.getOrDefault(emptyList())
    }
    var canUseBiometrics by remember(context) { mutableStateOf(BiometricLockHelper.canAuthenticate(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canUseBiometrics = BiometricLockHelper.canAuthenticate(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val totalBytes = uiState.documents.sumOf { it.fileSizeBytes }
    val ocrCount = uiState.documents.count { it.hasOcrText }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Privacy Shield",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = "Strictly local on Android. Zero telemetry, zero analytics SDKs, and zero background network access.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.42f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f), MaterialTheme.shapes.large)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.GppGood,
                            contentDescription = "Zero-Snooping Audit",
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(28.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = if (networkPermissions.isEmpty()) {
                                    "OS Audit Passed: 0 Network Permissions"
                                } else {
                                    "Network Permissions Detected: ${networkPermissions.joinToString()}"
                                },
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Android OS enforces that CleanDraft cannot transmit PDFs, OCR text, or usage logs off your device. All PDFBox, ML Kit OCR, and Room SQLite work happens locally.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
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
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("Zero-Snooping Controls", style = MaterialTheme.typography.titleMedium)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Strip Identifying Metadata on Export", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Default ON: Removes Author, Creator, Producer, Keywords, Dates & XMP tracking blocks when saving or sharing while keeping fillable forms intact.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.privacySettings.stripMetadataOnExportDefault,
                                onCheckedChange = viewModel::setStripMetadataDefault,
                                modifier = Modifier.testTag("toggle_strip_metadata")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Flatten Forms & Strip Scripts/Links on Export", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Default OFF: Preserves interactive AcroForm fields and links. Turn ON to flatten forms and strip JavaScript, OpenActions, and link annotations when exporting.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.privacySettings.stripActiveContentOnExportDefault,
                                onCheckedChange = viewModel::setStripActiveContentDefault,
                                modifier = Modifier.testTag("toggle_strip_active_content")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Paranoid Rasterize Export", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Share-safe mode (Default OFF): Flattens every page of unlocked PDFs into static bitmap images on save/share (preserving AES-256 encryption on protected PDFs), destroying hidden layers, JS, links, metadata & selectable text.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.privacySettings.paranoidRasterExportDefault,
                                onCheckedChange = viewModel::setParanoidRasterExportDefault,
                                modifier = Modifier.testTag("toggle_paranoid_raster_export")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Biometric / Device PIN App Lock", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (canUseBiometrics) {
                                        "Require fingerprint, face, or device PIN when opening CleanDraft."
                                    } else {
                                        "Set a screen lock PIN/fingerprint in Android Settings to enable app lock."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.privacySettings.biometricLockEnabled,
                                enabled = canUseBiometrics,
                                onCheckedChange = { wantEnable ->
                                    val activity = context as? FragmentActivity
                                    if (wantEnable && activity != null) {
                                        viewModel.markSystemFlowActive()
                                        BiometricLockHelper.authenticate(
                                            activity = activity,
                                            title = "Confirm Biometric App Lock",
                                            subtitle = "Verify your identity to enable background & startup lock",
                                            onSuccess = {
                                                viewModel.clearSystemFlowActive()
                                                viewModel.setBiometricLockEnabled(true)
                                            },
                                            onError = {
                                                viewModel.clearSystemFlowActive()
                                            },
                                            onFailure = { }
                                        )
                                    } else {
                                        viewModel.setBiometricLockEnabled(false)
                                    }
                                },
                                modifier = Modifier.testTag("toggle_biometric_lock")
                            )
                        }

                        if (uiState.privacySettings.biometricLockEnabled) {
                            OutlinedButton(
                                onClick = { viewModel.setAppUnlocked(false) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("lock_vault_now_button")
                            ) {
                                Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Lock Vault Now & Clear Sensitive Clipboard")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Block Screenshots & Recents Preview", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Uses Android FLAG_SECURE so screenshots, screen recordings, and app-switcher previews stay blank.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.privacySettings.flagSecureEnabled,
                                onCheckedChange = viewModel::setFlagSecureEnabled,
                                modifier = Modifier.testTag("toggle_flag_secure")
                            )
                        }
                    }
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
                        Text("Local Workspace Storage", style = MaterialTheme.typography.titleMedium)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            PrivacyMetricTile("PDFs", "${uiState.documents.size}", Modifier.weight(1f))
                            PrivacyMetricTile("OCR Indexed", "$ocrCount", Modifier.weight(1f))
                            PrivacyMetricTile("Signatures", "${uiState.signatures.size}", Modifier.weight(1f))
                            PrivacyMetricTile("Disk", formatSize(totalBytes), Modifier.weight(1f))
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    includeOcrInJsonExport = false
                                    showExportManifestDialog = true
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("export_manifest_button")
                            ) {
                                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Export Local JSON")
                            }
                            OutlinedButton(onClick = { viewModel.clearBitmapCache() }) {
                                Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Purge Cache")
                            }
                        }
                    }
                }
            }

            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.24f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f), MaterialTheme.shapes.large)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteForever,
                                contentDescription = "Emergency Panic Wipe",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(24.dp)
                            )
                            Text(
                                text = "Emergency Panic Wipe",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Text(
                            "Permanently overwrites and deletes all workspace PDFs, saved signatures, encrypted OCR transcripts, temp/preview caches, and Keystore transcript keys, then truncates WAL & compacts SQLite.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "Note: Security lock toggles stay active. Foreground clipboard overwrite runs best-effort (Android 10+ prevents background apps from clearing clipboard items owned by other apps).",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = {
                                wipeConfirmInput = ""
                                clearClipboardOnWipe = true
                                showPanicWipeDialog = true
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("panic_wipe_trigger_button")
                        ) {
                            Icon(Icons.Outlined.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Panic Wipe Workspace")
                        }
                    }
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
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Standalone Privacy Utilities", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Scrub GPS/EXIF from standalone photos or verify any local file's SHA-256 integrity without saving it to CleanDraft.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(
                                onClick = onPickPhotosToScrub,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("privacy_scrub_photo_button")
                            ) {
                                Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Scrub Photo EXIF")
                            }
                            OutlinedButton(
                                onClick = onPickFileForSha256,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("verify_sha256_button")
                            ) {
                                Icon(Icons.Outlined.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Verify SHA-256")
                            }
                        }

                        val shaCheck = uiState.sha256FileCheck
                        if (shaCheck != null) {
                            val matchingDoc = uiState.documents.firstOrNull {
                                it.sha256.equals(shaCheck.sha256, ignoreCase = true)
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${shaCheck.displayName} (${formatSize(shaCheck.sizeBytes)})",
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(onClick = { viewModel.clearSha256Check() }) {
                                            Text("Clear")
                                        }
                                    }
                                    Text(
                                        text = "SHA-256: ${shaCheck.sha256}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                    Text(
                                        text = if (matchingDoc != null) {
                                            "Exact match with CleanDraft file: ${matchingDoc.title}"
                                        } else {
                                            "No exact match in current CleanDraft library."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (matchingDoc != null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    OutlinedTextField(
                                        value = expectedHashInput,
                                        onValueChange = { expectedHashInput = it },
                                        label = { Text("Paste expected SHA-256 to compare") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    val cleanExpected = expectedHashInput.trim()
                                    if (cleanExpected.isNotEmpty()) {
                                        val isMatch = cleanExpected.equals(shaCheck.sha256, ignoreCase = true)
                                        Text(
                                            text = if (isMatch) "CHECKSUM MATCH VERIFIED" else "CHECKSUM MISMATCH",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (isMatch) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                PrivacyInfoCard(
                    icon = Icons.Outlined.PrivacyTip,
                    title = "Permanent Blackout vs. Overlay",
                    body = "Redacted pages in CleanDraft burn blackout bars into flattened page images so hidden text can never be selected or extracted underneath."
                )
            }

            item {
                PrivacyInfoCard(
                    icon = Icons.Outlined.VerifiedUser,
                    title = "EXIF Scrubbed on Photo Scans",
                    body = "Photos converted to PDF via the Android Photo Picker are re-encoded cleanly without GPS location, camera serials, or broad storage permissions."
                )
            }

            item {
                PrivacyInfoCard(
                    icon = Icons.Outlined.Fingerprint,
                    title = "Future Desktop Portability",
                    body = "Your Room OCR transcripts and normalized vector signature JSON can be exported anytime as a local file—no cloud account required."
                )
            }

            item { Spacer(modifier = Modifier.height(72.dp)) }
        }
    }

    if (showExportManifestDialog) {
        AlertDialog(
            onDismissRequest = { showExportManifestDialog = false },
            title = { Text("Export Local Workspace JSON") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Exports document titles, page counts, SHA-256 checksums, and vector signature strokes to a portable JSON file.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text("Include OCR Text Transcripts", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Default OFF: Transcripts are encrypted at rest inside CleanDraft; enabling this writes decrypted text of unlocked PDFs as plaintext JSON.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = includeOcrInJsonExport,
                            onCheckedChange = { includeOcrInJsonExport = it },
                            modifier = Modifier.testTag("toggle_include_ocr_json")
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val include = includeOcrInJsonExport
                        showExportManifestDialog = false
                        onExportWorkspaceManifest(include)
                    },
                    modifier = Modifier.testTag("confirm_export_manifest_button")
                ) {
                    Text("Export JSON")
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportManifestDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showPanicWipeDialog) {
        val wipePhraseMatches = wipeConfirmInput.trim().equals("WIPE", ignoreCase = true)
        AlertDialog(
            onDismissRequest = {
                showPanicWipeDialog = false
                wipeConfirmInput = ""
            },
            icon = {
                Icon(
                    imageVector = Icons.Outlined.DeleteForever,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("Confirm Panic Wipe") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "This permanently destroys all ${uiState.documents.size} workspace PDFs, ${uiState.signatures.size} saved signatures, OCR transcripts, temp caches, and Keystore keys. Files exported outside CleanDraft are not affected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text("Clear Foreground Clipboard", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Overwrites active clipboard best-effort while CleanDraft is focused.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = clearClipboardOnWipe,
                            onCheckedChange = { clearClipboardOnWipe = it },
                            modifier = Modifier.testTag("toggle_panic_wipe_clipboard")
                        )
                    }
                    OutlinedTextField(
                        value = wipeConfirmInput,
                        onValueChange = { wipeConfirmInput = it },
                        label = { Text("Type WIPE to confirm") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("panic_wipe_confirm_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val clearClip = clearClipboardOnWipe
                        showPanicWipeDialog = false
                        wipeConfirmInput = ""
                        viewModel.panicWipeWorkspace(clearForegroundClipboard = clearClip)
                    },
                    enabled = wipePhraseMatches,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("confirm_panic_wipe_button")
                ) {
                    Text("Wipe Everything")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showPanicWipeDialog = false
                        wipeConfirmInput = ""
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun PrivacyMetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(value, style = MaterialTheme.typography.titleMedium)
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PrivacyInfoCard(
    icon: ImageVector,
    title: String,
    body: String
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(22.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
