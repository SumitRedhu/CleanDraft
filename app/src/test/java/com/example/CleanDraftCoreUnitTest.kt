package com.example

import com.example.data.local.CleanDraftRepository
import com.example.data.local.DocumentDao
import com.example.data.local.DocumentEntity
import com.example.data.local.SecureFileWiper
import com.example.data.local.SignatureDao
import com.example.data.local.SignatureEntity
import com.example.data.local.VaultCipherException
import com.example.data.local.VaultTranscriptCipher
import com.example.data.local.WorkspacePathGuard
import com.example.pdf.PdfBitmapSizer
import com.example.pdf.PdfMetadataInfo
import com.example.pdf.PdfProToolsEngine
import com.example.pdf.PrivacyAuditSummary
import com.example.pdf.SignatureStrokeCodec
import com.example.pdf.UnicodePdfFontHelper
import com.example.pdf.VisualPdfTransform
import com.example.pdf.mergeSinglePageOcrTranscript
import com.example.pdf.parseOcrPagesTranscript
import com.example.pdf.searchPageTexts
import com.example.data.local.PrivacySettings
import com.example.pdf.Sha256FileCheck
import com.example.ui.ActiveEditorScreen
import com.example.ui.CleanDraftUiState
import com.example.ui.CleanDraftViewModel
import com.example.ui.DocumentFilter
import com.example.ui.SystemFlowLockPolicy
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.crypto.KeyGenerator

class CleanDraftCoreUnitTest {

    @Test
    fun `visual pdf transform handles rotated 90 180 and 270 page boxes`() {
        val portrait = PDRectangle(600f, 800f)

        val rot90 = VisualPdfTransform(
            box = portrait,
            visualWidth = portrait.height,
            visualHeight = portrait.width,
            rotationDegrees = 90
        )
        val rect90 = rot90.normVisualRectToPdfBox(0f, 0f, 0.1f, 0.1f)
        assertEquals(60f, rect90[2], 0.5f)
        assertEquals(80f, rect90[3], 0.5f)

        val rot180 = VisualPdfTransform(
            box = portrait,
            visualWidth = portrait.width,
            visualHeight = portrait.height,
            rotationDegrees = 180
        )
        val rect180 = rot180.normVisualRectToPdfBox(0f, 0f, 0.25f, 0.25f)
        assertEquals(450f, rect180[0], 0.5f)
        assertEquals(0f, rect180[1], 0.5f)
        assertEquals(150f, rect180[2], 0.5f)
        assertEquals(200f, rect180[3], 0.5f)

        val rot270 = VisualPdfTransform(
            box = portrait,
            visualWidth = portrait.height,
            visualHeight = portrait.width,
            rotationDegrees = 270
        )
        val rect270 = rot270.normVisualRectToPdfBox(0f, 0f, 0.1f, 0.1f)
        assertEquals(540f, rect270[0], 0.5f)
        assertEquals(720f, rect270[1], 0.5f)
        assertEquals(60f, rect270[2], 0.5f)
        assertEquals(80f, rect270[3], 0.5f)
    }

    @Test
    fun `document filters and search query match title, OCR text, and SHA256`() {
        val docs = listOf(
            DocumentEntity(id = 1, title = "NDA_Agreement", filePath = "/a", fileSizeBytes = 100, pageCount = 2, sha256 = "abcdef1234", status = "SIGNED", isSigned = true),
            DocumentEntity(id = 2, title = "Receipt_Scan", filePath = "/b", fileSizeBytes = 200, pageCount = 1, sha256 = "99887766", status = "SCANNED", hasOcrText = true, extractedText = "Total Rs 450")
        )
        val signedOnly = CleanDraftUiState(documents = docs, documentFilter = DocumentFilter.SIGNED).filteredDocuments
        assertEquals(listOf(1L), signedOnly.map { it.id })

        val ocrSearch = CleanDraftUiState(documents = docs, searchQuery = "450").filteredDocuments
        assertEquals(listOf(2L), ocrSearch.map { it.id })

        val hashSearch = CleanDraftUiState(documents = docs, searchQuery = "abcdef").filteredDocuments
        assertEquals(listOf(1L), hashSearch.map { it.id })
    }

