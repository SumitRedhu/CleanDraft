package com.example.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.example.data.local.DocumentEntity
import com.example.data.local.DocumentStatus
import com.example.data.local.WorkspacePathGuard
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class MarkupKind {
    BLACKOUT,
    HIGHLIGHT
}

enum class HighlightTint(val label: String, val argb: Long) {
    AMBER("Amber", 0x66FBBF24L),
    MINT("Mint", 0x6634D399L),
    ROSE("Rose", 0x66FB7185L)
}

data class PageMarkupBox(
    val id: String,
    val pageIndex: Int,
    val kind: MarkupKind,
    val normLeft: Float,
    val normTop: Float,
    val normRight: Float,
    val normBottom: Float,
    val highlightArgb: Long = HighlightTint.AMBER.argb,
    val label: String = ""
)

enum class PageNumberPosition(val label: String) {
    BOTTOM_CENTER("Bottom Center"),
    BOTTOM_RIGHT("Bottom Right"),
    TOP_RIGHT("Top Right")
}

data class StampConfig(
    val watermarkText: String = "",
    val watermarkOpacity: Float = 0.20f,
    val watermarkAngleDeg: Float = 38f,
    val watermarkFontSize: Float = 44f,
    val addPageNumbers: Boolean = false,
    val pageNumberPosition: PageNumberPosition = PageNumberPosition.BOTTOM_CENTER,
    val startNumber: Int = 1
)

enum class CompressionPreset(
    val label: String,
    val description: String,
    val maxImageDim: Int,
    val jpegQuality: Float
) {
    HIGH_QUALITY("Print Safe", "Up to 200 DPI • minimal visual change", 1650, 0.84f),
    BALANCED("Balanced", "Up to 150 DPI • crisp & lightweight", 1200, 0.70f),
    MAXIMUM("Compact", "Up to 100 DPI • smallest file size", 860, 0.52f)
}

data class PdfMetadataInfo(
    val title: String,
    val author: String,
    val creator: String,
    val producer: String,
    val subject: String,
    val keywords: String,
    val creationDate: String,
    val modDate: String,
    val hasXmpMetadata: Boolean,
    val hasBookmarks: Boolean,
    val hasOpenOrAdditionalActions: Boolean = false,
    val hasJavaScript: Boolean = false,
    val annotationAndLinkCount: Int = 0,
    val formFieldCount: Int = 0
) {
    val hasIdentifyingFields: Boolean
        get() = listOf(title, author, creator, producer, subject, keywords)
            .any { it.isNotBlank() } || hasXmpMetadata

    val hasActiveRisks: Boolean
        get() = hasOpenOrAdditionalActions || hasJavaScript || annotationAndLinkCount > 0 || formFieldCount > 0
}

data class CompressionResult(
    val document: DocumentEntity,
    val originalBytes: Long,
    val compressedBytes: Long,
    val imagesRecompressed: Int
)

enum class PdfFormFieldType {
    TEXT,
    CHECKBOX,
    CHOICE
}

data class PdfFormFieldSpec(
    val fullyQualifiedName: String,
    val label: String,
    val type: PdfFormFieldType,
    val currentValue: String,
    val isChecked: Boolean = false,
    val options: List<String> = emptyList(),
    val isReadOnly: Boolean = false
)

data class PdfFormFillValue(
    val fullyQualifiedName: String,
    val textValue: String = "",
    val isChecked: Boolean = false
)

data class PrivacyAuditSummary(
    val outputTitle: String,
    val before: PdfMetadataInfo,
    val after: PdfMetadataInfo,
    val preservedDates: Boolean,
    val strippedScriptsAndLinks: Boolean
) {
    val metadataFieldsRemoved: Int
        get() {
            val allPairs = listOf(
                before.title to after.title,
                before.author to after.author,
                before.creator to after.creator,
                before.producer to after.producer,
                before.subject to after.subject,
                before.keywords to after.keywords,
                before.creationDate to after.creationDate,
                before.modDate to after.modDate
            )
            return allPairs.count { (b, a) -> b.isNotBlank() && a.isBlank() }
        }

    val xmpRemoved: Boolean
        get() = before.hasXmpMetadata && !after.hasXmpMetadata

    val actionsOrJsRemoved: Boolean
        get() = (before.hasJavaScript && !after.hasJavaScript) ||
            (before.hasOpenOrAdditionalActions && !after.hasOpenOrAdditionalActions)

    val linksRemovedCount: Int
        get() = (before.annotationAndLinkCount - after.annotationAndLinkCount).coerceAtLeast(0)

    val formsRemovedCount: Int
        get() = (before.formFieldCount - after.formFieldCount).coerceAtLeast(0)
}

data class ScrubWithAuditResult(
    val document: DocumentEntity,
    val audit: PrivacyAuditSummary
)

enum class ExportImageFormat(
    val label: String,
    val mimeType: String,
    val extension: String,
    val compressFormat: Bitmap.CompressFormat,
    val quality: Int
) {
    PNG("PNG (Lossless)", "image/png", "png", Bitmap.CompressFormat.PNG, 100),
    JPG("JPG (Compact)", "image/jpeg", "jpg", Bitmap.CompressFormat.JPEG, 92)
}

enum class ExportImageResolution(
    val label: String,
    val description: String,
    val widthPx: Int
) {
    STANDARD("Standard", "1240 px • fast & lightweight", 1240),
    HIGH("High", "1800 px • sharp for reading & OCR", 1800),
    ULTRA("Print HD", "2480 px • 300 DPI crisp detail", 2480)
}

class PdfProToolsEngine(private val context: Context) {

    private val workspaceDir: File by lazy {
        File(context.filesDir, "workspace").apply { if (!exists()) mkdirs() }
    }

    private val cacheTempDir: File by lazy {
        File(context.cacheDir, "pdf_tmp").apply { if (!exists()) mkdirs() }
    }

    @Volatile
    private var initialized = false

