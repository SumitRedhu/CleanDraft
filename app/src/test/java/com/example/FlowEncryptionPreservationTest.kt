package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.pdf.CompressionPreset
import com.example.pdf.MarkupKind
import com.example.pdf.PageEditSpec
import com.example.pdf.PageMarkupBox
import com.example.pdf.PageNumberPosition
import com.example.pdf.PdfEngine
import com.example.pdf.PdfProToolsEngine
import com.example.pdf.SignatureStroke
import com.example.pdf.StampConfig
import com.example.pdf.NormPoint
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Regression tests for the third review batch: every flow that loads a
 * password-protected source and saves a processed workspace copy used to
 * strip the encryption (several explicitly set isAllSecurityToBeRemoved =
 * true), silently producing DECRYPTED copies. All flows now re-apply the
 * user's password before saving (scrub already did since PR #2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FlowEncryptionPreservationTest {

    private companion object {
        const val PW = "test-pass-123"
    }

    private lateinit var context: Context
    private lateinit var pdfEngine: PdfEngine
    private lateinit var proToolsEngine: PdfProToolsEngine
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // The fixtures below build PDFs directly with PDType1Font, whose static
        // initializer loads its AFM resources through PDFBoxResourceLoader —
        // the engines normally init this lazily, but our first fixture runs
        // before any engine call would have done it.
        PDFBoxResourceLoader.init(context)
        pdfEngine = PdfEngine(context)
        proToolsEngine = PdfProToolsEngine(context)
        tempDir = context.cacheDir.resolve("encryption_test").apply { mkdirs() }
    }

    // ---------------------------------------------------------------- helpers

    private fun textPdf(pages: Int): File {
        val plain = File(tempDir, "plain_${System.nanoTime()}.pdf")
        PDDocument().use { doc ->
            repeat(pages) {
                val page = PDPage(PDRectangle(400f, 400f))
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(50f, 350f)
                    cs.showText("Private text ${it + 1}")
                    cs.endText()
                }
            }
            doc.save(plain)
        }
        return encryptedCopy(plain)
    }

    private fun imagePdf(): File {
        val plain = File(tempDir, "plain_img_${System.nanoTime()}.pdf")
        PDDocument().use { doc ->
            // Noise bitmap, red=255: opaque under Robolectric AND on hardware
            // (same fixture rules as PdfProcessingFixesTest).
            val w = 800; val h = 600
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val px = IntArray(w * h)
            var seed = 0x5EED
            for (i in px.indices) {
                seed = seed * 1_103_515_245 + 12_345
                val green = (seed ushr 16) and 0xFF
                seed = seed * 1_103_515_245 + 12_345
                val blue = (seed ushr 16) and 0xFF
                px[i] = (0xFF shl 24) or (0xFF shl 16) or (green shl 8) or blue
            }
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            bmp.setHasAlpha(false)
            val img = LosslessFactory.createFromImage(doc, bmp)
            val page = PDPage(PDRectangle(400f, 300f))
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(img, 20f, 20f, 360f, 260f)
            }
            doc.save(plain)
        }
        return encryptedCopy(plain)
    }

    private fun encryptedCopy(plain: File): File {
        val encrypted = File(tempDir, "locked_${System.nanoTime()}.pdf")
        PDDocument.load(plain).use { doc ->
            doc.protect(StandardProtectionPolicy(PW, PW, AccessPermission()))
            doc.save(encrypted)
        }
        return encrypted
    }

    private fun assertStillEncrypted(file: File, expectedPages: Int) {
        assertThrows(InvalidPasswordException::class.java) {
            PDDocument.load(file)
        }
        PDDocument.load(file, PW).use { doc ->
            assertEquals(expectedPages, doc.numberOfPages)
            assertEquals(256, doc.encryption.length)
            assertTrue("encryption must use AESV2/AESV3 (version >= 4)", doc.encryption.version >= 4)
        }
    }

    // ------------------------------------------------------------ the flows

    @Test
    fun `editOrExtractPages keeps the password on the saved copy`() = runBlocking {
        val input = textPdf(pages = 2)

        val result = pdfEngine.editOrExtractPages(
            inputFile = input,
            pageSpecs = listOf(
                PageEditSpec(originalPageIndex = 1, additionalRotationDegrees = 90),
                PageEditSpec(originalPageIndex = 0, additionalRotationDegrees = 0)
            ),
            outputTitle = "EditedLocked",
            password = PW
        )

        assertStillEncrypted(File(result.filePath), expectedPages = 2)
        assertTrue("entity must report LOCKED", result.status == "LOCKED")
        assertTrue("entity must report encrypted", result.isEncrypted)
        assertEquals(2, result.pageCount)
    }

    @Test
    fun `splitIntoChunks keeps the password on every part`() = runBlocking {
        val input = textPdf(pages = 3)

        val parts = pdfEngine.splitIntoChunks(
            inputFile = input,
            pagesPerChunk = 1,
            baseTitle = "LockedPart",
            password = PW
        )

        assertEquals(3, parts.size)
        parts.forEach { part ->
            assertStillEncrypted(File(part.filePath), expectedPages = 1)
            assertTrue("part entity must report LOCKED", part.status == "LOCKED")
            assertTrue(part.isEncrypted)
        }
    }

    @Test
    fun `signPdf keeps the password on the signed copy`() = runBlocking {
        val input = textPdf(pages = 1)

        val result = pdfEngine.signPdf(
            inputFile = input,
            pageIndex = 0,
            strokes = listOf(
                SignatureStroke(listOf(NormPoint(0.1f, 0.1f), NormPoint(0.5f, 0.5f), NormPoint(0.9f, 0.2f)))
            ),
            colorArgb = 0xFF1B1B1B.toInt(),
            strokeWidthFactor = 1.4f,
            normCenterX = 0.5f,
            normCenterY = 0.4f,
            normWidth = 0.3f,
            includeAuditStamp = false,
            signerName = "",
            customAnnotation = "",
            outputTitle = "SignedLocked",
            password = PW
        )

        assertStillEncrypted(File(result.filePath), expectedPages = 1)
        assertTrue("entity must report LOCKED", result.status == "LOCKED")
        assertTrue(result.isEncrypted)
        assertTrue("signed flag must survive", result.isSigned)
    }

    @Test
    fun `applyMarkups keeps the password on the marked copy`() = runBlocking {
        val input = textPdf(pages = 1)

        // Highlight-only markup: exercises the sourceDoc save path that
        // re-applies the password before saving. (The blackout/redact path
        // shares the same helper at its outDoc save; it cannot run under
        // Robolectric because PdfRenderer's native graphics runtime is
        // not compatible with this JDK.)
        val result = proToolsEngine.applyMarkups(
            inputFile = input,
            markups = listOf(
                PageMarkupBox(
                    id = "h1",
                    pageIndex = 0,
                    kind = MarkupKind.HIGHLIGHT,
                    normLeft = 0.1f,
                    normTop = 0.1f,
                    normRight = 0.9f,
                    normBottom = 0.9f
                )
            ),
            outputTitle = "MarkedLocked",
            password = PW
        )

        assertStillEncrypted(File(result.filePath), expectedPages = 1)
        assertTrue("entity must report LOCKED", result.status == "LOCKED")
        assertTrue(result.isEncrypted)
    }

    @Test
    fun `applyWatermarkAndPageNumbers keeps the password on the stamped copy`() = runBlocking {
        val input = textPdf(pages = 2)

        val result = proToolsEngine.applyWatermarkAndPageNumbers(
            inputFile = input,
            config = StampConfig(
                watermarkText = "CONFIDENTIAL",
                addPageNumbers = true,
                pageNumberPosition = PageNumberPosition.BOTTOM_CENTER
            ),
            outputTitle = "StampedLocked",
            password = PW
        )

        assertStillEncrypted(File(result.filePath), expectedPages = 2)
        assertTrue("entity must report LOCKED", result.status == "LOCKED")
        assertTrue(result.isEncrypted)
    }

    @Test
    fun `compressPdf keeps the password on the compressed copy`() = runBlocking {
        val input = imagePdf()

        val result = proToolsEngine.compressPdf(
            inputFile = input,
            preset = CompressionPreset.BALANCED,
            outputTitle = "CompressedLocked",
            password = PW
        )

        assertTrue("image must actually have been recompressed", result.imagesRecompressed == 1)
        assertStillEncrypted(File(result.document.filePath), expectedPages = 1)
        assertTrue("entity must report LOCKED", result.document.status == "LOCKED")
        assertTrue(result.document.isEncrypted)
    }

    @Test
    fun `plain inputs still save plain copies`() = runBlocking {
        val plain = File(tempDir, "plain_source.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle(400f, 400f))
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(50f, 350f)
                cs.showText("No protection needed")
                cs.endText()
            }
            doc.save(plain)
        }

        val result = pdfEngine.editOrExtractPages(
            inputFile = plain,
            pageSpecs = listOf(PageEditSpec(originalPageIndex = 0, additionalRotationDegrees = 0)),
            outputTitle = "EditedPlain",
            password = null
        )

        PDDocument.load(File(result.filePath)).use { doc ->
            assertEquals(1, doc.numberOfPages)
        }
        assertTrue("plain input must stay plain", !result.isEncrypted)
        assertTrue(result.status != "LOCKED")
    }

    @Test
    fun `writeRasterizedPagesPdf protects flattened image pages with AES-256 and zero recoverable text`() {
        val out = File(tempDir, "paranoid_raster_locked.pdf")
        proToolsEngine.writeRasterizedPagesPdf(
            destFile = out,
            pageCount = 2,
            password = PW
        ) { _ ->
            val bmp = Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE)
            }
            PDRectangle(120f, 90f) to bmp
        }

        assertStillEncrypted(out, expectedPages = 2)
        PDDocument.load(out, PW).use { doc ->
            val extracted = PDFTextStripper().getText(doc).trim()
            assertTrue("rasterized pages must contain zero extractable text", extracted.isEmpty())
            assertTrue(doc.documentInformation.author.isNullOrBlank())
            assertTrue(doc.documentInformation.title.isNullOrBlank())
            assertEquals(null, doc.documentCatalog.metadata)
        }
    }

    @Test
    fun `createScrubbedExportTempCopy keeps AES-256 password on unlocked encrypted pdf`() = runBlocking {
        val input = textPdf(pages = 1)
        val tempCopy = proToolsEngine.createScrubbedExportTempCopy(
            inputFile = input,
            stripMetadata = true,
            stripScriptsAndLinks = true,
            password = PW
        )
        assertStillEncrypted(tempCopy, expectedPages = 1)
    }
}