    @Test
    fun `metadata inspector summary flags active privacy risks accurately`() {
        val clean = PdfMetadataInfo("", "", "", "", "", "", "", "", hasXmpMetadata = false, hasBookmarks = false)
        assertFalse(clean.hasIdentifyingFields)
        assertFalse(clean.hasActiveRisks)

        val risky = clean.copy(hasJavaScript = true, annotationAndLinkCount = 2)
        assertTrue(risky.hasActiveRisks)
    }

    @Test
    fun `viewer search parses ocr page headers and finds multi-page case-insensitive hits`() {
        val transcript = """
            --- Page 1 ---
            Confidentiality Agreement between CleanDraft and Acme Corp.

            --- Page 3 ---
            Deliverables due upon signed agreement.
        """.trimIndent()

        val pages = parseOcrPagesTranscript(transcript, totalPages = 3)
        assertEquals(3, pages.size)
        assertTrue(pages[0].contains("Acme Corp"))
        assertEquals("", pages[1])
        assertTrue(pages[2].contains("Deliverables"))

        val hits = searchPageTexts(pages, "agreement")
        assertEquals(2, hits.size)
        assertEquals(0, hits[0].pageIndex)
        assertEquals(2, hits[1].pageIndex)
        assertTrue(hits[0].snippet.contains("Agreement", ignoreCase = true))
    }

    @Test
    fun `privacy audit summary computes exact before and after sanitized deltas`() {
        val before = PdfMetadataInfo(
            title = "Contract",
            author = "Alice",
            creator = "Writer",
            producer = "PDFGen",
            subject = "",
            keywords = "secret",
            creationDate = "2026-01-01 10:00",
            modDate = "2026-01-02 12:00",
            hasXmpMetadata = true,
            hasBookmarks = true,
            hasOpenOrAdditionalActions = true,
            hasJavaScript = true,
            annotationAndLinkCount = 5,
            formFieldCount = 3
        )
        val after = PdfMetadataInfo(
            title = "",
            author = "",
            creator = "",
            producer = "",
            subject = "",
            keywords = "",
            creationDate = "",
            modDate = "",
            hasXmpMetadata = false,
            hasBookmarks = true,
            hasOpenOrAdditionalActions = false,
            hasJavaScript = false,
            annotationAndLinkCount = 0,
            formFieldCount = 0
        )

        val summary = PrivacyAuditSummary(
            outputTitle = "Contract_Clean",
            before = before,
            after = after,
            preservedDates = false,
            strippedScriptsAndLinks = true
        )

        assertEquals(7, summary.metadataFieldsRemoved)
        assertTrue(summary.xmpRemoved)
        assertTrue(summary.actionsOrJsRemoved)
        assertEquals(5, summary.linksRemovedCount)
        assertEquals(3, summary.formsRemovedCount)
    }

