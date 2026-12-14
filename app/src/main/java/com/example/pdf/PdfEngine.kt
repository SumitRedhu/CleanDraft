package com.example.pdf

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.example.data.local.DocumentEntity
import com.example.data.local.DocumentStatus
import com.example.data.local.WorkspacePathGuard
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.multipdf.Splitter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed class PageRenderResult {
    data class Success(val bitmap: Bitmap, val pageCount: Int) : PageRenderResult()
    data object Locked : PageRenderResult()
    data class Error(val message: String) : PageRenderResult()
}

data class PageEditSpec(
    val originalPageIndex: Int,
    val additionalRotationDegrees: Int = 0
)

data class OcrExtractionResult(
    val text: String,
    val usedOnDeviceOcr: Boolean,
    val pagesScanned: Int
)

data class PdfSearchHit(
    val pageIndex: Int,
    val snippet: String
)

fun parseOcrPagesTranscript(transcript: String, totalPages: Int): List<String> {
    val pages = MutableList(totalPages.coerceAtLeast(1)) { "" }
    if (transcript.isBlank()) return pages
    val headerRegex = Regex("""(?m)^---\s*Page\s+(\d+)\s*---\s*$""")
    val matches = headerRegex.findAll(transcript).toList()
    if (matches.isEmpty()) {
        pages[0] = transcript.trim()
        return pages
    }
    matches.forEachIndexed { idx, match ->
        val pageNum = match.groupValues[1].toIntOrNull() ?: return@forEachIndexed
        val pageIdx = pageNum - 1
        val start = match.range.last + 1
        val end = if (idx + 1 < matches.size) matches[idx + 1].range.first else transcript.length
        if (pageIdx in pages.indices && start <= end) {
            pages[pageIdx] = transcript.substring(start, end).trim()
        }
    }
    return pages
}

fun mergeSinglePageOcrTranscript(
    existingTranscript: String,
    pageIndex: Int,
    totalPages: Int,
    pageText: String
): String {
    val cleanPageText = pageText.trim()
    val count = maxOf(totalPages, pageIndex + 1, 1)
    if (count == 1) return cleanPageText
    val pages = parseOcrPagesTranscript(existingTranscript, count).toMutableList()
    pages[pageIndex.coerceIn(0, pages.lastIndex)] = cleanPageText
    return pages.mapIndexedNotNull { idx, text ->
        if (text.isBlank()) null else "--- Page ${idx + 1} ---\n$text"
    }.joinToString("\n\n")
}

fun searchPageTexts(pageTexts: List<String>, query: String): List<PdfSearchHit> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    val hits = mutableListOf<PdfSearchHit>()
    pageTexts.forEachIndexed { pageIdx, rawText ->
        if (rawText.isBlank()) return@forEachIndexed
        var searchFrom = 0
        while (searchFrom < rawText.length) {
            val foundAt = rawText.indexOf(needle, startIndex = searchFrom, ignoreCase = true)
            if (foundAt < 0) break
            val snippetStart = (foundAt - 28).coerceAtLeast(0)
            val snippetEnd = (foundAt + needle.length + 36).coerceAtMost(rawText.length)
            val rawSnippet = rawText.substring(snippetStart, snippetEnd)
                .replace('\n', ' ')
                .replace('\r', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
            val prefix = if (snippetStart > 0) "…" else ""
            val suffix = if (snippetEnd < rawText.length) "…" else ""
            hits.add(PdfSearchHit(pageIndex = pageIdx, snippet = "$prefix$rawSnippet$suffix"))
            searchFrom = foundAt + needle.length.coerceAtLeast(1)
        }
    }
    return hits
}

enum class ScanFilterMode(val label: String, val description: String) {
    ORIGINAL("Original Color", "Keep full photo color with EXIF stripped"),
    DOCUMENT_CRISP("Crisp Document", "High-contrast grayscale for contracts & notes"),
    BW_INK("Black & White Ink", "Ultra-sharp scan look for receipts & forms")
}

class PdfEngine(private val context: Context) {

    private val workspaceDir: File by lazy {
        File(context.filesDir, "workspace").apply { if (!exists()) mkdirs() }
    }