    private fun ensureInit() {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    initialized = true
                }
            }
        }
    }

    suspend fun inspectMetadata(file: File, password: String? = null): PdfMetadataInfo =
        withContext(Dispatchers.IO) {
            ensureInit()
            val doc = if (!password.isNullOrEmpty()) {
                PDDocument.load(file, password)
            } else {
                PDDocument.load(file)
            }
            doc.use { pd ->
                val info = pd.documentInformation
                val catalog = pd.documentCatalog
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

                val catalogHasActions = catalog.openAction != null ||
                    catalog.cosObject.containsKey(COSName.AA)
                val pageHasActions = pd.pages.any { page ->
                    page.cosObject.containsKey(COSName.AA)
                }
                val hasJs = catalog.names?.javaScript != null ||
                    catalog.names?.cosObject?.containsKey(COSName.JAVA_SCRIPT) == true
                val totalAnnotations = pd.pages.sumOf { p ->
                    runCatching { p.annotations.size }.getOrDefault(0)
                }
                val formFields = runCatching { catalog.acroForm?.fields?.size ?: 0 }.getOrDefault(0)

                PdfMetadataInfo(
                    title = info.title.orEmpty(),
                    author = info.author.orEmpty(),
                    creator = info.creator.orEmpty(),
                    producer = info.producer.orEmpty(),
                    subject = info.subject.orEmpty(),
                    keywords = info.keywords.orEmpty(),
                    creationDate = info.creationDate?.let { fmt.format(it.time) }.orEmpty(),
                    modDate = info.modificationDate?.let { fmt.format(it.time) }.orEmpty(),
                    hasXmpMetadata = catalog.metadata != null,
                    hasBookmarks = catalog.documentOutline != null,
                    hasOpenOrAdditionalActions = catalogHasActions || pageHasActions,
                    hasJavaScript = hasJs,
                    annotationAndLinkCount = totalAnnotations,
                    formFieldCount = formFields
                )
            }
        }

    suspend fun scrubMetadataWithAudit(
        inputFile: File,
        outputTitle: String,
        preserveDates: Boolean = false,
        stripScriptsAndLinks: Boolean = true,
        password: String? = null
    ): ScrubWithAuditResult = withContext(Dispatchers.IO) {
        ensureInit()
        val before = inspectMetadata(inputFile, password)
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Scrubbed_Document")
        val destFile = createUniqueWorkspaceFile(cleanTitle)
        try {
            scrubMetadataIntoDestination(
                inputFile = inputFile,
                destFile = destFile,
                preserveDates = preserveDates,
                stripScriptsAndLinks = stripScriptsAndLinks,
                password = password
            )
            val after = inspectMetadata(destFile, password)
            val entity = buildEntity(destFile, cleanTitle, DocumentStatus.IMPORTED, password = password)
            ScrubWithAuditResult(
                document = entity,
                audit = PrivacyAuditSummary(
                    outputTitle = cleanTitle,
                    before = before,
                    after = after,
                    preservedDates = preserveDates,
                    strippedScriptsAndLinks = stripScriptsAndLinks
                )
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    suspend fun inspectAcroFormFields(
        file: File,
        password: String? = null
    ): List<PdfFormFieldSpec> = withContext(Dispatchers.IO) {
        ensureInit()
        loadPdf(file, password).use { doc ->
            val form = doc.documentCatalog.acroForm ?: return@use emptyList()
            val specs = mutableListOf<PdfFormFieldSpec>()
            for (field in form.fieldTree) {
                val fqName = field.fullyQualifiedName ?: continue
                val label = field.alternateFieldName?.takeIf { it.isNotBlank() }
                    ?: field.partialName?.takeIf { it.isNotBlank() }
                    ?: fqName
                when (field) {
                    is PDCheckBox -> specs.add(
                        PdfFormFieldSpec(
                            fullyQualifiedName = fqName,
                            label = label,
                            type = PdfFormFieldType.CHECKBOX,
                            currentValue = field.valueAsString.orEmpty(),
                            isChecked = field.isChecked,
                            isReadOnly = field.isReadOnly
                        )
                    )
                    is PDRadioButton -> {
                        val opts = runCatching { field.onValues.toList() }.getOrDefault(emptyList())
                        specs.add(
                            PdfFormFieldSpec(
                                fullyQualifiedName = fqName,
                                label = label,
                                type = PdfFormFieldType.CHOICE,
                                currentValue = field.valueAsString.orEmpty(),
                                options = opts,
                                isReadOnly = field.isReadOnly
                            )
                        )
                    }
                    is PDChoice -> {
                        val opts = runCatching { field.options }.getOrDefault(emptyList())
                        specs.add(
                            PdfFormFieldSpec(
                                fullyQualifiedName = fqName,
                                label = label,
                                type = PdfFormFieldType.CHOICE,
                                currentValue = field.valueAsString.orEmpty(),
                                options = opts,
                                isReadOnly = field.isReadOnly
                            )
                        )
                    }
                    is PDTextField -> specs.add(
                        PdfFormFieldSpec(
                            fullyQualifiedName = fqName,
                            label = label,
                            type = PdfFormFieldType.TEXT,
                            currentValue = field.valueAsString.orEmpty(),
                            isReadOnly = field.isReadOnly
                        )
                    )
                }
            }
            specs
        }
    }

    suspend fun fillAcroFormAndSave(
        inputFile: File,
        values: List<PdfFormFillValue>,
        flattenForm: Boolean,
        outputTitle: String,
        password: String? = null
    ): DocumentEntity = withContext(Dispatchers.IO) {
        ensureInit()
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Filled_Form")
        val destFile = createUniqueWorkspaceFile(cleanTitle)
        val byName = values.associateBy { it.fullyQualifiedName }

        try {
            loadPdf(inputFile, password).use { doc ->
                val form = doc.documentCatalog.acroForm
                    ?: throw IllegalStateException("This PDF does not contain an interactive AcroForm.")
                for (field in form.fieldTree) {
                    if (field.isReadOnly) continue
                    val fqName = field.fullyQualifiedName ?: continue
                    val entry = byName[fqName] ?: continue
                    when (field) {
                        is PDCheckBox -> runCatching {
                            if (entry.isChecked) field.check() else field.unCheck()
                        }
                        is PDRadioButton -> if (entry.textValue.isNotBlank()) {
                            runCatching { field.setValue(entry.textValue) }
                        }
                        is PDChoice -> if (entry.textValue.isNotBlank()) {
                            runCatching { field.setValue(entry.textValue) }
                        }
                        is PDTextField -> {
                            val directOk = runCatching { field.setValue(entry.textValue) }.isSuccess
                            if (!directOk) {
                                val fallback = UnicodePdfFontHelper.safePdfText(PDType1Font.HELVETICA, entry.textValue)
                                runCatching { field.setValue(fallback) }
                            }
                        }
                    }
                }
                runCatching { form.refreshAppearances() }
                if (flattenForm) {
                    try {
                        form.flatten()
                        doc.documentCatalog.acroForm = null
                    } catch (e: Exception) {
                        throw IllegalStateException(
                            "Unable to flatten form fields on this PDF. Try saving without flattening.",
                            e
                        )
                    }
                }
                // Keep the source document's password protection on the
                // filled copy instead of silently saving a decrypted file.
                doc.reapplyPasswordProtection(password)
                doc.save(destFile)
            }

            buildEntity(destFile, cleanTitle, DocumentStatus.STAMPED, password = password)
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    suspend fun scrubMetadataToWorkspaceFile(
        inputFile: File,
        outputTitle: String,
        preserveDates: Boolean = false,
        stripScriptsAndLinks: Boolean = true,
        password: String? = null
    ): DocumentEntity = scrubMetadataWithAudit(
        inputFile = inputFile,
        outputTitle = outputTitle,
        preserveDates = preserveDates,
        stripScriptsAndLinks = stripScriptsAndLinks,
        password = password
    ).document

    suspend fun createScrubbedExportTempCopy(
        inputFile: File,
        stripMetadata: Boolean = true,
        stripScriptsAndLinks: Boolean = false,
        password: String? = null
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        val tmp = File(cacheTempDir, "clean_export_${System.nanoTime()}.pdf")
        try {
            scrubMetadataIntoDestination(
                inputFile = inputFile,
                destFile = tmp,
                stripMetadata = stripMetadata,
                preserveDates = false,
                stripScriptsAndLinks = stripScriptsAndLinks,
                password = password
            )
            tmp
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    private fun scrubMetadataIntoDestination(
        inputFile: File,
        destFile: File,
        stripMetadata: Boolean = true,
        preserveDates: Boolean,
        stripScriptsAndLinks: Boolean = true,
        password: String? = null
    ) {
        loadPdf(inputFile, password).use { doc ->
            val catalog = doc.documentCatalog
            if (stripMetadata) {
                val info = doc.documentInformation
                val savedCreation = if (preserveDates) info.creationDate else null
                val savedMod = if (preserveDates) info.modificationDate else null

                // Remove all keys including custom tracking fields
                val keys = info.metadataKeys.toList()
                keys.forEach { key ->
                    info.setCustomMetadataValue(key, null)
                }
                info.title = null
                info.author = null
                info.subject = null
                info.keywords = null
                info.creator = null
                info.producer = null
                info.creationDate = savedCreation
                info.modificationDate = savedMod

                // Strip XMP metadata block while preserving bookmarks/outline & structure tree
                catalog.metadata = null
            }

            if (stripScriptsAndLinks) {
                catalog.openAction = null
                catalog.cosObject.removeItem(COSName.AA)
                catalog.names?.cosObject?.removeItem(COSName.JAVA_SCRIPT)
                catalog.acroForm?.let { form ->
                    runCatching { form.flatten() }
                    catalog.acroForm = null
                }
                for (page in doc.pages) {
                    page.cosObject.removeItem(COSName.AA)
                    runCatching { page.annotations = emptyList() }
                }
            }
            if (!password.isNullOrEmpty()) {
                // The scrub ran on a decrypted in-memory copy; re-apply the
                // user's password so the saved copy stays protected.
                doc.reapplyPasswordProtection(password)
            }
            doc.save(destFile)
        }
    }

    suspend fun detectPiiBoxesForPage(
        file: File,
        pageIndex: Int,
        password: String? = null
    ): List<PageMarkupBox> = withContext(Dispatchers.IO) {
        ensureInit()
        var tempDecrypted: File? = null
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val target = resolveDecryptedTemp(file, password)?.also { tempDecrypted = it } ?: file

            ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return@withContext emptyList()
                    val safeIdx = pageIndex.coerceIn(0, renderer.pageCount - 1)
                    renderer.openPage(safeIdx).use { page ->
                        val bmpSize = PdfBitmapSizer.calculatePageRenderSize(
                            pageWidth = page.width,
                            pageHeight = page.height,
                            targetWidthPx = 1400
                        )
                        val bmpW = bmpSize.width
                        val bmpH = bmpSize.height
                        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                        val visionText = try {
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            recognizeVisionText(recognizer, bmp)
                        } finally {
                            bmp.recycle()
                        }

                        val boxes = mutableListOf<PageMarkupBox>()
                        visionText.textBlocks.forEach { block ->
                            block.lines.forEach { line ->
                                val txt = line.text
                                val label = matchPiiCategory(txt)
                                val rect = line.boundingBox
                                if (label != null && rect != null) {
                                    boxes.add(
                                        PageMarkupBox(
                                            id = "pii_${safeIdx}_${boxes.size}_${System.nanoTime()}",
                                            pageIndex = safeIdx,
                                            kind = MarkupKind.BLACKOUT,
                                            normLeft = (rect.left.toFloat() / bmpW).coerceIn(0f, 1f),
                                            normTop = (rect.top.toFloat() / bmpH).coerceIn(0f, 1f),
                                            normRight = (rect.right.toFloat() / bmpW).coerceIn(0f, 1f),
                                            normBottom = (rect.bottom.toFloat() / bmpH).coerceIn(0f, 1f),
                                            label = label
                                        )
                                    )
                                }
                            }
                        }
                        boxes
                    }
                }
            }
        } finally {
            recognizer.close()
            tempDecrypted?.delete()
        }
    }

    suspend fun findKeywordBoxesAllPages(
        file: File,
        query: String,
        kind: MarkupKind,
        highlightArgb: Long,
        caseSensitive: Boolean = false,
        password: String? = null
    ): List<PageMarkupBox> = withContext(Dispatchers.IO) {
        ensureInit()
        val terms = query.split(',', ';', '\n')
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinct()
        require(terms.isNotEmpty()) { "Enter at least one keyword (2+ characters) to find." }

        var tempDecrypted: File? = null
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val matches = mutableListOf<PageMarkupBox>()
        try {
            val target = resolveDecryptedTemp(file, password)?.also { tempDecrypted = it } ?: file
            ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    for (pageIdx in 0 until renderer.pageCount) {
                        renderer.openPage(pageIdx).use { page ->
                            val bmpSize = PdfBitmapSizer.calculatePageRenderSize(
                                pageWidth = page.width,
                                pageHeight = page.height,
                                targetWidthPx = 1400
                            )
                            val bmpW = bmpSize.width
                            val bmpH = bmpSize.height
                            val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                            val visionText = try {
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                recognizeVisionText(recognizer, bmp)
                            } finally {
                                bmp.recycle()
                            }

                            visionText.textBlocks.forEach { block ->
                                block.lines.forEach { line ->
                                    val elements = line.elements
                                    terms.forEach { term ->
                                        val tokenWords = term.split(Regex("\\s+")).filter { it.isNotEmpty() }
                                        val foundRects = mutableListOf<android.graphics.Rect>()

                                        if (elements.isNotEmpty() && tokenWords.size == 1) {
                                            val needle = if (caseSensitive) term else term.lowercase(Locale.US)
                                            elements.forEach { el ->
                                                val hay = if (caseSensitive) el.text else el.text.lowercase(Locale.US)
                                                if (hay.contains(needle) && el.boundingBox != null) {
                                                    foundRects.add(el.boundingBox!!)
                                                }
                                            }
                                        } else if (elements.size >= tokenWords.size && tokenWords.size > 1) {
                                            for (start in 0..(elements.size - tokenWords.size)) {
                                                val slice = elements.subList(start, start + tokenWords.size)
                                                val joined = slice.joinToString(" ") { it.text }
                                                val hay = if (caseSensitive) joined else joined.lowercase(Locale.US)
                                                val needle = if (caseSensitive) term else term.lowercase(Locale.US)
                                                if (hay.contains(needle)) {
                                                    val union = android.graphics.Rect()
                                                    var hasAny = false
                                                    slice.forEach { el ->
                                                        val b = el.boundingBox
                                                        if (b != null) {
                                                            if (!hasAny) {
                                                                union.set(b)
                                                                hasAny = true
                                                            } else {
                                                                union.union(b)
                                                            }
                                                        }
                                                    }
                                                    if (hasAny) foundRects.add(union)
                                                }
                                            }
                                        }

                                        // Fallback to line bounding box when elements don't align cleanly
                                        if (foundRects.isEmpty()) {
                                            val hayLine = if (caseSensitive) line.text else line.text.lowercase(Locale.US)
                                            val needle = if (caseSensitive) term else term.lowercase(Locale.US)
                                            if (hayLine.contains(needle) && line.boundingBox != null) {
                                                foundRects.add(line.boundingBox!!)
                                            }
                                        }

                                        foundRects.forEach { rect ->
                                            val pad = 4f
                                            matches.add(
                                                PageMarkupBox(
                                                    id = "kw_${pageIdx}_${matches.size}_${System.nanoTime()}",
                                                    pageIndex = pageIdx,
                                                    kind = kind,
                                                    normLeft = ((rect.left - pad) / bmpW).coerceIn(0f, 1f),
                                                    normTop = ((rect.top - pad) / bmpH).coerceIn(0f, 1f),
                                                    normRight = ((rect.right + pad) / bmpW).coerceIn(0f, 1f),
                                                    normBottom = ((rect.bottom + pad) / bmpH).coerceIn(0f, 1f),
                                                    highlightArgb = highlightArgb,
                                                    label = term
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            matches
        } finally {
            recognizer.close()
            tempDecrypted?.delete()
        }
    }

    suspend fun applyMarkups(
        inputFile: File,
        markups: List<PageMarkupBox>,
        outputTitle: String,
        password: String? = null
    ): DocumentEntity = withContext(Dispatchers.IO) {
        ensureInit()
        require(markups.isNotEmpty()) { "Add at least one redaction or highlight first." }
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Redacted_Document")
        val destFile = createUniqueWorkspaceFile(cleanTitle)
        val hasRedactions = markups.any { it.kind == MarkupKind.BLACKOUT }
        val byPage = markups.groupBy { it.pageIndex }

        try {
            loadPdf(inputFile, password).use { sourceDoc ->
            if (sourceDoc.numberOfPages <= 0) {
                throw IllegalStateException("PDF has 0 pages.")
            }
            val blackoutPages = byPage.filterValues { list -> list.any { it.kind == MarkupKind.BLACKOUT } }.keys

            if (blackoutPages.isEmpty()) {
                // Highlight-only: keep 100% vector text intact
                byPage.forEach { (pageIdx, pageBoxes) ->
                    if (pageIdx !in 0 until sourceDoc.numberOfPages) return@forEach
                    val page = sourceDoc.getPage(pageIdx)
                    val transform = VisualPdfTransform.fromPage(page)
                    PDPageContentStream(
                        sourceDoc,
                        page,
                        PDPageContentStream.AppendMode.APPEND,
                        true,
                        true
                    ).use { cs ->
                        pageBoxes.forEach { m ->
                            val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.36f }
                            cs.setGraphicsStateParameters(gs)
                            val cInt = m.highlightArgb.toInt()
                            cs.setNonStrokingColor(
                                Color.red(cInt),
                                Color.green(cInt),
                                Color.blue(cInt)
                            )
                            val rect = transform.normVisualRectToPdfBox(m.normLeft, m.normTop, m.normRight, m.normBottom)
                            cs.addRect(rect[0], rect[1], rect[2], rect[3])
                            cs.fill()
                        }
                    }
                }
                // Keep the source document's password protection on the saved
                // copy instead of silently saving a decrypted file.
                sourceDoc.reapplyPasswordProtection(password)
                sourceDoc.save(destFile)
            } else {
                // Render blackout pages to flattened bitmaps while keeping untouched pages vector
                var tempDecrypted: File? = null
                try {
                    val rendererFile = resolveDecryptedTemp(inputFile, password)?.also { tempDecrypted = it } ?: inputFile
                    ParcelFileDescriptor.open(rendererFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            if (renderer.pageCount <= 0) {
                                throw IllegalStateException("PDF has 0 pages.")
                            }
                            PDDocument().use { outDoc ->
                                for (pageIdx in 0 until sourceDoc.numberOfPages) {
                                    val boxes = byPage[pageIdx]
                                    if (boxes == null) {
                                        importPagePreservingResources(outDoc, sourceDoc.getPage(pageIdx))
                                    } else if (pageIdx in blackoutPages) {
                                        if (pageIdx !in 0 until renderer.pageCount) {
                                            throw IllegalStateException("Page ${pageIdx + 1} could not be rendered for redaction.")
                                        }
                                        renderer.openPage(pageIdx).use { rPage ->
                                            val bmpSize = PdfBitmapSizer.calculatePageRenderSize(
                                                pageWidth = rPage.width,
                                                pageHeight = rPage.height,
                                                targetWidthPx = 1650
                                            )
                                            val bmpW = bmpSize.width
                                            val bmpH = bmpSize.height
                                            val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                                            try {
                                                bmp.eraseColor(Color.WHITE)
                                                rPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                                                val canvas = Canvas(bmp)
                                                val orderedBoxes = boxes.sortedBy { if (it.kind == MarkupKind.HIGHLIGHT) 0 else 1 }
                                                orderedBoxes.forEach { m ->
                                                    val paint = Paint().apply {
                                                        style = Paint.Style.FILL
                                                        color = if (m.kind == MarkupKind.BLACKOUT) Color.BLACK else m.highlightArgb.toInt()
                                                    }
                                                    canvas.drawRect(
                                                        RectF(
                                                            m.normLeft * bmpW,
                                                            m.normTop * bmpH,
                                                            m.normRight * bmpW,
                                                            m.normBottom * bmpH
                                                        ),
                                                        paint
                                                    )
                                                }

                                                val origPage = sourceDoc.getPage(pageIdx)
                                                val origTransform = VisualPdfTransform.fromPage(origPage)
                                                val visualRect = PDRectangle(origTransform.visualWidth, origTransform.visualHeight)
                                                val newPage = PDPage(visualRect)
                                                outDoc.addPage(newPage)
                                                val pdImg = JPEGFactory.createFromImage(outDoc, bmp, 0.90f)
                                                PDPageContentStream(outDoc, newPage).use { cs ->
                                                    cs.drawImage(
                                                        pdImg,
                                                        0f,
                                                        0f,
                                                        visualRect.width,
                                                        visualRect.height
                                                    )
                                                }
                                            } finally {
                                                bmp.recycle()
                                            }
                                        }
                                    } else {
                                        // Highlight-only page inside mixed document
                                        val imported = importPagePreservingResources(outDoc, sourceDoc.getPage(pageIdx))
                                        val transform = VisualPdfTransform.fromPage(imported)
                                        PDPageContentStream(
                                            outDoc,
                                            imported,
                                            PDPageContentStream.AppendMode.APPEND,
                                            true,
                                            true
                                        ).use { cs ->
                                            boxes.forEach { m ->
                                                val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.36f }
                                                cs.setGraphicsStateParameters(gs)
                                                val cInt = m.highlightArgb.toInt()
                                                cs.setNonStrokingColor(
                                                    Color.red(cInt),
                                                    Color.green(cInt),
                                                    Color.blue(cInt)
                                                )
                                                val rect = transform.normVisualRectToPdfBox(m.normLeft, m.normTop, m.normRight, m.normBottom)
                                                cs.addRect(rect[0], rect[1], rect[2], rect[3])
                                                cs.fill()
                                            }
                                        }
                                    }
                                }
                                copyDocumentOutline(sourceDoc, outDoc)
                                // The rebuilt output inherits the source
                                // document's password protection.
                                outDoc.reapplyPasswordProtection(password)
                                outDoc.save(destFile)
                            }
                        }
                    }
                } finally {
                    tempDecrypted?.delete()
                }
            }
        }

            buildEntity(
                file = destFile,
                title = cleanTitle,
                status = if (hasRedactions) DocumentStatus.REDACTED else DocumentStatus.STAMPED,
                password = password
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    suspend fun exportSearchableOcrPdf(
        inputFile: File,
        outputTitle: String,
        password: String? = null
    ): DocumentEntity = withContext(Dispatchers.IO) {
        ensureInit()
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Searchable_OCR_PDF")
        val destFile = createUniqueWorkspaceFile(cleanTitle)
        var tempDecrypted: File? = null
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val fullTranscript = StringBuilder()

        try {
            val target = resolveDecryptedTemp(inputFile, password)?.also { tempDecrypted = it } ?: inputFile

            ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) {
                        throw IllegalStateException("PDF has 0 pages.")
                    }
                    PDDocument().use { outDoc ->
                        val ocrFont = UnicodePdfFontHelper.loadUiSans(context, outDoc)
                        for (idx in 0 until renderer.pageCount) {
                            renderer.openPage(idx).use { rPage ->
                                val bmpSize = PdfBitmapSizer.calculatePageRenderSize(
                                    pageWidth = rPage.width,
                                    pageHeight = rPage.height,
                                    targetWidthPx = 1400
                                )
                                val bmpW = bmpSize.width
                                val bmpH = bmpSize.height
                                val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                                try {
                                    bmp.eraseColor(Color.WHITE)
                                    rPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                                    val visionText = recognizeVisionText(recognizer, bmp)
                                    if (visionText.text.isNotBlank()) {
                                        fullTranscript.append("--- Page ${idx + 1} ---\n")
                                            .append(visionText.text.trim())
                                            .append("\n\n")
                                    }

                                    val pageRect = PDRectangle(rPage.width.toFloat(), rPage.height.toFloat())
                                    val newPage = PDPage(pageRect)
                                    outDoc.addPage(newPage)
                                    val pdImg = JPEGFactory.createFromImage(outDoc, bmp, 0.86f)

                                    PDPageContentStream(outDoc, newPage).use { cs ->
                                        // 1) Draw visible page scan
                                        cs.drawImage(pdImg, 0f, 0f, pageRect.width, pageRect.height)

                                        // 2) Draw invisible searchable OCR text layer matching line coordinates
                                        cs.setRenderingMode(RenderingMode.NEITHER)
                                        val scaleX = pageRect.width / bmpW.toFloat()
                                        val scaleY = pageRect.height / bmpH.toFloat()

                                        visionText.textBlocks.forEach { block ->
                                            block.lines.forEach { line ->
                                                val box = line.boundingBox ?: return@forEach
                                                val cleanText = UnicodePdfFontHelper.safePdfText(ocrFont, line.text)
                                                if (cleanText.isBlank()) return@forEach

                                                val boxHeightPt = (box.height() * scaleY).coerceIn(6f, 72f)
                                                val boxWidthPt = (box.width() * scaleX).coerceAtLeast(4f)
                                                val fontSize = (boxHeightPt * 0.82f).coerceIn(5f, 64f)
                                                val textW = runCatching { ocrFont.getStringWidth(cleanText) / 1000f * fontSize }
                                                    .getOrDefault(cleanText.length * fontSize * 0.52f)
                                                val horizScale = if (textW > 1f) ((boxWidthPt / textW) * 100f).coerceIn(30f, 220f) else 100f

                                                val maxPdfX = (pageRect.width - 4f).coerceAtLeast(0f)
                                                val maxPdfY = (pageRect.height - 4f).coerceAtLeast(2f)
                                                val pdfX = (box.left * scaleX).coerceIn(0f, maxPdfX)
                                                val pdfY = (pageRect.height - (box.bottom * scaleY)).coerceIn(2f, maxPdfY)

                                                cs.beginText()
                                                cs.setFont(ocrFont, fontSize)
                                                cs.setHorizontalScaling(horizScale)
                                                cs.newLineAtOffset(pdfX, pdfY)
                                                cs.showText(cleanText)
                                                cs.endText()
                                            }
                                        }
                                        cs.setRenderingMode(RenderingMode.FILL)
                                    }
                                } finally {
                                    bmp.recycle()
                                }
                            }
                        }
                        // The rebuilt searchable copy inherits the source
                        // document's password protection.
                        outDoc.reapplyPasswordProtection(password)
                        outDoc.save(destFile)
                    }
                }
            }
            val transcript = fullTranscript.toString().trim()
            buildEntity(
                file = destFile,
                title = cleanTitle,
                status = DocumentStatus.OCR_PDF,
                hasOcrText = transcript.isNotBlank(),
                extractedText = transcript,
                password = password
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        } finally {
            recognizer.close()
            tempDecrypted?.delete()
        }
    }

    suspend fun applyWatermarkAndPageNumbers(
        inputFile: File,
        config: StampConfig,
        outputTitle: String,
        password: String? = null
    ): DocumentEntity = withContext(Dispatchers.IO) {
        ensureInit()
        require(config.watermarkText.isNotBlank() || config.addPageNumbers) {
            "Enter watermark text or enable page numbering."
        }
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Stamped_Document")
        val destFile = createUniqueWorkspaceFile(cleanTitle)

        try {
            loadPdf(inputFile, password).use { doc ->
            val total = doc.numberOfPages
            if (total <= 0) {
                throw IllegalStateException("PDF has 0 pages.")
            }
            val wmFont = UnicodePdfFontHelper.loadUiSans(context, doc)
            val wmText = UnicodePdfFontHelper.safePdfText(wmFont, config.watermarkText.trim())

            for (i in 0 until total) {
                val page = doc.getPage(i)
                val transform = VisualPdfTransform.fromPage(page)
                val visW = transform.visualWidth
                val visH = transform.visualHeight

                PDPageContentStream(
                    doc,
                    page,
                    PDPageContentStream.AppendMode.APPEND,
                    true,
                    true
                ).use { cs ->
                    if (wmText.isNotBlank()) {
                        val gs = PDExtendedGraphicsState().apply {
                            nonStrokingAlphaConstant = config.watermarkOpacity.coerceIn(0.06f, 0.65f)
                        }
                        cs.setGraphicsStateParameters(gs)
                        cs.setNonStrokingColor(140, 38, 32)
                        val fontSize = config.watermarkFontSize.coerceIn(18f, 84f)
                        val textWidth = runCatching { wmFont.getStringWidth(wmText) / 1000f * fontSize }
                            .getOrDefault(wmText.length * fontSize * 0.52f)

                        val matrix = transform.toPdfContentMatrix(
                            vx = visW / 2f,
                            vy = visH / 2f,
                            localAngleDeg = config.watermarkAngleDeg.toDouble()
                        )
                        matrix.translate(-textWidth / 2f, -fontSize / 3f)

                        cs.beginText()
                        cs.setFont(wmFont, fontSize)
                        cs.setTextMatrix(matrix)
                        cs.showText(wmText)
                        cs.endText()
                    }

                    if (config.addPageNumbers) {
                        val gsOpaque = PDExtendedGraphicsState().apply {
                            nonStrokingAlphaConstant = 0.88f
                        }
                        cs.setGraphicsStateParameters(gsOpaque)
                        cs.setNonStrokingColor(50, 56, 68)
                        val numSize = 10f
                        val label = "Page ${config.startNumber + i} of ${config.startNumber + total - 1}"
                        val labelW = runCatching { wmFont.getStringWidth(label) / 1000f * numSize }
                            .getOrDefault(label.length * numSize * 0.52f)

                        val vx = when (config.pageNumberPosition) {
                            PageNumberPosition.BOTTOM_CENTER -> ((visW - labelW) / 2f).coerceAtLeast(12f)
                            PageNumberPosition.BOTTOM_RIGHT, PageNumberPosition.TOP_RIGHT ->
                                (visW - labelW - 28f).coerceAtLeast(12f)
                        }
                        val vy = when (config.pageNumberPosition) {
                            PageNumberPosition.BOTTOM_CENTER, PageNumberPosition.BOTTOM_RIGHT -> 18f
                            PageNumberPosition.TOP_RIGHT -> (visH - 24f).coerceAtLeast(18f)
                        }

                        cs.beginText()
                        cs.setFont(wmFont, numSize)
                        cs.setTextMatrix(transform.toPdfContentMatrix(vx, vy))
                        cs.showText(label)
                        cs.endText()
                    }
                }
            }
            // Keep the source document's password protection on the stamped
            // copy instead of silently saving a decrypted file.
            doc.reapplyPasswordProtection(password)
            doc.save(destFile)
        }

            buildEntity(destFile, cleanTitle, DocumentStatus.STAMPED, password = password)
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    suspend fun compressPdf(
        inputFile: File,
        preset: CompressionPreset,
        outputTitle: String,
        password: String? = null
    ): CompressionResult = withContext(Dispatchers.IO) {
        ensureInit()
        val originalSize = inputFile.length()
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Compressed_Document")
        val destFile = createUniqueWorkspaceFile(cleanTitle)
        val tempRecompressed = File(cacheTempDir, "cmp_${System.nanoTime()}.pdf")
        var recompressedCount = 0
        // The same image XObject is frequently referenced from several pages'
        // resource dictionaries; PDFBox resolves every reference to the same
        // underlying COSStream, so the loop below can encounter one stream
        // more than once. Count each distinct stream only once.
        val countedImageStreams = mutableSetOf<COSStream>()

        try {
            loadPdf(inputFile, password).use { doc ->
                for (page in doc.pages) {
                    val resources = page.resources ?: continue
                    for (name in resources.xObjectNames.toList()) {
                        val xObj = runCatching { resources.getXObject(name) }.getOrNull()
                        if (xObj is PDImageXObject) {
                            if (xObj.softMask != null) continue
                            val bmp = runCatching { xObj.image }.getOrNull() ?: continue
                            var scaled: Bitmap? = null
                            try {
                                // Bitmap.hasAlpha() is true for practically every
                                // ARGB_8888 bitmap PDFBox-Android produces (see
                                // hasRealTransparency), so trusting the flag alone
                                // made the compressor skip nearly all images.
                                if (bmp.hasAlpha() && hasRealTransparency(bmp)) continue
                                val maxSide = maxOf(bmp.width, bmp.height)
                                val encodeTarget = if (maxSide > preset.maxImageDim) {
                                    val ratio = preset.maxImageDim.toFloat() / maxSide.toFloat()
                                    Bitmap.createScaledBitmap(
                                        bmp,
                                        (bmp.width * ratio).toInt().coerceAtLeast(16),
                                        (bmp.height * ratio).toInt().coerceAtLeast(16),
                                        true
                                    ).also { scaled = it }
                                } else {
                                    bmp
                                }
                                val compressedImg = JPEGFactory.createFromImage(doc, encodeTarget, preset.jpegQuality)
                                resources.put(name, compressedImg)
                                if (countedImageStreams.add(xObj.cosObject)) {
                                    recompressedCount++
                                }
                            } finally {
                                if (scaled != null && scaled !== bmp) scaled?.recycle()
                                // Never recycle bmp: PDImageXObject caches the
                                // decoded bitmap in a SoftReference and returns the
                                // same instance for every resource dictionary that
                                // references this COSStream — recycling it corrupts
                                // later iterations and any later rendering.
                            }
                        }
                    }
                }
                // The recompressed copy keeps the source document's password
                // protection instead of silently becoming a decrypted file.
                doc.reapplyPasswordProtection(password)
                doc.save(tempRecompressed)
            }

            // Never inflate a pure-vector or 1-bit monochrome PDF when JPEG re-encoding ends up larger
            if (tempRecompressed.exists() && (tempRecompressed.length() < originalSize || !password.isNullOrEmpty())) {
                tempRecompressed.copyTo(destFile, overwrite = true)
            } else {
                inputFile.copyTo(destFile, overwrite = true)
                recompressedCount = 0
            }

            val compressedSize = destFile.length()
            val entity = buildEntity(destFile, cleanTitle, DocumentStatus.COMPRESSED, password = password)
            CompressionResult(
                document = entity,
                originalBytes = originalSize,
                compressedBytes = compressedSize,
                imagesRecompressed = recompressedCount
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        } finally {
            tempRecompressed.delete()
        }
    }

    suspend fun renderSinglePdfPageToImageFile(
        inputFile: File,
        pageIndex: Int,
        format: ExportImageFormat,
        widthPx: Int,
        baseName: String,
        password: String? = null,
        forShare: Boolean = false
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        val safeBase = WorkspacePathGuard.sanitizeFileName(baseName, fallback = "Page", maxLen = 40)
        val targetDir = if (forShare) {
            File(context.cacheDir, "exports").apply { mkdirs() }
        } else {
            cacheTempDir
        }
        val outFile = File(targetDir, "${safeBase}_p${pageIndex + 1}_${WorkspacePathGuard.nextUniqueSuffix()}.${format.extension}")
        var tempDecrypted: File? = null
        try {
            val target = resolveDecryptedTemp(inputFile, password)?.also { tempDecrypted = it } ?: inputFile
            ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) throw IllegalStateException("PDF has no pages.")
                    val safeIdx = pageIndex.coerceIn(0, renderer.pageCount - 1)
                    renderer.openPage(safeIdx).use { page ->
                        val bmpSize = PdfBitmapSizer.calculatePageRenderSize(
                            pageWidth = page.width,
                            pageHeight = page.height,
                            targetWidthPx = widthPx.coerceIn(480, 3200)
                        )
                        val bmp = Bitmap.createBitmap(bmpSize.width, bmpSize.height, Bitmap.Config.ARGB_8888)
                        try {
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            FileOutputStream(outFile).use { fos ->
                                bmp.compress(format.compressFormat, format.quality, fos)
                            }
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
            }
            outFile
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            throw t
        } finally {
            tempDecrypted?.delete()
        }
    }

    suspend fun renderPdfPagesToImageZip(
        inputFile: File,
        pageIndices: List<Int>,
        format: ExportImageFormat,
        widthPx: Int,
        baseName: String,
        password: String? = null,
        forShare: Boolean = false
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        require(pageIndices.isNotEmpty()) { "Select at least one page to export." }
        val safeBase = WorkspacePathGuard.sanitizeFileName(baseName, fallback = "Pages", maxLen = 40)
        val targetDir = if (forShare) {
            File(context.cacheDir, "exports").apply { mkdirs() }
        } else {
            cacheTempDir
        }
        val zipFile = File(targetDir, "${safeBase}_images_${WorkspacePathGuard.nextUniqueSuffix()}.zip")
        var tempDecrypted: File? = null
        try {
            val target = resolveDecryptedTemp(inputFile, password)?.also { tempDecrypted = it } ?: inputFile
            ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) throw IllegalStateException("PDF has no pages.")
                    val validIndices = pageIndices.filter { it in 0 until renderer.pageCount }.distinct()
                    require(validIndices.isNotEmpty()) { "Selected pages are out of range." }
                    ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                        val padLen = renderer.pageCount.toString().length.coerceAtLeast(2)
                        validIndices.forEach { idx ->
                            renderer.openPage(idx).use { page ->
                                val bmpSize = PdfBitmapSizer.calculatePageRenderSize(
                                    pageWidth = page.width,
                                    pageHeight = page.height,
                                    targetWidthPx = widthPx.coerceIn(480, 3200)
                                )
                                val bmp = Bitmap.createBitmap(bmpSize.width, bmpSize.height, Bitmap.Config.ARGB_8888)
                                val baos = ByteArrayOutputStream()
                                try {
                                    bmp.eraseColor(Color.WHITE)
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    bmp.compress(format.compressFormat, format.quality, baos)
                                } finally {
                                    bmp.recycle()
                                }

                                val pageNumStr = (idx + 1).toString().padStart(padLen, '0')
                                val entryName = "${safeBase}_page_$pageNumStr.${format.extension}"
                                zos.putNextEntry(ZipEntry(entryName))
                                zos.write(baos.toByteArray())
                                zos.closeEntry()
                            }
                        }
                    }
                }
            }
            zipFile
        } catch (t: Throwable) {
            runCatching { zipFile.delete() }
            throw t
        } finally {
            tempDecrypted?.delete()
        }
    }

    private fun resolveDecryptedTemp(inputFile: File, password: String?): File? {
        if (password.isNullOrEmpty()) return null
        val tmp = File(cacheTempDir, "imgexp_${System.nanoTime()}.pdf")
        try {
            PDDocument.load(inputFile, password).use { doc ->
                doc.isAllSecurityToBeRemoved = true
                doc.save(tmp)
            }
            return tmp
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    /**
     * PDFBox-Android decodes most Flate/raw image XObjects into manually created
     * ARGB_8888 bitmaps whose [Bitmap.hasAlpha] flag is true even when every pixel
     * is fully opaque (SampledImageReader never calls setHasAlpha(false)). Scanning
     * the actual pixels is the only reliable way to tell genuinely transparent images
     * (which JPEG re-encoding would ruin) from fully opaque ones.
     */
    private fun hasRealTransparency(bmp: Bitmap): Boolean {
        val width = bmp.width
        if (width <= 0 || bmp.height <= 0) return false
        val row = IntArray(width)
        for (y in 0 until bmp.height) {
            bmp.getPixels(row, 0, width, 0, y, width, 1)
            for (x in 0 until width) {
                if ((row[x] ushr 24) != 0xFF) return true
            }
        }
        return false
    }

    /**
     * PDDocument.importPage() shallow-copies the page dictionary, which drops
     * /Resources inherited from the parent /Pages node; the imported page then
     * renders blank (pdfbox-android logs a warning about this from inside its own
     * importPage, and its Splitter compensates in the same way). Re-attach the
     * resolved inherited resources after importing.
     */
    private fun importPagePreservingResources(outDoc: PDDocument, sourcePage: PDPage): PDPage {
        val imported = outDoc.importPage(sourcePage)
        if (!sourcePage.cosObject.containsKey(COSName.RESOURCES)) {
            val inherited = sourcePage.resources
            if (inherited != null) {
                imported.setResources(inherited)
            }
        }
        return imported
    }

    private fun loadPdf(file: File, password: String?): PDDocument {
        return if (!password.isNullOrEmpty()) {
            PDDocument.load(file, password)
        } else {
            PDDocument.load(file)
        }
    }

    private fun copyDocumentOutline(sourceDoc: PDDocument, outDoc: PDDocument) {
        val srcOutline = runCatching { sourceDoc.documentCatalog.documentOutline }.getOrNull() ?: return
        if (!srcOutline.hasChildren()) return
        val sourcePages = sourceDoc.pages.toList()
        val destOutline = PDDocumentOutline()
        copyOutlineChildren(srcOutline, destOutline, sourceDoc, sourcePages, outDoc)
        if (destOutline.hasChildren()) {
            outDoc.documentCatalog.documentOutline = destOutline
        }
    }

    private fun copyOutlineChildren(
        srcParent: PDOutlineNode,
        dstParent: PDOutlineNode,
        sourceDoc: PDDocument,
        sourcePages: List<PDPage>,
        outDoc: PDDocument
    ) {
        for (srcItem in srcParent.children()) {
            val title = srcItem.title ?: continue
            val cloned = PDOutlineItem().apply {
                this.title = title
                this.isBold = srcItem.isBold
                this.isItalic = srcItem.isItalic
            }
            val destPage = runCatching { srcItem.findDestinationPage(sourceDoc) }.getOrNull()
            if (destPage != null) {
                val pageIndex = sourcePages.indexOf(destPage)
                if (pageIndex in 0 until outDoc.numberOfPages) {
                    cloned.setDestination(outDoc.getPage(pageIndex))
                }
            }
            dstParent.addLast(cloned)
            if (srcItem.hasChildren()) {
                copyOutlineChildren(srcItem, cloned, sourceDoc, sourcePages, outDoc)
            }
        }
    }

    private fun matchPiiCategory(lineText: String): String? = matchPiiCategoryLine(lineText)

    private suspend fun recognizeVisionText(
        recognizer: com.google.mlkit.vision.text.TextRecognizer,
        bitmap: Bitmap
    ): Text = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            .addOnFailureListener { exc ->
                if (cont.isActive) cont.resumeWithException(exc)
            }
    }

    private fun buildEntity(
        file: File,
        title: String,
        status: DocumentStatus,
        hasOcrText: Boolean = false,
        extractedText: String = "",
        password: String? = null
    ): DocumentEntity {
        var pageCount = 0
        var isEncrypted = false
        runCatching {
            loadPdf(file, password).use { doc ->
                pageCount = doc.numberOfPages
                isEncrypted = !password.isNullOrEmpty()
            }
        }
        return DocumentEntity(
            title = title,
            filePath = file.absolutePath,
            fileSizeBytes = file.length(),
            pageCount = pageCount,
            sha256 = computeSha256(file),
            status = (if (isEncrypted) DocumentStatus.LOCKED else status).name,
            isEncrypted = isEncrypted,
            isSigned = false,
            hasOcrText = hasOcrText,
            extractedText = extractedText
        )
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var read = input.read(buf)
            while (read > 0) {
                digest.update(buf, 0, read)
                read = input.read(buf)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun createUniqueWorkspaceFile(baseTitle: String): File {
        val safeName = WorkspacePathGuard.sanitizeFileName(baseTitle, fallback = "Document")
        return File(workspaceDir, "${safeName}_${WorkspacePathGuard.nextUniqueSuffix()}.pdf")
    }

    companion object {
        private val EMAIL_REGEX = Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
        private val PHONE_REGEX = Regex("""(\+?\d{1,3}[\s.-]?)?\(?\d{3}\)?[\s.-]?\d{3}[\s.-]?\d{4}""")
        private val SSN_REGEX = Regex("""\b\d{3}-\d{2}-\d{4}\b""")
        private val CARD_REGEX = Regex("""\b(?:\d{4}[\s-]?){3}\d{4}\b""")
        private val AADHAAR_REGEX = Regex("""\b[2-9]\d{3}[\s-]?\d{4}[\s-]?\d{4}\b""")

        private val VERHOEFF_D = arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9),
            intArrayOf(1, 2, 3, 4, 0, 6, 7, 8, 9, 5),
            intArrayOf(2, 3, 4, 0, 1, 7, 8, 9, 5, 6),
            intArrayOf(3, 4, 0, 1, 2, 8, 9, 5, 6, 7),
            intArrayOf(4, 0, 1, 2, 3, 9, 5, 6, 7, 8),
            intArrayOf(5, 9, 8, 7, 6, 0, 4, 3, 2, 1),
            intArrayOf(6, 5, 9, 8, 7, 1, 0, 4, 3, 2),
            intArrayOf(7, 6, 5, 9, 8, 2, 1, 0, 4, 3),
            intArrayOf(8, 7, 6, 5, 9, 3, 2, 1, 0, 4),
            intArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 0)
        )
        private val VERHOEFF_P = arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9),
            intArrayOf(1, 5, 7, 6, 2, 8, 3, 0, 9, 4),
            intArrayOf(5, 8, 0, 3, 7, 9, 6, 1, 4, 2),
            intArrayOf(8, 9, 1, 6, 0, 4, 3, 5, 2, 7),
            intArrayOf(9, 4, 5, 3, 1, 2, 6, 8, 7, 0),
            intArrayOf(4, 2, 8, 6, 5, 7, 3, 9, 0, 1),
            intArrayOf(2, 7, 9, 3, 8, 0, 6, 4, 1, 5),
            intArrayOf(7, 0, 4, 6, 9, 1, 3, 2, 5, 8)
        )

        internal fun isValidVerhoeffAadhaar(raw: String): Boolean {
            val digits = raw.filter { it.isDigit() }
            if (digits.length != 12 || digits.first() !in '2'..'9') return false
            var c = 0
            for (i in digits.indices) {
                val digit = digits[digits.length - 1 - i] - '0'
                c = VERHOEFF_D[c][VERHOEFF_P[i % 8][digit]]
            }
            return c == 0
        }

        internal fun matchPiiCategoryLine(lineText: String): String? {
            return when {
                EMAIL_REGEX.containsMatchIn(lineText) -> "Email"
                SSN_REGEX.containsMatchIn(lineText) -> "SSN"
                CARD_REGEX.containsMatchIn(lineText) -> "Card"
                AADHAAR_REGEX.findAll(lineText).any { isValidVerhoeffAadhaar(it.value) } -> "Aadhaar"
                PHONE_REGEX.containsMatchIn(lineText) -> "Phone"
                else -> null
            }
        }
    }
}