    @Test
    fun `workspace path guard blocks traversal, sibling prefix bypass, and filename collisions`() {
        val tempRoot = File(System.getProperty("java.io.tmpdir"), "cleandraft_guard_test")
        val filesDir = File(tempRoot, "files")
        val camDir = File(tempRoot, "cache/cam_scans")
        val siblingCamDir = File(tempRoot, "cache/cam_scans_other")
        val workspaceDoc = File(filesDir, "workspace/contract.pdf")
        val legacyVaultDoc = File(filesDir, "vault/legacy.pdf")
        val escapedDoc = File(filesDir, "workspace/../../secret.db")
        val siblingCamFile = File(siblingCamDir, "evil.jpg")
        val validCamFile = File(camDir, "page_1.jpg")

        assertTrue(WorkspacePathGuard.isAllowedDocumentFile(workspaceDoc, filesDir))
        assertTrue(WorkspacePathGuard.isAllowedDocumentFile(legacyVaultDoc, filesDir))
        assertFalse(WorkspacePathGuard.isAllowedDocumentFile(escapedDoc, filesDir))
        assertFalse(WorkspacePathGuard.isAllowedDocumentFile(filesDir, filesDir))

        assertTrue(WorkspacePathGuard.isPathWithinDirectory(validCamFile, camDir))
        assertFalse(WorkspacePathGuard.isPathWithinDirectory(siblingCamFile, camDir))
        assertFalse(WorkspacePathGuard.isPathWithinDirectory(camDir, camDir))

        val sanitizedTraversal = WorkspacePathGuard.sanitizeFileName("../../etc/passwd")
        assertFalse(sanitizedTraversal.contains(".."))
        assertFalse(sanitizedTraversal.startsWith("."))
        assertFalse(sanitizedTraversal.contains("/"))

        assertEquals("Document", WorkspacePathGuard.sanitizeFileName("..."))

        val s1 = WorkspacePathGuard.nextUniqueSuffix()
        val s2 = WorkspacePathGuard.nextUniqueSuffix()
        assertNotEquals(s1, s2)
    }

    @Test
    fun `incoming file uri guard blocks private data dir and permits scoped cam scans or content uris`() {
        val tempRoot = File(System.getProperty("java.io.tmpdir"), "cleandraft_uri_guard_test")
        val dataRoot = File(tempRoot, "app_data")
        val camDir = File(dataRoot, "cache/cam_scans")
        val dbFile = File(dataRoot, "databases/cleandraft_workspace.db")
        val prefsFile = File(dataRoot, "shared_prefs/privacy.xml")
        val externalFile = File(tempRoot, "downloads/contract.pdf")
        val camFile = File(camDir, "scan_1.jpg")

        assertTrue(WorkspacePathGuard.isSafeIncomingFilePath("content", "/document/123", dataRoot, camDir))
        assertTrue(WorkspacePathGuard.isSafeIncomingFilePath("file", externalFile.absolutePath, dataRoot, camDir))
        assertTrue(WorkspacePathGuard.isSafeIncomingFilePath("file", camFile.absolutePath, dataRoot, camDir))

        assertFalse(WorkspacePathGuard.isSafeIncomingFilePath("file", dbFile.absolutePath, dataRoot, camDir))
        assertFalse(WorkspacePathGuard.isSafeIncomingFilePath("file", prefsFile.absolutePath, dataRoot, camDir))
        assertFalse(WorkspacePathGuard.isSafeIncomingFilePath("file", dataRoot.absolutePath, dataRoot, camDir))
        assertFalse(WorkspacePathGuard.isSafeIncomingFilePath("file", "${camDir.absolutePath}/../../databases/cleandraft_workspace.db", dataRoot, camDir))
        assertFalse(WorkspacePathGuard.isSafeIncomingFilePath("https", "example.com/a.pdf", dataRoot, camDir))
    }

    @Test
    fun `display title sanitizer strips control characters, slashes, and path segments`() {
        val dirty = "../../evil\r\n/Subject: Contract.pdf"
        val cleaned = WorkspacePathGuard.sanitizeDisplayTitle(dirty, fallback = "Document")
        assertFalse(cleaned.contains("\r"))
        assertFalse(cleaned.contains("\n"))
        assertFalse(cleaned.contains("/"))
        assertFalse(cleaned.contains("\\"))
        assertFalse(cleaned.contains(".."))
        assertFalse(cleaned.endsWith(".pdf", ignoreCase = true))
        assertEquals("evil Subject: Contract", cleaned)
        assertEquals("Fallback", WorkspacePathGuard.sanitizeDisplayTitle(".../\\\n", fallback = "Fallback"))
    }