    private val cacheTempDir: File by lazy {
        File(context.cacheDir, "pdf_tmp").apply { if (!exists()) mkdirs() }
    }

    @Volatile
    private var pdfBoxInitialized = false

    private fun ensurePdfBoxInitialized() {
        if (!pdfBoxInitialized) {
            synchronized(this) {
                if (!pdfBoxInitialized) {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    pdfBoxInitialized = true
                }
            }
        }
    }

    suspend fun importPdfFromUri(uri: Uri): DocumentEntity = withContext(Dispatchers.IO) {
        ensurePdfBoxInitialized()
        if (!WorkspacePathGuard.isSafeIncomingUri(uri, context)) {
            throw SecurityException("Blocked unsafe file URI.")
        }
        val displayName = resolveDisplayName(uri) ?: "Imported_Document.pdf"
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(displayName, fallback = "Imported_Document")
        val destFile = createUniqueWorkspaceFile(cleanTitle)

        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            } ?: throw IllegalStateException("Unable to open selected PDF.")

            if (!hasPdfMagicHeader(destFile)) {
                throw IllegalStateException("Selected file is not a valid PDF.")
            }

            inspectAndBuildEntity(
                file = destFile,
                title = cleanTitle,
                status = DocumentStatus.IMPORTED,
                requireValidPdf = true
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    suspend fun createPdfFromImages(
        uris: List<Uri>,
        title: String,
        filterMode: ScanFilterMode = ScanFilterMode.ORIGINAL
    ): DocumentEntity =
        withContext(Dispatchers.IO) {
            ensurePdfBoxInitialized()
            require(uris.isNotEmpty()) { "Select at least one image." }
            val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(title, fallback = "Scanned_Document")
            val destFile = createUniqueWorkspaceFile(cleanTitle)

            try {
                PDDocument().use { doc ->
                    uris.forEach { uri ->
                        if (!WorkspacePathGuard.isSafeIncomingUri(uri, context)) {
                            throw SecurityException("Blocked unsafe image URI.")
                        }
                        val decoded = decodeScaledBitmap(uri, maxDimension = 1800)
                            ?: return@forEach
                        var filtered: Bitmap? = null
                        try {
                            val bitmap = applyScanFilter(decoded, filterMode).also {
                                if (it !== decoded) filtered = it
                            }

                            val pageRect = if (bitmap.width > bitmap.height) {
                                PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width)
                            } else {
                                PDRectangle.A4
                            }
                            val page = PDPage(pageRect)
                            doc.addPage(page)

                            val pdImage = JPEGFactory.createFromImage(doc, bitmap, 0.88f)
                            val margin = 24f
                            val maxW = pageRect.width - margin * 2
                            val maxH = pageRect.height - margin * 2
                            val scale = minOf(maxW / pdImage.width, maxH / pdImage.height)
                            val drawW = pdImage.width * scale
                            val drawH = pdImage.height * scale
                            val drawX = (pageRect.width - drawW) / 2f
                            val drawY = (pageRect.height - drawH) / 2f

                            PDPageContentStream(doc, page).use { cs ->
                                cs.drawImage(pdImage, drawX, drawY, drawW, drawH)
                            }
                        } finally {
                            filtered?.recycle()
                            decoded.recycle()
                        }
                    }
                    if (doc.numberOfPages == 0) {
                        throw IllegalStateException("No readable images could be converted.")
                    }
                    doc.save(destFile)
                }

                inspectAndBuildEntity(
                    file = destFile,
                    title = cleanTitle,
                    status = DocumentStatus.SCANNED
                )
            } catch (t: Throwable) {
                runCatching { destFile.delete() }
                throw t
            }
        }

