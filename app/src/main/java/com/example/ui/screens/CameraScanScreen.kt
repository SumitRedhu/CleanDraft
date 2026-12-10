package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.local.WorkspacePathGuard
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScanScreen(
    onBeforeSystemPrompt: () -> Unit,
    onAfterSystemPrompt: () -> Unit,
    onFallbackToGallery: () -> Unit,
    onPagesCaptured: (List<Uri>) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionDeniedOnce by rememberSaveable { mutableStateOf(false) }
    var isScannerDisposed by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { isScannerDisposed = true }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasCameraPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var flashEnabled by rememberSaveable { mutableStateOf(false) }
    var isCapturing by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    val scanTempDir = remember {
        File(context.cacheDir, "cam_scans").apply { if (!exists()) mkdirs() }
    }
    val capturedFiles = rememberSaveable(
        saver = listSaver<SnapshotStateList<File>, String>(
            save = { list -> list.map { it.absolutePath } },
            restore = { paths ->
                mutableStateListOf<File>().apply {
                    paths.map(::File).filter { it.exists() }.forEach(::add)
                }
            }
        )
    ) { mutableStateListOf() }

    fun cleanupAbandonedAndExit() {
        capturedFiles.forEach { runCatching { it.delete() } }
        capturedFiles.clear()
        onCancel()
    }

    BackHandler(onBack = ::cleanupAbandonedAndExit)

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        onAfterSystemPrompt()
        hasCameraPermission = granted
        if (!granted) {
            permissionDeniedOnce = true
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission && !permissionDeniedOnce) {
            onBeforeSystemPrompt()
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Offline Document Scanner", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = if (capturedFiles.isEmpty()) "Align page and tap shutter" else "${capturedFiles.size} page(s) captured",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = ::cleanupAbandonedAndExit,
                        modifier = Modifier.testTag("camera_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close scanner")
                    }
                },
                actions = {
                    if (hasCameraPermission && cameraError == null) {
                        IconButton(
                            onClick = { flashEnabled = !flashEnabled },
                            modifier = Modifier.testTag("camera_flash_toggle")
                        ) {
                            Icon(
                                imageVector = if (flashEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                                contentDescription = if (flashEnabled) "Turn flash off" else "Turn flash on"
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        if (!hasCameraPermission) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        Icons.Outlined.PhotoCamera,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(52.dp)
                    )
                    Text("Camera Permission Needed", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "CleanDraft uses your camera strictly offline to scan contracts, receipts, and forms into EXIF-free PDFs.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                onBeforeSystemPrompt()
                                permissionLauncher.launch(Manifest.permission.CAMERA)
                            },
                            modifier = Modifier.testTag("grant_camera_button")
                        ) {
                            Text("Allow Camera")
                        }
                        OutlinedButton(onClick = onFallbackToGallery) {
                            Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Pick Photos")
                        }
                    }
                }
            }
            return@Scaffold
        }

        val previewView = remember {
            PreviewView(context).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FIT_CENTER
            }
        }
        val imageCapture = remember {
            ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .build()
        }

        LaunchedEffect(flashEnabled) {
            imageCapture.flashMode = if (flashEnabled) {
                ImageCapture.FLASH_MODE_ON
            } else {
                ImageCapture.FLASH_MODE_OFF
            }
        }

        DisposableEffect(lifecycleOwner, hasCameraPermission) {
            val future = ProcessCameraProvider.getInstance(context)
            var boundProvider: ProcessCameraProvider? = null
            var disposed = false
            future.addListener(
                {
                    if (disposed) return@addListener
                    try {
                        val provider = future.get()
                        boundProvider = provider
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        val selector = when {
                            provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                            provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                            else -> null
                        }
                        if (selector == null) {
                            cameraError = "No camera hardware available on this device."
                        } else {
                            provider.unbindAll()
                            provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture)
                            cameraError = null
                        }
                    } catch (e: Exception) {
                        cameraError = e.message ?: "Unable to start camera preview."
                    }
                },
                ContextCompat.getMainExecutor(context)
            )
            onDispose {
                disposed = true
                boundProvider?.unbindAll()
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(Color.Black)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                if (cameraError != null) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Text(
                            text = cameraError!!,
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        FilledTonalButton(onClick = {
                            cleanupAbandonedAndExit()
                            onFallbackToGallery()
                        }) {
                            Text("Import from Photos Instead")
                        }
                    }
                } else {
                    AndroidView(
                        factory = { previewView },
                        modifier = Modifier.fillMaxSize()
                    )
                    // Subtle document alignment frame overlay
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(28.dp)
                            .border(1.5.dp, Color.White.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 4.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            if (capturedFiles.isNotEmpty()) {
                                val last = capturedFiles.removeAt(capturedFiles.lastIndex)
                                runCatching { last.delete() }
                            }
                        },
                        enabled = capturedFiles.isNotEmpty() && !isCapturing,
                        modifier = Modifier.semantics(mergeDescendants = true) {}
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Undo")
                    }

                    Button(
                        onClick = {
                            if (isCapturing || cameraError != null) return@Button
                            isCapturing = true
                            val outFile = File(scanTempDir, "scan_${WorkspacePathGuard.nextUniqueSuffix()}.jpg")
                            val outputOpts = ImageCapture.OutputFileOptions.Builder(outFile).build()
                            imageCapture.takePicture(
                                outputOpts,
                                ContextCompat.getMainExecutor(context),
                                object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                        isCapturing = false
                                        if (isScannerDisposed) {
                                            runCatching { outFile.delete() }
                                        } else {
                                            capturedFiles.add(outFile)
                                        }
                                    }

                                    override fun onError(exception: ImageCaptureException) {
                                        isCapturing = false
                                        runCatching { outFile.delete() }
                                        cameraError = exception.message ?: "Capture failed."
                                    }
                                }
                            )
                        },
                        enabled = !isCapturing && cameraError == null,
                        shape = CircleShape,
                        modifier = Modifier
                            .size(68.dp)
                            .testTag("camera_shutter_button")
                    ) {
                        Icon(
                            Icons.Rounded.CameraAlt,
                            contentDescription = "Capture page",
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    Button(
                        onClick = {
                            val uris = capturedFiles.map { Uri.fromFile(it) }
                            capturedFiles.clear()
                            onPagesCaptured(uris)
                        },
                        enabled = capturedFiles.isNotEmpty() && !isCapturing,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("camera_done_button")
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Done (${capturedFiles.size})")
                    }
                }
            }
        }
    }
}