    @Test
    fun `unicode pdf font helper preserves accented latin chars and smart punctuation`() {
        val raw = "Café “CleanDraft” — résumé £50…\n\u0007OK"
        val safe = UnicodePdfFontHelper.normalizeType1WinAnsiText(raw)
        assertTrue(safe.contains("Café"))
        assertTrue(safe.contains("résumé"))
        assertTrue(safe.contains("£50"))
        assertTrue(safe.contains("\"CleanDraft\""))
        assertTrue(safe.contains("-"))
        assertTrue(safe.contains("..."))
        assertFalse(safe.contains('\u0007'))
        assertTrue(safe.endsWith("OK"))
    }

    @Test
    fun `system flow lock policy clears sticky suppression after modal sheets and enforces grace windows`() {
        val policy = SystemFlowLockPolicy()

        // 1) Normal Home backgrounding locks immediately
        assertTrue(policy.onAppBackgrounded(biometricLockEnabled = true, nowMs = 1_000L))

        // 2) Modal bottom sheet / BiometricPrompt (pauses & resumes without onStop) must NOT bypass next Home press
        policy.markSystemFlowActive(nowMs = 2_000L)
        policy.onActivityPaused()
        policy.onActivityResumed()
        assertTrue(policy.onAppBackgrounded(biometricLockEnabled = true, nowMs = 3_000L))

        // 3) Premature resume before any pause (startup timing) does NOT wipe launch suppression
        policy.markSystemFlowActive(nowMs = 4_000L)
        policy.onActivityResumed()
        assertFalse(policy.onAppBackgrounded(biometricLockEnabled = true, nowMs = 4_200L))
        // Returning from external picker within 90s stays unlocked
        assertFalse(policy.onAppForegrounded(biometricLockEnabled = true, nowMs = 30_000L))

        // 4) Returning from external picker after >90s locks immediately
        policy.markSystemFlowActive(nowMs = 40_000L)
        assertFalse(policy.onAppBackgrounded(biometricLockEnabled = true, nowMs = 40_100L))
        assertTrue(policy.onAppForegrounded(biometricLockEnabled = true, nowMs = 140_000L))

        // 5) Stale system flow mark >10s without onStop expires automatically
        policy.markSystemFlowActive(nowMs = 200_000L)
        assertTrue(policy.onAppBackgrounded(biometricLockEnabled = true, nowMs = 212_000L))
    }

    @Test
    fun `pdf bitmap sizer caps extreme aspect ratios while preserving normal page clarity`() {
        val normalA4 = PdfBitmapSizer.calculatePageRenderSize(595, 842, targetWidthPx = 1080)
        assertEquals(1080, normalA4.width)
        assertTrue(normalA4.height in 1525..1532)

        val tallReceipt = PdfBitmapSizer.calculatePageRenderSize(200, 8000, targetWidthPx = 1650)
        assertTrue(tallReceipt.height <= 4096)
        assertTrue(tallReceipt.width in 95..110)
        assertTrue(tallReceipt.width.toLong() * tallReceipt.height.toLong() <= 10_000_000L)

        val wideBanner = PdfBitmapSizer.calculatePageRenderSize(8000, 200, targetWidthPx = 1080)
        assertEquals(1080, wideBanner.width)
        assertEquals(64, wideBanner.height)
    }

    @Test
    fun `signature stroke sanitizer drops NaN and Infinite coordinates`() {
        assertEquals(null, SignatureStrokeCodec.sanitizeNormalizedCoord(Float.NaN))
        assertEquals(null, SignatureStrokeCodec.sanitizeNormalizedCoord(Float.POSITIVE_INFINITY))
        assertEquals(0f, SignatureStrokeCodec.sanitizeNormalizedCoord(-0.25f)!!, 0.0001f)
        assertEquals(1f, SignatureStrokeCodec.sanitizeNormalizedCoord(1.4f)!!, 0.0001f)
        assertEquals(0.45f, SignatureStrokeCodec.sanitizeNormalizedCoord(0.45f)!!, 0.0001f)
    }

