package com.example.data.local

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

object WorkspacePathGuard {

    private val uniqueSequence = AtomicLong(0L)

    fun isPathWithinDirectory(candidate: File, allowedDir: File): Boolean {
        return try {
            val basePath = allowedDir.canonicalFile.path
            val targetPath = candidate.canonicalFile.path
            val prefix = if (basePath.endsWith(File.separator)) basePath else "$basePath${File.separator}"
            targetPath.startsWith(prefix)
        } catch (_: Exception) {
            false
        }
    }

    fun isAllowedDocumentFile(candidate: File, filesDir: File): Boolean {
        val workspaceDir = File(filesDir, "workspace")
        val legacyVaultDir = File(filesDir, "vault")
        return isPathWithinDirectory(candidate, workspaceDir) ||
            isPathWithinDirectory(candidate, legacyVaultDir)
    }

    fun isSafeIncomingFilePath(
        scheme: String?,
        path: String?,
        dataRootDir: File,
        allowedCacheCamDir: File? = null
    ): Boolean {
        val normalizedScheme = scheme?.lowercase(Locale.US)
        return when (normalizedScheme) {
            "content", "android.resource" -> true
            "file", null -> {
                if (path.isNullOrBlank()) return false
                val target = File(path)
                if (allowedCacheCamDir != null && isPathWithinDirectory(target, allowedCacheCamDir)) {
                    return true
                }
                val targetCanonical = runCatching { target.canonicalFile }.getOrNull() ?: return false
                val rootCanonical = runCatching { dataRootDir.canonicalFile }.getOrNull() ?: return false
                targetCanonical != rootCanonical && !isPathWithinDirectory(targetCanonical, rootCanonical)
            }
            else -> false
        }
    }

    fun isSafeIncomingUri(uri: Uri, context: Context): Boolean {
        val dataRoot = context.filesDir.parentFile ?: context.filesDir
        val camDir = File(context.cacheDir, "cam_scans")
        return isSafeIncomingFilePath(
            scheme = uri.scheme,
            path = uri.path,
            dataRootDir = dataRoot,
            allowedCacheCamDir = camDir
        )
    }

    fun sanitizeFileName(raw: String, fallback: String = "Document", maxLen: Int = 50): String {
        val replaced = raw
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .replace(Regex("\\.{2,}"), "_")
            .trimStart('.', '_')
            .take(maxLen)
            .trimEnd('.')
        return replaced.ifBlank { fallback }
    }

    fun sanitizeDisplayTitle(raw: String, fallback: String = "Document", maxLen: Int = 80): String {
        val stripped = raw
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), " ")
            .replace('/', ' ')
            .replace('\\', ' ')
            .replace(Regex("\\.{2,}"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val withoutPdf = if (stripped.lowercase(Locale.US).endsWith(".pdf")) {
            stripped.dropLast(4).trim()
        } else {
            stripped
        }
        return withoutPdf.trim('.', ' ').take(maxLen).trim().ifBlank { fallback }
    }

    fun nextUniqueSuffix(): String =
        "${System.currentTimeMillis()}_${uniqueSequence.incrementAndGet()}"
}
