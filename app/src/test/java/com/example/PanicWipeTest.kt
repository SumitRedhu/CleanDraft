package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CleanDraftDatabase
import com.example.data.local.CleanDraftRepository
import com.example.data.local.DocumentEntity
import com.example.data.local.SignatureEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PanicWipeTest {

    private lateinit var context: Context
    private lateinit var db: CleanDraftDatabase
    private lateinit var filesRoot: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        filesRoot = File(context.cacheDir, "panic_wipe_files_${System.nanoTime()}").apply { mkdirs() }
        db = Room.databaseBuilder(
            context,
            CleanDraftDatabase::class.java,
            "panic_wipe_test_${System.nanoTime()}.db"
        ).build()
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        filesRoot.deleteRecursively()
    }

    @Test
    fun `panic wipe destroys workspace and vault files, empties and vacuums sqlite tables, and leaves external files intact`() = runBlocking {
        val workspaceDir = File(filesRoot, "workspace").apply { mkdirs() }
        val legacyVaultDir = File(filesRoot, "vault").apply { mkdirs() }
        val externalDir = File(filesRoot, "outside").apply { mkdirs() }

        val workspacePdf = File(workspaceDir, "contract_secret.pdf").apply { writeText("TOP_SECRET_PDF_BYTES") }
        val legacyPdf = File(legacyVaultDir, "legacy_tax.pdf").apply { writeText("LEGACY_VAULT_BYTES") }
        val orphanWorkspaceFile = File(workspaceDir, "orphan.pdf").apply { writeText("ORPHAN_BYTES") }
        val externalFile = File(externalDir, "user_download.pdf").apply { writeText("KEEP_ME_OUTSIDE") }

        val repo = CleanDraftRepository(
            documentDao = db.documentDao(),
            signatureDao = db.signatureDao(),
            filesDir = filesRoot,
            transcriptCipher = null
        )

        repo.saveDocument(
            DocumentEntity(
                title = "Contract",
                filePath = workspacePdf.absolutePath,
                fileSizeBytes = workspacePdf.length(),
                pageCount = 1,
                sha256 = "abc123",
                hasOcrText = true,
                extractedText = "UniqueSensitiveToken9876"
            )
        )
        repo.saveDocument(
            DocumentEntity(
                title = "ExternalRef",
                filePath = externalFile.absolutePath,
                fileSizeBytes = externalFile.length(),
                pageCount = 1,
                sha256 = "def456"
            )
        )
        repo.saveSignature(
            SignatureEntity(
                label = "Primary Signature",
                strokesJson = "[[0.1,0.2]]",
                colorArgb = 0xFF1B1B1BL
            )
        )

        assertEquals(2, repo.getAllDocumentsSnapshot().size)
        assertEquals(1, repo.getAllSignaturesSnapshot().size)

        repo.wipeAllWorkspaceFilesAndRecords {
            db.purgeAndCompactAllTables()
        }

        assertFalse("Workspace PDF must be wiped", workspacePdf.exists())
        assertFalse("Legacy vault PDF must be wiped", legacyPdf.exists())
        assertFalse("Orphan file in workspace/ must be wiped", orphanWorkspaceFile.exists())
        assertTrue("Files outside workspace/vault must never be deleted", externalFile.exists())

        assertTrue(repo.getAllDocumentsSnapshot().isEmpty())
        assertTrue(repo.getAllSignaturesSnapshot().isEmpty())

        // Verify SQLite WAL is checkpointed/truncated and DB remains operational for future writes
        val dbFile = context.getDatabasePath(db.openHelper.databaseName!!)
        val walFile = File("${dbFile.path}-wal")
        if (walFile.exists()) {
            assertEquals("WAL must be truncated after panic wipe", 0L, walFile.length())
            assertFalse(
                "WAL bytes must not retain wiped transcript strings",
                walFile.readText().contains("UniqueSensitiveToken9876")
            )
        }
        assertFalse(
            "SQLite file bytes must not retain wiped transcript strings after VACUUM",
            dbFile.readText().contains("UniqueSensitiveToken9876")
        )

        val newDocId = repo.saveDocument(
            DocumentEntity(
                title = "FreshAfterWipe",
                filePath = File(workspaceDir, "fresh.pdf").absolutePath,
                fileSizeBytes = 10,
                pageCount = 1,
                sha256 = "fresh1"
            )
        )
        assertTrue(newDocId > 0L)
        assertEquals(1, repo.getAllDocumentsSnapshot().size)
    }
}
