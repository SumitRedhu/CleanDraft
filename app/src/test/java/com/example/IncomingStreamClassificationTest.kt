package com.example

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression tests for ACTION_SEND_MULTIPLE routing: the old code decided the
 * fate of the WHOLE batch from the first item's type, so mixed batches (e.g.
 * two scans plus a photo) sent PDFs to the image importer and images to the
 * PDF importer — the mismatched files were silently dropped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class IncomingStreamClassificationTest {

    private fun uri(name: String) = Uri.parse("content://media/shared/$name")

    @Test
    fun `mixed image-first batch routes pdfs and images separately`() {
        // The exact batch the old code dropped: an image first, PDFs after.
        val uris = listOf(uri("photo.png"), uri("scan1.pdf"), uri("scan2.pdf"))

        val result = classifyIncomingStreams(uris, declaredType = "*/*") { u ->
            when {
                u.path!!.endsWith(".png") -> "image/png"
                u.path!!.endsWith(".pdf") -> "application/pdf"
                else -> null
            }
        }

        assertEquals(listOf(uri("scan1.pdf"), uri("scan2.pdf")), result.pdfs)
        assertEquals(listOf(uri("photo.png")), result.images)
        assertEquals(emptyList<Uri>(), result.texts)
    }

    @Test
    fun `mixed pdf-first batch keeps the image out of the pdf importer`() {
        val uris = listOf(uri("scan.pdf"), uri("photo.jpg"))

        val result = classifyIncomingStreams(uris, declaredType = "*/*") { u ->
            if (u.path!!.endsWith(".pdf")) "application/pdf" else "image/jpeg"
        }

        assertEquals(listOf(uri("scan.pdf")), result.pdfs)
        assertEquals(listOf(uri("photo.jpg")), result.images)
    }

    @Test
    fun `all-pdf batch falls back to the declared type`() {
        val uris = listOf(uri("a.pdf"), uri("b.pdf"), uri("c.pdf"))

        // Sender declares the specific type; per-item lookup unavailable.
        val result = classifyIncomingStreams(uris, declaredType = "application/pdf") { null }

        assertEquals(uris, result.pdfs)
        assertEquals(emptyList<Uri>(), result.images)
        assertEquals(emptyList<Uri>(), result.texts)
    }

    @Test
    fun `file extension classifies when the type cannot be resolved`() {
        val uris = listOf(uri("notes.md"), uri("report.pdf"), uri("photo.heic"))

        // Octet-stream declared; lookup returns nothing usable — extensions decide.
        val result = classifyIncomingStreams(uris, declaredType = "application/octet-stream") { null }

        assertEquals(listOf(uri("report.pdf")), result.pdfs)
        assertEquals(emptyList<Uri>(), result.images)
        assertEquals(listOf(uri("notes.md")), result.texts)
    }

    @Test
    fun `per-item lookup overrides a misleading declared type`() {
        // A sender of a mixed batch declares the first item's specific type.
        val uris = listOf(uri("scan.pdf"), uri("photo.png"))

        val result = classifyIncomingStreams(uris, declaredType = "application/pdf") { u ->
            if (u.path!!.endsWith(".png")) "image/png" else "application/pdf"
        }

        assertEquals(listOf(uri("scan.pdf")), result.pdfs)
        assertEquals(listOf(uri("photo.png")), result.images)
    }
}
