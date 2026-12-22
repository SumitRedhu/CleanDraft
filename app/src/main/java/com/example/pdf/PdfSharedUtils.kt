package com.example.pdf

import android.graphics.Bitmap
import com.example.data.local.SecureFileWiper
import com.example.data.local.WorkspacePathGuard
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun loadPdfDocument(file: File, password: String?): PDDocument =
    if (!password.isNullOrEmpty()) {
        PDDocument.load(file, password)
    } else {
        PDDocument.load(file)
    }

/**
 * PDDocument.importPage() shallow-copies the page dictionary, which drops
 * /Resources inherited from the parent /Pages node; the imported page then
 * renders blank. Re-attach the resolved inherited resources after importing.
 */
internal fun importPagePreservingResources(outDoc: PDDocument, sourcePage: PDPage): PDPage {
    val imported = outDoc.importPage(sourcePage)
    if (!sourcePage.cosObject.containsKey(COSName.RESOURCES)) {
        val inherited = sourcePage.resources
        if (inherited != null) {
            imported.setResources(inherited)
        }
    }
    return imported
}

internal fun computeSha256Hex(file: File): String {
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

internal suspend fun recognizeVisionText(
    recognizer: TextRecognizer,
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

/**
 * Sweeps stale temp files in [tempDir] and, if [password] is provided, writes a
 * temporary decrypted copy under a random filename for APIs (like PdfRenderer) that
 * cannot open encrypted PDFs in memory. Callers must pass the returned file to
 * [SecureFileWiper.secureDelete] in a finally block.
 */
internal fun createDecryptedTempPdf(
    inputFile: File,
    password: String?,
    tempDir: File,
    prefix: String = "unlock_"
): File? {
    SecureFileWiper.sweepStaleFiles(tempDir)
    if (password.isNullOrEmpty()) return null
    val tmp = File(tempDir, "${prefix}${WorkspacePathGuard.nextUniqueSuffix()}.pdf")
    return try {
        PDDocument.load(inputFile, password).use { doc ->
            doc.isAllSecurityToBeRemoved = true
            doc.save(tmp)
        }
        tmp
    } catch (t: Throwable) {
        SecureFileWiper.secureDelete(tmp)
        throw t
    }
}

internal fun copyDocumentOutline(sourceDoc: PDDocument, outDoc: PDDocument) {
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