    @Test
    fun `single-page ocr transcript merge preserves existing pages and tags target page`() {
        val mergedFirst = mergeSinglePageOcrTranscript(
            existingTranscript = "",
            pageIndex = 2,
            totalPages = 4,
            pageText = "Schedule B deliverables"
        )
        assertTrue(mergedFirst.contains("--- Page 3 ---"))
        assertTrue(mergedFirst.contains("Schedule B deliverables"))

        val mergedSecond = mergeSinglePageOcrTranscript(
            existingTranscript = mergedFirst,
            pageIndex = 0,
            totalPages = 4,
            pageText = "Master Services Agreement"
        )
        val pages = parseOcrPagesTranscript(mergedSecond, totalPages = 4)
        assertEquals("Master Services Agreement", pages[0])
        assertEquals("", pages[1])
        assertEquals("Schedule B deliverables", pages[2])
        assertEquals("", pages[3])

        val hits = searchPageTexts(pages, "deliverables")
        assertEquals(listOf(2), hits.map { it.pageIndex })
    }

    @Test
    fun `vault transcript cipher encrypts at rest, detects tampering, and keeps legacy rows readable`() {
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = VaultTranscriptCipher { aesKey }
        val secret = "Confidential Aadhaar 2341 2341 2341 and Salary Rs 99,000"

        val encrypted = cipher.encrypt(secret)
        assertTrue(encrypted.startsWith("ENCv1:"))
        assertFalse(encrypted.contains("Confidential"))
        assertEquals(secret, cipher.decrypt(encrypted))

        // Different random IV per encryption
        assertNotEquals(encrypted, cipher.encrypt(secret))

        // Tampered ciphertext fails GCM authentication instead of returning garbage
        val tampered = encrypted.dropLast(2) + if (encrypted.endsWith("ff")) "00" else "ff"
        assertEquals("", cipher.decrypt(tampered))

        // Legacy unencrypted rows remain readable and empty stays empty
        assertEquals("legacy plaintext", cipher.decrypt("legacy plaintext"))
        assertEquals("", cipher.encrypt(""))
        assertEquals("", cipher.decrypt(""))
    }

    @Test
    fun `repository persists encrypted transcripts in dao while decrypting on read`() = runBlocking {
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val storedRows = MutableStateFlow<List<DocumentEntity>>(emptyList())
        val fakeDocDao = object : DocumentDao {
            override fun observeAllDocuments(): Flow<List<DocumentEntity>> = storedRows
            override fun observeDocumentById(id: Long): Flow<DocumentEntity?> =
                storedRows.map { list -> list.firstOrNull { it.id == id } }
            override suspend fun getDocumentById(id: Long): DocumentEntity? =
                storedRows.value.firstOrNull { it.id == id }
            override suspend fun getAllDocumentsOnce(): List<DocumentEntity> = storedRows.value
            override suspend fun insertDocument(document: DocumentEntity): Long {
                val id = (storedRows.value.maxOfOrNull { it.id } ?: 0L) + 1L
                storedRows.value = storedRows.value + document.copy(id = id)
                return id
            }
            override suspend fun updateDocument(document: DocumentEntity) {
                storedRows.value = storedRows.value.map { if (it.id == document.id) document else it }
            }
            override suspend fun deleteDocumentById(id: Long) {
                storedRows.value = storedRows.value.filterNot { it.id == id }
            }
        }
        val fakeSigDao = object : SignatureDao {
            override fun observeAllSignatures(): Flow<List<SignatureEntity>> = MutableStateFlow(emptyList())
            override suspend fun getAllSignaturesOnce(): List<SignatureEntity> = emptyList()
            override suspend fun insertSignature(signature: SignatureEntity): Long = 1L
            override suspend fun deleteSignatureById(id: Long) {}
        }

        val repo = CleanDraftRepository(fakeDocDao, fakeSigDao, transcriptCipher = VaultTranscriptCipher { aesKey })
        val id = repo.saveDocument(
            DocumentEntity(
                title = "Tax_Return",
                filePath = "/tmp/tax.pdf",
                fileSizeBytes = 1024,
                pageCount = 1,
                sha256 = "abc123",
                hasOcrText = true,
                extractedText = "PAN ABCDE1234F Private Return"
            )
        )

        // Raw SQLite/DAO row must contain ciphertext, never plaintext
        val rawStored = storedRows.value.single()
        assertTrue(rawStored.extractedText.startsWith("ENCv1:"))
        assertFalse(rawStored.extractedText.contains("ABCDE1234F"))

        // Repository reads must return decrypted text seamlessly
        assertEquals("PAN ABCDE1234F Private Return", repo.getDocument(id)?.extractedText)
        assertEquals("PAN ABCDE1234F Private Return", repo.documents.first().single().extractedText)
    }