    private fun applyScanFilter(src: Bitmap, mode: ScanFilterMode): Bitmap {
        if (mode == ScanFilterMode.ORIGINAL) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val matrix = ColorMatrix().apply {
            setSaturation(0f)
            val contrast = if (mode == ScanFilterMode.BW_INK) 2.2f else 1.45f
            val brightness = if (mode == ScanFilterMode.BW_INK) -115f else -38f
            val contrastMatrix = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, brightness,
                    0f, contrast, 0f, 0f, brightness,
                    0f, 0f, contrast, 0f, brightness,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            postConcat(contrastMatrix)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    suspend fun createSampleAgreementPdf(): DocumentEntity = withContext(Dispatchers.IO) {
        ensurePdfBoxInitialized()
        val title = "Consulting_Agreement_Sample"
        val destFile = createUniqueWorkspaceFile(title)
        val dateStr = SimpleDateFormat("MMMM d, yyyy", Locale.US).format(Date())

        try {
            PDDocument().use { doc ->
                val pagesContent = listOf(
                    listOf(
                        "MUTUAL SERVICES & CONFIDENTIALITY AGREEMENT",
                        "Effective Date: $dateStr",
                        " ",
                        "1. Scope of Engagement",
                        "This sample agreement demonstrates lossless PDF merging, page splitting,",
                        "digital signature placement, AES password protection, and OCR extraction.",
                        " ",
                        "2. Confidentiality & Local Privacy",
                        "All document edits, page rearrangements, and optical character recognition",
                        "run directly on your device without uploading sensitive contracts.",
                        " ",
                        "3. Deliverables",
                        "Consultant shall deliver technical architecture schematics, offline storage",
                        "specifications, and verified document workflows as outlined in Exhibit A."
                    ),
                    listOf(
                        "EXHIBIT A — TECHNICAL SPECIFICATIONS",
                        " ",
                        "Section A.1 — Lossless Vector Operations",
                        "Pages merged or split preserve underlying fonts, vector paths, and links.",
                        " ",
                        "Section A.2 — Cryptographic Integrity",
                        "Each document imported or signed in CleanDraft computes a local SHA-256",
                        "checksum so tampering can be detected before sharing across platforms.",
                        " ",
                        "Section A.3 — Cross-Platform Sync Readiness",
                        "Normalized stroke paths and extracted OCR transcripts are stored in",
                        "portable JSON-compatible structures for future Windows and Linux clients."
                    ),
                    listOf(
                        "EXECUTION & AUTHORIZED SIGNATURES",
                        " ",
                        "IN WITNESS WHEREOF, the parties have executed this Agreement as of the",
                        "date written on Page 1. Tap 'Sign' below to place your signature on the",
                        "designated signature block.",
                        " ",
                        " ",
                        "Authorized Signatory: ___________________________________________",
                        " ",
                        "Printed Name & Title: ___________________________________________",
                        " ",
                        "Date Signed: $dateStr"
                    )
                )

                pagesContent.forEachIndexed { idx, lines ->
                    val page = PDPage(PDRectangle.LETTER)
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                        cs.newLineAtOffset(56f, 730f)
                        cs.showText(lines.first())
                        cs.endText()

                        var y = 695f
                        lines.drop(1).forEach { line ->
                            cs.beginText()
                            val isHeading = line.startsWith("1.") || line.startsWith("2.") ||
                                line.startsWith("3.") || line.startsWith("Section ")
                            cs.setFont(
                                if (isHeading) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA,
                                11.5f
                            )
                            cs.newLineAtOffset(56f, y)
                            cs.showText(line)
                            cs.endText()
                            y -= 20f
                        }

                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, 9f)
                        cs.newLineAtOffset(56f, 40f)
                        cs.showText("CleanDraft Sample Document • Page ${idx + 1} of ${pagesContent.size}")
                        cs.endText()
                    }
                }
                doc.save(destFile)
            }

            inspectAndBuildEntity(
                file = destFile,
                title = title,
                status = DocumentStatus.IMPORTED
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    suspend fun renderPageBitmap(
        file: File,
        pageIndex: Int,
        targetWidthPx: Int = 1080,
        password: String? = null
    ): PageRenderResult = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext PageRenderResult.Error("File not found on device.")

        var tempDecrypted: File? = null
        try {
            val renderTarget = if (!password.isNullOrEmpty()) {
                ensurePdfBoxInitialized()
                val tmp = File(cacheTempDir, "unlock_${System.nanoTime()}.pdf")
                tempDecrypted = tmp
                PDDocument.load(file, password).use { doc ->
                    doc.isAllSecurityToBeRemoved = true
                    doc.save(tmp)
                }
                tmp
            } else {
                file
            }

            ParcelFileDescriptor.open(renderTarget, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount == 0) {
                        return@withContext PageRenderResult.Error("PDF has 0 pages.")
                    }
                    val safeIdx = pageIndex.coerceIn(0, renderer.pageCount - 1)
                    renderer.openPage(safeIdx).use { page ->
                        val size = PdfBitmapSizer.calculatePageRenderSize(
                            pageWidth = page.width,
                            pageHeight = page.height,
                            targetWidthPx = targetWidthPx,
                            minSidePx = 120
                        )
                        val bmp = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                        try {
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            PageRenderResult.Success(bmp, renderer.pageCount)
                        } catch (t: Throwable) {
                            bmp.recycle()
                            throw t
                        }
                    }
                }
            }
        } catch (_: SecurityException) {
            PageRenderResult.Locked
        } catch (_: InvalidPasswordException) {
            PageRenderResult.Locked
        } catch (e: Exception) {
            PageRenderResult.Error(e.message ?: "Unable to render PDF page.")
        } finally {
            tempDecrypted?.delete()
        }
    }

