package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.example.data.local.DocumentEntity
import com.example.pdf.PageEditSpec
import com.example.ui.CleanDraftViewModel
import com.example.ui.ViewerPagePreviewState

private data class PageGridItem(
    val uid: Int,
    val originalIndex: Int,
    val rotationDegrees: Int = 0
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitReorderScreen(
    document: DocumentEntity,
    viewModel: CleanDraftViewModel,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val initialCount = document.pageCount.coerceAtLeast(1)
    val itemsSaver = remember {
        Saver<List<PageGridItem>, String>(
            save = { list ->
                JSONArray().apply {
                    list.forEach { item ->
                        put(
                            JSONObject().apply {
                                put("uid", item.uid)
                                put("orig", item.originalIndex)
                                put("rot", item.rotationDegrees)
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
                            val o = arr.getJSONObject(i)
                            add(
                                PageGridItem(
                                    uid = o.getInt("uid"),
                                    originalIndex = o.getInt("orig"),
                                    rotationDegrees = o.getInt("rot")
                                )
                            )
                        }
                    }
                }.getOrDefault(emptyList())
            }
        )
    }
    val selectedSaver = remember {
        Saver<Set<Int>, String>(
            save = { set -> JSONArray(set.toList()).toString() },
            restore = { raw ->
                runCatching {
                    val arr = JSONArray(raw)
                    buildSet {
                        for (i in 0 until arr.length()) add(arr.getInt(i))
                    }
                }.getOrDefault(emptySet())
            }
        )
    }
    var initializedDocPageCount by rememberSaveable(document.id) { mutableIntStateOf(document.pageCount) }
    var items by rememberSaveable(document.id, stateSaver = itemsSaver) {
        mutableStateOf((0 until initialCount).map { PageGridItem(uid = it, originalIndex = it) })
    }
    var selectedUids by rememberSaveable(document.id, stateSaver = selectedSaver) { mutableStateOf(emptySet()) }
    var rangeInput by rememberSaveable(document.id) { mutableStateOf("") }
    var showChunkDialog by remember { mutableStateOf(false) }

    LaunchedEffect(document.id, document.pageCount) {
        if (initializedDocPageCount <= 0 && document.pageCount > 0) {
            initializedDocPageCount = document.pageCount
            items = (0 until document.pageCount).map { PageGridItem(uid = it, originalIndex = it) }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Split & Organize Pages", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${items.size} pages • ${selectedUids.size} selected",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(onClick = { showChunkDialog = true }) {
                        Text("Split Every N")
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val specs = items.filter { it.uid in selectedUids }.map {
                                PageEditSpec(it.originalIndex, it.rotationDegrees)
                            }
                            viewModel.saveEditedPages(
                                document = document,
                                pageSpecs = specs,
                                outputTitle = "${document.title}_Extracted",
                                isExtractAction = true
                            )
                        },
                        enabled = selectedUids.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.ContentCut, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Extract (${selectedUids.size})")
                    }
                    Button(
                        onClick = {
                            val specs = items.map { PageEditSpec(it.originalIndex, it.rotationDegrees) }
                            viewModel.saveEditedPages(
                                document = document,
                                pageSpecs = specs,
                                outputTitle = "${document.title}_Edited",
                                isExtractAction = false
                            )
                        },
                        enabled = items.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save Order")
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 14.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = rangeInput,
                    onValueChange = { rangeInput = it },
                    placeholder = { Text("Range e.g. 1-3, 5") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        val parsed = parsePageRange(rangeInput, items.size)
                        selectedUids = items.filterIndexed { idx, _ -> idx in parsed }.map { it.uid }.toSet()
                    }
                ) {
                    Text("Select")
                }
                TextButton(
                    onClick = {
                        selectedUids = if (selectedUids.size == items.size) emptySet() else items.map { it.uid }.toSet()
                    }
                ) {
                    Text(if (selectedUids.size == items.size) "None" else "All")
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 148.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                itemsIndexed(items, key = { _, item -> item.uid }) { index, item ->
                    val isSelected = item.uid in selectedUids
                    var thumb by remember(document.id, document.updatedAt, item.originalIndex) { mutableStateOf<Bitmap?>(null) }

                    LaunchedEffect(document.id, document.updatedAt, document.pageCount, item.originalIndex) {
                        val res = viewModel.renderPage(document, item.originalIndex, targetWidthPx = 320)
                        if (res is ViewerPagePreviewState.Ready) {
                            thumb = res.bitmap
                        }
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                shape = MaterialTheme.shapes.medium
                            )
                            .clip(MaterialTheme.shapes.medium)
                            .clickable {
                                selectedUids = if (isSelected) selectedUids - item.uid else selectedUids + item.uid
                            }
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.75f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center
                            ) {
                                if (thumb != null) {
                                    Image(
                                        bitmap = thumb!!.asImageBitmap(),
                                        contentDescription = "Page ${item.originalIndex + 1}",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer(rotationZ = item.rotationDegrees.toFloat())
                                    )
                                }
                                Surface(
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(6.dp)
                                ) {
                                    Text(
                                        text = "P.${item.originalIndex + 1}",
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = "Selected",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(6.dp)
                                            .size(22.dp)
                                    )
                                }
                            }

                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(
                                        onClick = {
                                            if (index > 0) {
                                                val mutable = items.toMutableList()
                                                val moved = mutable.removeAt(index)
                                                mutable.add(index - 1, moved)
                                                items = mutable
                                            }
                                        },
                                        enabled = index > 0
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                            contentDescription = "Move page left",
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            if (index < items.lastIndex) {
                                                val mutable = items.toMutableList()
                                                val moved = mutable.removeAt(index)
                                                mutable.add(index + 1, moved)
                                                items = mutable
                                            }
                                        },
                                        enabled = index < items.lastIndex
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                            contentDescription = "Move page right",
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(
                                        onClick = {
                                            items = items.map {
                                                if (it.uid == item.uid) it.copy(rotationDegrees = (it.rotationDegrees + 90) % 360)
                                                else it
                                            }
                                        }
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.RotateRight,
                                            contentDescription = "Rotate 90 degrees",
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            if (items.size > 1) {
                                                items = items.filterNot { it.uid == item.uid }
                                                selectedUids = selectedUids - item.uid
                                            }
                                        },
                                        enabled = items.size > 1
                                    ) {
                                        Icon(
                                            Icons.Outlined.DeleteOutline,
                                            contentDescription = "Remove page",
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showChunkDialog) {
        val totalPages = document.pageCount.coerceAtLeast(items.size).coerceAtLeast(1)
        var chunkSize by remember(document.id, totalPages) { mutableIntStateOf(1) }
        AlertDialog(
            onDismissRequest = { showChunkDialog = false },
            title = { Text("Split Document Into Parts") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Split this $totalPages-page PDF into separate files.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(onClick = { if (chunkSize > 1) chunkSize-- }) { Text("-") }
                        Text("$chunkSize page(s) per file", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = { if (chunkSize < totalPages) chunkSize++ }) { Text("+") }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showChunkDialog = false
                        viewModel.splitDocumentInChunks(document, chunkSize)
                    }
                ) {
                    Text("Split Now")
                }
            },
            dismissButton = {
                TextButton(onClick = { showChunkDialog = false }) { Text("Cancel") }
            }
        )
    }
}

private fun parsePageRange(input: String, maxPages: Int): Set<Int> {
    val result = mutableSetOf<Int>()
    input.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { part ->
        if (part.contains("-")) {
            val bounds = part.split("-").mapNotNull { it.trim().toIntOrNull() }
            if (bounds.size == 2) {
                val start = bounds[0].coerceIn(1, maxPages)
                val end = bounds[1].coerceIn(1, maxPages)
                for (p in minOf(start, end)..maxOf(start, end)) {
                    result.add(p - 1)
                }
            }
        } else {
            part.toIntOrNull()?.let { p ->
                if (p in 1..maxPages) result.add(p - 1)
            }
        }
    }
    return result
}