    @Test
    fun `pii detector catches verhoeff valid aadhaar and rejects invalid 12 digit numbers`() {
        // Synthetic Verhoeff-valid 12-digit number starting with 2..9
        assertTrue(PdfProToolsEngine.isValidVerhoeffAadhaar("2341 2341 2346"))
        assertFalse(PdfProToolsEngine.isValidVerhoeffAadhaar("2341 2341 2348"))
        assertFalse(PdfProToolsEngine.isValidVerhoeffAadhaar("1341 2341 2340")) // cannot start with 0 or 1

        assertEquals("Aadhaar", PdfProToolsEngine.matchPiiCategoryLine("UID No: 2341 2341 2346"))
        assertEquals(null, PdfProToolsEngine.matchPiiCategoryLine("Invoice #2341 2341 2348"))
        assertEquals("Email", PdfProToolsEngine.matchPiiCategoryLine("Contact: alice@example.com"))
        assertEquals("SSN", PdfProToolsEngine.matchPiiCategoryLine("Tax ID 123-45-6789"))
    }

    @Test
    fun `pii detector identifies pan gstin ifsc valid iban and passport mrz while rejecting invalid iban`() {
        assertEquals("PAN", PdfProToolsEngine.matchPiiCategoryLine("PAN: ABCPE1234F"))
        assertEquals("GSTIN", PdfProToolsEngine.matchPiiCategoryLine("GSTIN 27ABCPE1234F1Z5"))
        assertEquals("IFSC", PdfProToolsEngine.matchPiiCategoryLine("IFSC SBIN0001234"))
        assertTrue(PdfProToolsEngine.isValidIban("DE89 3704 0044 0532 0130 00"))
        assertFalse(PdfProToolsEngine.isValidIban("DE00 3704 0044 0532 0130 00"))
        assertEquals("IBAN", PdfProToolsEngine.matchPiiCategoryLine("Account DE89 3704 0044 0532 0130 00"))
        assertEquals(null, PdfProToolsEngine.matchPiiCategoryLine("Ref GB00 WEST 1234 5698 7654 32"))
        assertEquals(
            "Passport MRZ",
            PdfProToolsEngine.matchPiiCategoryLine("P<INDDOE<<JANE<<<<<<<<<<<<<<<<<<<<<<<<<<<<<<")
        )
    }

    @Test
    fun `vault transcript cipher fails closed when keystore key is unavailable`() {
        val failingCipher = VaultTranscriptCipher { null }
        assertThrows(VaultCipherException::class.java) {
            failingCipher.encrypt("Top secret medical record")
        }
        assertEquals("", failingCipher.encrypt(""))
    }

    @Test
    fun `secure file wiper deletes files and sweeps stale cache entries`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "cleandraft_wiper_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        try {
            val staleFile = File(dir, "unlock_old.pdf").apply {
                writeText("sensitive decrypted pdf bytes")
                setLastModified(System.currentTimeMillis() - 60L * 60L * 1000L)
            }
            val freshFile = File(dir, "unlock_fresh.pdf").apply {
                writeText("active")
            }