    suspend fun verifyPdfPassword(file: File, password: String): Boolean =
        verifyPdfPasswordAndPageCount(file, password) != null

    suspend fun verifyPdfPasswordAndPageCount(file: File, password: String): Int? = withContext(Dispatchers.IO) {
        if (!file.exists() || password.isEmpty()) return@withContext null
        ensurePdfBoxInitialized()
        try {
            PDDocument.load(file, password).use { doc ->
                doc.numberOfPages.coerceAtLeast(0)
            }
        } catch (_: InvalidPasswordException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun mergePdfs(
        inputFiles: List<File>,
        outputTitle: String
    ): DocumentEntity = withContext(Dispatchers.IO) {
        ensurePdfBoxInitialized()
        require(inputFiles.size >= 2) { "Select at least 2 PDFs to merge." }
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Merged_Document")
        val destFile = createUniqueWorkspaceFile(cleanTitle)

        try {
            val merger = PDFMergerUtility().apply {
                destinationFileName = destFile.absolutePath
                inputFiles.forEach { file ->
                    if (!file.exists()) throw IllegalStateException("Missing file: ${file.name}")
                    addSource(file)
                }
            }
            merger.mergeDocuments(
                MemoryUsageSetting.setupMixed(24L * 1024L * 1024L).setTempDir(cacheTempDir)
            )

            inspectAndBuildEntity(
                file = destFile,
                title = cleanTitle,
                status = DocumentStatus.MERGED
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    suspend fun editOrExtractPages(
        inputFile: File,
        pageSpecs: List<PageEditSpec>,
        outputTitle: String,
        status: DocumentStatus = DocumentStatus.SPLIT,
        password: String? = null
    ): DocumentEntity = withContext(Dispatchers.IO) {
        ensurePdfBoxInitialized()
        require(pageSpecs.isNotEmpty()) { "Select at least 1 page." }
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Extracted_Pages")
        val destFile = createUniqueWorkspaceFile(cleanTitle)

        try {
            loadPdfDocument(inputFile, password).use { sourceDoc ->
                if (sourceDoc.numberOfPages <= 0) {
                    throw IllegalStateException("PDF has 0 pages.")
                }
                PDDocument().use { outDoc ->
                    pageSpecs.forEach { spec ->
                        if (spec.originalPageIndex !in 0 until sourceDoc.numberOfPages) {
                            throw IllegalStateException("Selected page ${spec.originalPageIndex + 1} is out of range.")
                        }
                        val page = sourceDoc.getPage(spec.originalPageIndex)
                        val imported = importPagePreservingResources(outDoc, page)
                        val newRot = (imported.rotation + spec.additionalRotationDegrees) % 360
                        imported.rotation = if (newRot < 0) newRot + 360 else newRot
                    }
                    // The source was decrypted in memory with the user's
                    // password; the processed copy must not silently become
                    // an unprotected file.
                    outDoc.reapplyPasswordProtection(password)
                    outDoc.save(destFile)
                }
            }

            inspectAndBuildEntity(
                file = destFile,
                title = cleanTitle,
                status = status,
                password = password
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    suspend fun splitIntoChunks(
        inputFile: File,
        pagesPerChunk: Int,
        baseTitle: String,
        password: String? = null
    ): List<DocumentEntity> = withContext(Dispatchers.IO) {
        ensurePdfBoxInitialized()
        require(pagesPerChunk >= 1) { "Pages per split must be at least 1." }
        val cleanBase = WorkspacePathGuard.sanitizeDisplayTitle(baseTitle, fallback = "Split")
        val results = mutableListOf<DocumentEntity>()
        val createdFiles = mutableListOf<File>()

        try {
            loadPdfDocument(inputFile, password).use { sourceDoc ->
                val splitter = Splitter().apply {
                    setSplitAtPage(pagesPerChunk)
                }
                val splitDocs = splitter.split(sourceDoc)
                splitDocs.forEachIndexed { index, partDoc ->
                    partDoc.use { doc ->
                        val partTitle = WorkspacePathGuard.sanitizeDisplayTitle("${cleanBase}_Part_${index + 1}", fallback = "Split_Part_${index + 1}")
                        val destFile = createUniqueWorkspaceFile(partTitle)
                        createdFiles.add(destFile)
                        // Re-apply the user's password so split parts keep the
                        // source document's protection instead of being saved
                        // as decrypted copies.
                        doc.reapplyPasswordProtection(password)
                        doc.save(destFile)
                        results.add(
                            inspectAndBuildEntity(
                                file = destFile,
                                title = partTitle,
                                status = DocumentStatus.SPLIT,
                                password = password
                            )
                        )
                    }
                }
            }
            results
        } catch (t: Throwable) {
            createdFiles.forEach { runCatching { it.delete() } }
            throw t
        }
    }

    suspend fun signPdf(
        inputFile: File,
        pageIndex: Int,
        strokes: List<SignatureStroke>,
        colorArgb: Int,
        strokeWidthFactor: Float,
        normCenterX: Float,
        normCenterY: Float,
        normWidth: Float,
        includeAuditStamp: Boolean,
        signerName: String,
        customAnnotation: String,
        outputTitle: String,
        password: String? = null
    ): DocumentEntity = withContext(Dispatchers.IO) {
        ensurePdfBoxInitialized()
        require(strokes.isNotEmpty()) { "Draw or pick a signature first." }
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Signed_Document")
        val destFile = createUniqueWorkspaceFile(cleanTitle)

        val sigBitmap = SignatureStrokeCodec.renderSignatureBitmap(
            strokes = strokes,
            colorArgb = colorArgb,
            strokeWidthFactor = strokeWidthFactor,
            widthPx = 720,
            heightPx = 300
        )

        try {
            loadPdfDocument(inputFile, password).use { doc ->
                if (doc.numberOfPages <= 0) {
                    throw IllegalStateException("PDF has 0 pages.")
                }
                val safeIdx = pageIndex.coerceIn(0, doc.numberOfPages - 1)
                val page = doc.getPage(safeIdx)
                val transform = VisualPdfTransform.fromPage(page)
                val visW = transform.visualWidth
                val visH = transform.visualHeight

                val sigW = (visW * normWidth.coerceIn(0.12f, 0.7f))
                val sigH = sigW * (sigBitmap.height.toFloat() / sigBitmap.width.toFloat())
                val visCenterX = normCenterX.coerceIn(0.08f, 0.92f) * visW
                val visCenterY = (1f - normCenterY.coerceIn(0.08f, 0.92f)) * visH
                val drawVX = (visCenterX - sigW / 2f).coerceIn(8f, (visW - sigW - 8f).coerceAtLeast(8f))
                val drawVY = (visCenterY - sigH / 2f).coerceIn(28f, (visH - sigH - 8f).coerceAtLeast(28f))

                val pdImage = LosslessFactory.createFromImage(doc, sigBitmap)
                val imgMatrix = transform.toPdfContentMatrix(drawVX, drawVY).apply {
                    scale(sigW, sigH)
                }
                PDPageContentStream(
                    doc,
                    page,
                    PDPageContentStream.AppendMode.APPEND,
                    true,
                    true
                ).use { cs ->
                    cs.drawImage(pdImage, imgMatrix)

                    if (includeAuditStamp || customAnnotation.isNotBlank()) {
                        val dateStamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                        val labelParts = buildList {
                            if (signerName.isNotBlank()) add("Signed by $signerName")
                            if (includeAuditStamp) add(dateStamp)
                            if (customAnnotation.isNotBlank()) add(customAnnotation.trim())
                        }
                        val stampFont = UnicodePdfFontHelper.loadUiSans(context, doc)
                        val stampLine = UnicodePdfFontHelper.safePdfText(
                            stampFont,
                            labelParts.joinToString(" • ").take(90)
                        )
                        val stampVY = (drawVY - 11f).coerceAtLeast(8f)
                        cs.beginText()
                        cs.setFont(stampFont, 8.5f)
                        cs.setNonStrokingColor(60, 68, 82)
                        cs.setTextMatrix(transform.toPdfContentMatrix(drawVX, stampVY))
                        cs.showText(stampLine)
                        cs.endText()
                    }
                }
                doc.reapplyPasswordProtection(password)
                doc.save(destFile)
            }

            inspectAndBuildEntity(
                file = destFile,
                title = cleanTitle,
                status = DocumentStatus.SIGNED,
                isSigned = true,
                password = password
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        } finally {
            sigBitmap.recycle()
        }
    }

    suspend fun protectPdfWithPassword(
        inputFile: File,
        userPassword: String,
        allowPrinting: Boolean,
        allowCopying: Boolean,
        outputTitle: String
    ): DocumentEntity = withContext(Dispatchers.IO) {
        ensurePdfBoxInitialized()
        require(userPassword.length >= 4) { "Password must be at least 4 characters." }
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Protected_Document")
        val destFile = createUniqueWorkspaceFile(cleanTitle)

        try {
            PDDocument.load(inputFile).use { doc ->
                val ap = AccessPermission().apply {
                    setCanPrint(allowPrinting)
                    setCanExtractContent(allowCopying)
                    setCanModify(false)
                    setCanModifyAnnotations(false)
                }
                val spp = StandardProtectionPolicy(userPassword, userPassword, ap).apply {
                    encryptionKeyLength = 256
                    isPreferAES = true
                    permissions = ap
                }
                doc.protect(spp)
                doc.save(destFile)
            }

            inspectAndBuildEntity(
                file = destFile,
                title = cleanTitle,
                status = DocumentStatus.LOCKED,
                password = userPassword
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    suspend fun unlockPdfWithPassword(
        inputFile: File,
        password: String,
        outputTitle: String
    ): DocumentEntity = withContext(Dispatchers.IO) {
        ensurePdfBoxInitialized()
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "Unlocked_Document")
        val destFile = createUniqueWorkspaceFile(cleanTitle)

        try {
            PDDocument.load(inputFile, password).use { doc ->
                doc.isAllSecurityToBeRemoved = true
                doc.save(destFile)
            }

            inspectAndBuildEntity(
                file = destFile,
                title = cleanTitle,
                status = DocumentStatus.IMPORTED
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    suspend fun extractTextHybrid(
        inputFile: File,
        pageIndex: Int?,
        useDeepOcr: Boolean,
        password: String? = null
    ): OcrExtractionResult = withContext(Dispatchers.IO) {
        ensurePdfBoxInitialized()
        val embeddedResult: Pair<String, Int>? = if (!useDeepOcr) {
            try {
                val doc = if (!password.isNullOrEmpty()) {
                    PDDocument.load(inputFile, password)
                } else {
                    PDDocument.load(inputFile)
                }
                doc.use { pd ->
                    val stripper = PDFTextStripper()
                    if (pageIndex != null) {
                        stripper.startPage = pageIndex + 1
                        stripper.endPage = pageIndex + 1
                    }
                    val text = stripper.getText(pd).trim()
                    val count = if (pageIndex != null) 1 else pd.numberOfPages.coerceAtLeast(0)
                    text to count
                }
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        if (embeddedResult != null && embeddedResult.first.isNotBlank() && !useDeepOcr) {
            return@withContext OcrExtractionResult(
                text = embeddedResult.first,
                usedOnDeviceOcr = false,
                pagesScanned = embeddedResult.second
            )
        }

        // Run ML Kit on-device OCR across rendered PDF pages
        var tempDecrypted: File? = null
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val targetFile = if (!password.isNullOrEmpty()) {
                val tmp = File(cacheTempDir, "ocr_${System.nanoTime()}.pdf")
                tempDecrypted = tmp
                PDDocument.load(inputFile, password).use { doc ->
                    doc.isAllSecurityToBeRemoved = true
                    doc.save(tmp)
                }
                tmp
            } else {
                inputFile
            }

            val builder = StringBuilder()
            var scannedCount = 0
            ParcelFileDescriptor.open(targetFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) {
                        return@withContext OcrExtractionResult(
                            text = "",
                            usedOnDeviceOcr = true,
                            pagesScanned = 0
                        )
                    }
                    val indices = if (pageIndex != null) {
                        listOf(pageIndex.coerceIn(0, renderer.pageCount - 1))
                    } else {
                        (0 until renderer.pageCount).toList()
                    }
                    indices.forEach { idx ->
                        renderer.openPage(idx).use { page ->
                            val size = PdfBitmapSizer.calculatePageRenderSize(
                                pageWidth = page.width,
                                pageHeight = page.height,
                                targetWidthPx = 1400
                            )
                            val bmp = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                            val pageText = try {
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                recognizeTextFromBitmap(recognizer, bmp)
                            } finally {
                                bmp.recycle()
                            }
                            scannedCount++
                            if (indices.size > 1) {
                                builder.append("--- Page ${idx + 1} ---\n")
                            }
                            builder.append(pageText.ifBlank { "[No text detected on this page]" })
                            builder.append("\n\n")
                        }
                    }
                }
            }
            OcrExtractionResult(
                text = builder.toString().trim(),
                usedOnDeviceOcr = true,
                pagesScanned = scannedCount
            )
        } finally {
            recognizer.close()
            tempDecrypted?.delete()
        }
    }

    suspend fun extractPerPageText(
        inputFile: File,
        password: String? = null,
        cachedOcrText: String = ""
    ): List<String> = withContext(Dispatchers.IO) {
        ensurePdfBoxInitialized()
        loadPdfDocument(inputFile, password).use { doc ->
            val count = doc.numberOfPages.coerceAtLeast(1)
            val ocrFallback = parseOcrPagesTranscript(cachedOcrText, count)
            val stripper = PDFTextStripper()
            (0 until count).map { idx ->
                val embedded = runCatching {
                    stripper.startPage = idx + 1
                    stripper.endPage = idx + 1
                    stripper.getText(doc).trim()
                }.getOrDefault("")
                if (embedded.isNotBlank()) embedded else ocrFallback.getOrElse(idx) { "" }
            }
        }
    }

    suspend fun extractTextFromImageUri(uri: Uri): String = withContext(Dispatchers.IO) {
        if (!WorkspacePathGuard.isSafeIncomingUri(uri, context)) {
            throw SecurityException("Blocked unsafe image URI.")
        }
        val bitmap = decodeScaledBitmap(uri, maxDimension = 1800)
            ?: throw IllegalStateException("Could not decode image.")
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            recognizeTextFromBitmap(recognizer, bitmap).trim()
        } finally {
            bitmap.recycle()
            recognizer.close()
        }
    }

    suspend fun exportFileToUri(sourceFile: File, destUri: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(destUri)?.use { output ->
            sourceFile.inputStream().use { input ->
                input.copyTo(output)
            }
        } ?: throw IllegalStateException("Could not write to destination.")
    }

    suspend fun exportTextToUri(text: String, destUri: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(destUri)?.use { output ->
            output.write(text.toByteArray(Charsets.UTF_8))
        } ?: throw IllegalStateException("Could not write text file.")
    }

    fun buildSharePdfIntent(file: File, title: String): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "$title.pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    suspend fun buildShareTextIntent(title: String, text: String): Intent = withContext(Dispatchers.IO) {
        if (text.length <= 100_000) {
            return@withContext Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "$title OCR")
                putExtra(Intent.EXTRA_TEXT, text)
            }
        }
        val exportsDir = File(context.cacheDir, "exports").apply { if (!exists()) mkdirs() }
        val safeTitle = WorkspacePathGuard.sanitizeFileName(title, fallback = "OCR_Transcript", maxLen = 40)
        val outFile = File(exportsDir, "${safeTitle}_OCR_${WorkspacePathGuard.nextUniqueSuffix()}.txt")
        try {
            outFile.writeText(text, Charsets.UTF_8)
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            throw t
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            outFile
        )
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "${safeTitle}_OCR.txt")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private suspend fun recognizeTextFromBitmap(
        recognizer: com.google.mlkit.vision.text.TextRecognizer,
        bitmap: Bitmap
    ): String = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result.text)
            }
            .addOnFailureListener { exc ->
                if (cont.isActive) cont.resumeWithException(exc)
            }
    }

    private fun hasPdfMagicHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 5) return false
        return try {
            file.inputStream().use { input ->
                val buf = ByteArray(1024)
                val read = input.read(buf)
                if (read < 5) return false
                String(buf, 0, read, Charsets.ISO_8859_1).contains("%PDF-")
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun inspectAndBuildEntity(
        file: File,
        title: String,
        status: DocumentStatus,
        isSigned: Boolean = false,
        requireValidPdf: Boolean = false,
        password: String? = null
    ): DocumentEntity {
        var pageCount = 0
        var isEncrypted = false
        var parseFailed = false
        try {
            loadPdfDocument(file, password).use { doc ->
                pageCount = doc.numberOfPages
                isEncrypted = doc.isEncrypted || !password.isNullOrEmpty()
            }
        } catch (_: InvalidPasswordException) {
            isEncrypted = true
            pageCount = 0
        } catch (_: Exception) {
            pageCount = countPagesSafe(file, null)
            if (pageCount <= 0) {
                parseFailed = true
            }
        }

        if (requireValidPdf && parseFailed && !isEncrypted) {
            throw IllegalStateException("Selected file is corrupt or not a readable PDF.")
        }

        val effectiveStatus = if (isEncrypted) DocumentStatus.LOCKED else status
        return DocumentEntity(
            title = title,
            filePath = file.absolutePath,
            fileSizeBytes = file.length(),
            pageCount = pageCount,
            sha256 = computeSha256(file),
            status = effectiveStatus.name,
            isEncrypted = isEncrypted,
            isSigned = isSigned || status == DocumentStatus.SIGNED
        )
    }

    private fun countPagesSafe(file: File, password: String?): Int {
        if (!password.isNullOrEmpty()) return 0
        return try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { it.pageCount }
            }
        } catch (_: Exception) {
            0
        }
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

    private fun decodeScaledBitmap(uri: Uri, maxDimension: Int): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, boundsOpts)
        }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var sampleSize = 1
        while (boundsOpts.outWidth / sampleSize > maxDimension ||
            boundsOpts.outHeight / sampleSize > maxDimension
        ) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val rawDecoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null
        return BitmapExifHelper.applyExifOrientation(context, uri, rawDecoded)
    }

    private fun loadPdfDocument(file: File, password: String?): PDDocument {
        return if (!password.isNullOrEmpty()) {
            PDDocument.load(file, password)
        } else {
            PDDocument.load(file)
        }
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

    private fun resolveDisplayName(uri: Uri): String? {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun ensurePdfExtension(name: String): String =
        if (name.lowercase(Locale.US).endsWith(".pdf")) name else "$name.pdf"

    private fun createUniqueWorkspaceFile(baseTitle: String): File {
        val safeName = WorkspacePathGuard.sanitizeFileName(baseTitle, fallback = "Document")
        return File(workspaceDir, "${safeName}_${WorkspacePathGuard.nextUniqueSuffix()}.pdf")
    }

    private fun sanitizePdfAscii(text: String): String =
        text.map { ch -> if (ch.code in 32..126) ch else ' ' }.joinToString("")
}
