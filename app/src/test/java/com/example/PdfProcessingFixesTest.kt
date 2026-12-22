package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.pdf.CompressionPreset
import com.example.pdf.PdfEngine
import com.example.pdf.PageEditSpec
import com.example.pdf.PdfProToolsEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Regression tests for the second review batch:
 *  - compression skipped nearly every image (ARGB_8888 hasAlpha false positive)
 *    and crashed on images shared by several pages (recycled cached bitmap)
 *  - importPage() dropped inherited /Resources -> blank pages in the saved copy
 *  - scrubbing metadata on an unlocked encrypted PDF silently saved a decrypted copy
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PdfProcessingFixesTest {

    private lateinit var context: Context
    private lateinit var pdfEngine: PdfEngine
    private lateinit var proToolsEngine: PdfProToolsEngine
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        pdfEngine = PdfEngine(context)
        proToolsEngine = PdfProToolsEngine(context)
        tempDir = context.cacheDir.resolve("fixes_test").apply { mkdirs() }
    }

    // ---------------------------------------------------------------- helpers

    /**
     * An opaque ARGB_8888 bitmap of NOISE, flagged as opaque (setHasAlpha(false))
     * so LosslessFactory embeds it WITHOUT a soft mask. Noise barely compresses
     * with Flate but re-encodes much smaller as JPEG, so the compressor actually
     * keeps its recompressed output (otherwise the size fallback resets the count).
     * On decode, PDFBox-Android's SampledImageReader still rebuilds it as an
     * ARGB_8888 bitmap whose hasAlpha() flag is true even though every pixel is
     * opaque — exactly the shape the old skip logic rejected.
     *
     * NOTE: the red channel is 255 because Robolectric's native graphics interprets
     * copyPixelsFromBuffer byte order differently than a device (the decoded alpha
     * byte mirrors the red channel in this environment); red=255 keeps the decoded
     * image opaque under Robolectric AND on real hardware. Only green/blue carry
     * the noise.
     */
    private fun opaqueArgbBitmap(w: Int = 800, h: Int = 600): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        var seed = 0x5EED
        val px = IntArray(w * h)
        for (i in px.indices) {
            seed = seed * 1_103_515_245 + 12_345
            val green = (seed ushr 16) and 0xFF
            seed = seed * 1_103_515_245 + 12_345
            val blue = (seed ushr 16) and 0xFF
            px[i] = (0xFF shl 24) or (0xFF shl 16) or (green shl 8) or blue
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        bmp.setHasAlpha(false)
        return bmp
    }

    private fun writeImagePdf(file: File, pages: Int, sharedImage: Boolean): PDDocument {
        val doc = PDDocument()
        val image = LosslessFactory.createFromImage(doc, opaqueArgbBitmap())
        repeat(pages) {
            val page = PDPage(PDRectangle(400f, 300f))
            doc.addPage(page)
            // sharedImage=true resolves to the exact same PDImageXObject for
            // every page, mirroring a PDF where several pages reference one image.
            val img = if (sharedImage) image else LosslessFactory.createFromImage(doc, opaqueArgbBitmap())
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(img, 20f, 20f, 360f, 260f)
            }
        }
        doc.save(file)
        return doc
    }

    /** A one-page text PDF whose /Resources live on the /Pages tree, not on the page. */
    private fun writeInheritedResourcesPdf(file: File): File {
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle(400f, 400f))
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(50f, 350f)
                cs.showText("Sensitive content")
                cs.endText()
            }
            // The content stream forced a page-level /Resources dictionary;
            // move it onto the /Pages node so the pages only INHERIT it.
            val resources = page.resources
            page.cosObject.removeItem(COSName.RESOURCES)
            doc.documentCatalog.pages.cosObject.setItem(COSName.RESOURCES, resources.cosObject)
            doc.save(file)
        }
        PDDocument.load(file).use { doc ->
            val page = doc.getPage(0)
            check(page.resources != null) { "test fixture broken: inherited resources do not resolve" }
            check(!page.cosObject.containsKey(COSName.RESOURCES)) {
                "test fixture broken: page unexpectedly carries its own /Resources"
            }
        }
        return file
    }

    // ------------------------------------------------------- fix #2: compress

    @Test
    fun `compress recompresses opaque flate images that hasAlpha flags as translucent`() = runBlocking {
        val input = File(tempDir, "in_argb.pdf")
        writeImagePdf(input, pages = 1, sharedImage = false).close()

        val result = proToolsEngine.compressPdf(input, CompressionPreset.BALANCED, "CompressedArgb")

        // Before the fix the hasAlpha() false positive skipped this image and
        // imagesRecompressed stayed 0.
        assertTrue("opaque Flate image must be recompressed", result.imagesRecompressed == 1)
        val out = File(result.document.filePath)
        assertTrue(out.exists())
        PDDocument.load(out).use { doc ->
            assertEquals(1, doc.numberOfPages)
        }
    }

    @Test
    fun `compress survives an image shared by several pages and counts it once`() = runBlocking {
        val input = File(tempDir, "in_shared.pdf")
        writeImagePdf(input, pages = 3, sharedImage = true).close()

        // Before the fix page 1's iteration recycled the PDImageXObject's cached
        // bitmap and page 2 crashed with a recycled-bitmap error.
        val result = proToolsEngine.compressPdf(input, CompressionPreset.BALANCED, "CompressedShared")

        // The same underlying COSStream is encountered once per page but must be
        // counted as a single distinct image.
        assertTrue(result.imagesRecompressed == 1)
        PDDocument.load(File(result.document.filePath)).use { doc ->
            assertEquals(3, doc.numberOfPages)
        }
    }

    // --------------------------------------- fix #3: blank pages after import

    @Test
    fun `editOrExtractPages preserves resources inherited from the pages tree`() = runBlocking {
        val input = writeInheritedResourcesPdf(File(tempDir, "inherited.pdf"))

        val result = pdfEngine.editOrExtractPages(
            inputFile = input,
            pageSpecs = listOf(PageEditSpec(originalPageIndex = 0, additionalRotationDegrees = 90)),
            outputTitle = "ReorderedInherited",
            password = null
        )

        PDDocument.load(File(result.filePath)).use { doc ->
            assertEquals(1, doc.numberOfPages)
            val page = doc.getPage(0)
            // importPage's shallow copy used to drop the inherited /Resources and
            // the saved page rendered blank; the font entry proves they survived.
            val resources = page.resources
            assertTrue(
                "imported page must resolve its font resources",
                resources != null && resources.fontNames.any()
            )
        }
    }

    // --------------------------- fix #5b: silent decryption when scrubbing

    @Test
    fun `scrubbing an unlocked encrypted pdf keeps the password on the saved copy`() = runBlocking {
        val plain = File(tempDir, "plain.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle(400f, 400f))
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(50f, 350f)
                cs.showText("Private text")
                cs.endText()
            }
            doc.documentInformation.title = "Original Title"
            doc.documentInformation.author = "Original Author"
            doc.save(plain)
        }

        val encrypted = File(tempDir, "locked.pdf")
        PDDocument.load(plain).use { doc ->
            doc.protect(StandardProtectionPolicy("test-pass-123", "test-pass-123", AccessPermission()))
            doc.save(encrypted)
        }

        val result = proToolsEngine.scrubMetadataWithAudit(
            inputFile = encrypted,
            outputTitle = "ScrubbedLocked",
            password = "test-pass-123"
        )

        // The saved copy must still require the password ...
        assertThrows(InvalidPasswordException::class.java) {
            PDDocument.load(File(result.document.filePath))
        }
        // ... open with it, contain the page, and have the metadata scrubbed.
        PDDocument.load(File(result.document.filePath), "test-pass-123").use { doc ->
            assertEquals(1, doc.numberOfPages)
            assertTrue(doc.documentInformation.title.isNullOrBlank())
            assertTrue(doc.documentInformation.author.isNullOrBlank())
        }
        // The entity must advertise the document as locked so the UI prompts
        // for the same password instead of pretending it is plain.
        assertTrue(result.document.isEncrypted)
        assertNotEquals(null, result.document.pageCount)
        assertEquals(1, result.document.pageCount)
    }

    @Test
    fun `scrubbing an unencrypted pdf still saves an unencrypted copy`() = runBlocking {
        val plain = File(tempDir, "plain2.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle(400f, 400f)))
            doc.documentInformation.title = "Identifiable Title"
            doc.save(plain)
        }

        val result = proToolsEngine.scrubMetadataWithAudit(
            inputFile = plain,
            outputTitle = "ScrubbedPlain",
            password = null
        )

        PDDocument.load(File(result.document.filePath)).use { doc ->
            assertEquals(1, doc.numberOfPages)
            assertTrue(doc.documentInformation.title.isNullOrBlank())
        }
        assertTrue(!result.document.isEncrypted)
    }

    @Test
    fun `metadata-only export scrub preserves AcroForm fields while flattening mode strips them`() = runBlocking {
        val formPdf = File(tempDir, "form_source.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle(400f, 400f))
            doc.addPage(page)
            doc.documentInformation.author = "Alice"
            val acroForm = PDAcroForm(doc)
            doc.documentCatalog.acroForm = acroForm
            val field = PDTextField(acroForm).apply { partialName = "full_name" }
            acroForm.fields.add(field)
            doc.save(formPdf)
        }

        val metadataOnlyCopy = proToolsEngine.createScrubbedExportTempCopy(
            inputFile = formPdf,
            stripMetadata = true,
            stripScriptsAndLinks = false
        )
        PDDocument.load(metadataOnlyCopy).use { doc ->
            assertTrue(doc.documentInformation.author.isNullOrBlank())
            assertTrue("AcroForm must remain intact", doc.documentCatalog.acroForm != null)
            assertEquals(1, doc.documentCatalog.acroForm.fields.size)
        }

        val flattenedCopy = proToolsEngine.createScrubbedExportTempCopy(
            inputFile = formPdf,
            stripMetadata = true,
            stripScriptsAndLinks = true
        )
        PDDocument.load(flattenedCopy).use { doc ->
            assertTrue(doc.documentInformation.author.isNullOrBlank())
            assertTrue("AcroForm must be removed when stripScriptsAndLinks=true", doc.documentCatalog.acroForm == null)
        }
    }

    @Test
    fun `exportSearchableOcrPdf keeps digital text pages as vector without rasterizing`() = runBlocking {
        val digitalPdf = File(tempDir, "digital_contract.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 12f)
                cs.newLineAtOffset(50f, 700f)
                cs.showText("CleanDraft digital vector text page should stay crisp and lossless.")
                cs.endText()
            }
            doc.save(digitalPdf)
        }

        val res = proToolsEngine.exportSearchableOcrPdf(
            inputFile = digitalPdf,
            outputTitle = "DigitalPreserved"
        )
        assertEquals(1, res.preservedVectorPagesCount)
        assertEquals(0, res.ocrPagesCount)
        PDDocument.load(File(res.document.filePath)).use { out ->
            assertEquals(1, out.numberOfPages)
            assertTrue(out.getPage(0).resources.fontNames.any())
        }
    }

    @Test
    fun `verifyRedactedPdfOutput proves zero text on flattened page and flags unredacted pii on untouched pages`() = runBlocking {
        val mixedPdf = File(tempDir, "redacted_verify_sample.pdf")
        PDDocument().use { doc ->
            // Page 0: flattened bitmap-only page (simulating blackout redaction output)
            val redactedPage = PDPage(PDRectangle(400f, 300f))
            doc.addPage(redactedPage)
            val pdImg = LosslessFactory.createFromImage(doc, opaqueArgbBitmap(200, 150))
            PDPageContentStream(doc, redactedPage).use { cs ->
                cs.drawImage(pdImg, 0f, 0f, 400f, 300f)
            }

            // Page 1: untouched vector page still containing PAN + IFSC
            val untouchedPage = PDPage(PDRectangle.LETTER)
            doc.addPage(untouchedPage)
            PDPageContentStream(doc, untouchedPage).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(50f, 700f)
                cs.showText("Holder PAN ABCPE1234F Bank IFSC SBIN0001234")
                cs.endText()
            }
            doc.save(mixedPdf)
        }

        val verification = proToolsEngine.verifyRedactedPdfOutput(
            outputFile = mixedPdf,
            outputTitle = "Redacted_Sample",
            redactedPageIndices = setOf(0)
        )
        assertTrue(verification.verifiedZeroRecoverableText)
        assertEquals(1, verification.redactedPagesCount)
        assertEquals(0, verification.redactedPagesRecoverableChars)
        assertEquals(1, verification.remainingPiiLinesOnUnredactedPages)
        assertTrue(verification.remainingPiiCategories.contains("PAN"))
    }
}