            SecureFileWiper.sweepStaleFiles(dir, maxAgeMs = 30L * 60L * 1000L)
            assertFalse("Stale temp file must be wiped", staleFile.exists())
            assertTrue("Fresh temp file should remain", freshFile.exists())

            assertTrue(SecureFileWiper.secureDelete(freshFile))
            assertFalse(freshFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `portable workspace manifest omits ocr transcripts unless explicitly opted in`() {
        val docs = listOf(
            DocumentEntity(
                id = 1,
                title = "Bank_Statement",
                filePath = "/tmp/bank.pdf",
                fileSizeBytes = 1234,
                pageCount = 2,
                sha256 = "hash1",
                hasOcrText = true,
                extractedText = "Account 99887766 Balance $4,200"
            ),
            DocumentEntity(
                id = 2,
                title = "Encrypted_Will",
                filePath = "/tmp/will.pdf",
                fileSizeBytes = 5678,
                pageCount = 4,
                sha256 = "hash2",
                isEncrypted = true,
                hasOcrText = true,
                extractedText = "Beneficiary details"
            )
        )

        val defaultJson = CleanDraftViewModel.buildPortableManifestJsonString(
            docs = docs,
            sigs = emptyList(),
            includeOcrTranscripts = false,
            exportedAt = 1000L
        )
        assertTrue(defaultJson.contains("\"ocrTranscriptsIncluded\": false"))
        assertTrue(defaultJson.contains("\"ocrTextOmittedByDefault\": true"))
        assertTrue(defaultJson.contains("\"ocrTextOmittedForEncryptedDoc\": true"))
        assertFalse(defaultJson.contains("Account 99887766"))
        assertFalse(defaultJson.contains("Beneficiary details"))

        val optInJson = CleanDraftViewModel.buildPortableManifestJsonString(
            docs = docs,
            sigs = emptyList(),
            includeOcrTranscripts = true,
            exportedAt = 1000L
        )
        assertTrue(optInJson.contains("\"ocrTranscriptsIncluded\": true"))
        assertTrue(optInJson.contains("Account 99887766 Balance \$4,200"))
        assertFalse(optInJson.contains("Beneficiary details"))
    }

    @Test
    fun `export plan enforces paranoid raster and scrubbing on unlocked encrypted pdfs and blocks locked ones`() {
        val blockedParanoid = CleanDraftViewModel.resolvePdfExportPlan(
            isEncrypted = true,
            sessionPassword = null,
            stripMetadata = false,
            stripActive = false,
            paranoidRaster = true,
            actionVerb = "sharing"
        )
        assertEquals(CleanDraftViewModel.PdfExportAction.BLOCK_LOCKED, blockedParanoid.action)
        assertTrue(blockedParanoid.blockReason.orEmpty().contains("Unlock"))
        assertTrue(blockedParanoid.blockReason.orEmpty().contains("Paranoid Rasterize"))

        val blockedRelock = CleanDraftViewModel.resolvePdfExportPlan(
            isEncrypted = true,
            sessionPassword = "",
            stripMetadata = true,
            stripActive = false,
            paranoidRaster = false,
            relockedMidFlow = true
        )
        assertEquals(CleanDraftViewModel.PdfExportAction.BLOCK_LOCKED, blockedRelock.action)
        assertTrue(blockedRelock.blockReason.orEmpty().contains("locked before export completed"))

        val rawLockedPass = CleanDraftViewModel.resolvePdfExportPlan(
            isEncrypted = true,
            sessionPassword = null,
            stripMetadata = false,
            stripActive = false,
            paranoidRaster = false
        )
        assertEquals(CleanDraftViewModel.PdfExportAction.RAW_PASSTHROUGH, rawLockedPass.action)
        assertEquals(null, rawLockedPass.password)

        val unlockedParanoid = CleanDraftViewModel.resolvePdfExportPlan(
            isEncrypted = true,
            sessionPassword = "vault-password",
            stripMetadata = true,
            stripActive = true,
            paranoidRaster = true
        )
        assertEquals(CleanDraftViewModel.PdfExportAction.PARANOID_RASTER, unlockedParanoid.action)
        assertEquals("vault-password", unlockedParanoid.password)

        val unlockedScrub = CleanDraftViewModel.resolvePdfExportPlan(
            isEncrypted = true,
            sessionPassword = "vault-password",
            stripMetadata = true,
            stripActive = false,
            paranoidRaster = false
        )
        assertEquals(CleanDraftViewModel.PdfExportAction.SCRUBBED, unlockedScrub.action)
        assertEquals("vault-password", unlockedScrub.password)

        val plainParanoid = CleanDraftViewModel.resolvePdfExportPlan(
            isEncrypted = false,
            sessionPassword = "ignored",
            stripMetadata = false,
            stripActive = false,
            paranoidRaster = true
        )
        assertEquals(CleanDraftViewModel.PdfExportAction.PARANOID_RASTER, plainParanoid.action)
        assertEquals(null, plainParanoid.password)
    }

    @Test
    fun `panic wipe state reset clears sensitive session state while keeping security toggles`() {
        val dirtyState = CleanDraftUiState(
            activeEditor = ActiveEditorScreen.Viewer(documentId = 9L),
            privacySettings = PrivacySettings(biometricLockEnabled = true, flagSecureEnabled = true),
            searchQuery = "passport",
            documentFilter = DocumentFilter.LOCKED,
            errorMessage = "old error",
            standaloneOcrText = "PAN ABCPE1234F",
            mergeQueueIds = listOf(1L, 2L),
            selectedDocumentIds = setOf(1L),
            unlockedPasswords = mapOf(9L to "pass123"),
            pendingExportDocId = 9L,
            pendingExportFilePath = "/tmp/doc.pdf",
            pendingExportIsEncrypted = true,
            pendingExportDeleteDocId = 9L,
            pendingExportText = "secret",
            pendingBinaryExportFilePath = "/tmp/page.png",
            showMarkdownDialog = true,
            markdownDraftTitle = "Draft",
            markdownDraftContent = "Secret body",
            pendingScanImageUris = listOf("content://scan/1"),
            sha256FileCheck = Sha256FileCheck("a.pdf", 120L, "deadbeef")
        )

        val wiped = CleanDraftViewModel.clearTransientStateOnPanicWipe(dirtyState)

        assertEquals(null, wiped.activeEditor)
        assertEquals("", wiped.searchQuery)
        assertEquals(DocumentFilter.ALL, wiped.documentFilter)
        assertEquals(null, wiped.errorMessage)
        assertEquals(null, wiped.standaloneOcrText)
        assertTrue(wiped.mergeQueueIds.isEmpty())
        assertTrue(wiped.selectedDocumentIds.isEmpty())
        assertTrue(wiped.unlockedPasswords.isEmpty())
        assertEquals(null, wiped.pendingExportDocId)
        assertEquals(null, wiped.pendingExportFilePath)
        assertFalse(wiped.pendingExportIsEncrypted)
        assertEquals(null, wiped.pendingExportDeleteDocId)
        assertEquals(null, wiped.pendingExportText)
        assertEquals(null, wiped.pendingBinaryExportFilePath)
        assertFalse(wiped.showMarkdownDialog)
        assertEquals("", wiped.markdownDraftTitle)
        assertEquals("", wiped.markdownDraftContent)
        assertTrue(wiped.pendingScanImageUris.isEmpty())
        assertEquals(null, wiped.sha256FileCheck)
        assertTrue(wiped.privacySettings.biometricLockEnabled)
        assertTrue(wiped.privacySettings.flagSecureEnabled)
    }
}
