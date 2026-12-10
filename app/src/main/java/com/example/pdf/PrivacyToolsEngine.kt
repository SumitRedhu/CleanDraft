package com.example.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.local.WorkspacePathGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class PhotoPrivacyInspection(
    val uriString: String,
    val displayName: String,
    val widthPx: Int,
    val heightPx: Int,
    val originalBytes: Long,
    val hasExifOrXmpHeader: Boolean
)

data class Sha256FileCheck(
    val displayName: String,
    val sizeBytes: Long,
    val sha256: String
)

class PrivacyToolsEngine(private val context: Context) {

    private val cacheTempDir: File by lazy {
        File(context.cacheDir, "pdf_tmp").apply { if (!exists()) mkdirs() }
    }

    private val exportsDir: File by lazy {
        File(context.cacheDir, "exports").apply { if (!exists()) mkdirs() }
    }

    suspend fun inspectPhotosForExif(uris: List<Uri>): List<PhotoPrivacyInspection> =
        withContext(Dispatchers.IO) {
            uris.mapNotNull { uri ->
                if (!WorkspacePathGuard.isSafeIncomingUri(uri, context)) {
                    throw SecurityException("Blocked unsafe file URI.")
                }
                val rawName = resolveDisplayName(uri) ?: "Photo"
                val name = WorkspacePathGuard.sanitizeDisplayTitle(rawName, fallback = "Photo")
                val headerBuffer = ByteArrayOutputStream()
                var totalBytes = 0L
                val maxHeaderBytes = 128 * 1024
                val opened = context.contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(8192)
                    var n = input.read(buf)
                    while (n > 0) {
                        if (headerBuffer.size() < maxHeaderBytes) {
                            val keep = minOf(n, maxHeaderBytes - headerBuffer.size())
                            if (keep > 0) headerBuffer.write(buf, 0, keep)
                        }
                        totalBytes += n
                        n = input.read(buf)
                    }
                    true
                } ?: false
                if (!opened) return@mapNotNull null

                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, opts)
                }
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return@mapNotNull null

                val hasMetadataMarker = detectExifOrXmpMarkers(headerBuffer.toByteArray())
                PhotoPrivacyInspection(
                    uriString = uri.toString(),
                    displayName = name,
                    widthPx = opts.outWidth,
                    heightPx = opts.outHeight,
                    originalBytes = totalBytes,
                    hasExifOrXmpHeader = hasMetadataMarker
                )
            }
        }

    suspend fun scrubPhotosToCleanOutput(
        uris: List<Uri>,
        format: ExportImageFormat,
        forShare: Boolean
    ): File = withContext(Dispatchers.IO) {
        require(uris.isNotEmpty()) { "Select at least one photo." }
        uris.forEach { uri ->
            if (!WorkspacePathGuard.isSafeIncomingUri(uri, context)) {
                throw SecurityException("Blocked unsafe file URI.")
            }
        }
        val targetDir = if (forShare) exportsDir else cacheTempDir

        if (uris.size == 1) {
            val uri = uris.first()
            val rawBase = (resolveDisplayName(uri) ?: "Clean_Photo").substringBeforeLast('.')
            val baseName = WorkspacePathGuard.sanitizeFileName(rawBase, fallback = "Clean_Photo", maxLen = 40)
            val outFile = File(targetDir, "${baseName}_clean_${WorkspacePathGuard.nextUniqueSuffix()}.${format.extension}")
            val bmp = decodeScaledBitmapSafe(uri, maxDimension = 3000)
                ?: throw IllegalStateException("Could not decode selected photo.")
            try {
                val exportBmp = prepareBitmapForFormat(bmp, format)
                try {
                    FileOutputStream(outFile).use { fos ->
                        exportBmp.compress(format.compressFormat, format.quality, fos)
                    }
                } finally {
                    if (exportBmp !== bmp) exportBmp.recycle()
                }
            } catch (t: Throwable) {
                runCatching { outFile.delete() }
                throw t
            } finally {
                bmp.recycle()
            }
            outFile
        } else {
            val zipFile = File(targetDir, "CleanDraft_Photos_${WorkspacePathGuard.nextUniqueSuffix()}.zip")
            var writtenEntries = 0
            try {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                    uris.forEachIndexed { idx, uri ->
                        val rawBase = (resolveDisplayName(uri) ?: "Photo_${idx + 1}").substringBeforeLast('.')
                        val base = WorkspacePathGuard.sanitizeFileName(rawBase, fallback = "Photo_${idx + 1}", maxLen = 36)
                        val bmp = decodeScaledBitmapSafe(uri, maxDimension = 3000) ?: return@forEachIndexed
                        val baos = ByteArrayOutputStream()
                        try {
                            val exportBmp = prepareBitmapForFormat(bmp, format)
                            try {
                                exportBmp.compress(format.compressFormat, format.quality, baos)
                            } finally {
                                if (exportBmp !== bmp) exportBmp.recycle()
                            }
                        } finally {
                            bmp.recycle()
                        }

                        val entryName = "${idx + 1}_${base}_clean.${format.extension}"
                        zos.putNextEntry(ZipEntry(entryName))
                        zos.write(baos.toByteArray())
                        zos.closeEntry()
                        writtenEntries++
                    }
                }
                if (writtenEntries == 0) {
                    throw IllegalStateException("Could not decode any selected photos.")
                }
                zipFile
            } catch (t: Throwable) {
                runCatching { zipFile.delete() }
                throw t
            }
        }
    }

    private fun prepareBitmapForFormat(src: Bitmap, format: ExportImageFormat): Bitmap {
        if (format != ExportImageFormat.JPG || !src.hasAlpha()) return src
        val opaque = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(opaque)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, null)
        return opaque
    }

    suspend fun computeFileSha256(uri: Uri): Sha256FileCheck = withContext(Dispatchers.IO) {
        if (!WorkspacePathGuard.isSafeIncomingUri(uri, context)) {
            throw SecurityException("Blocked unsafe file URI.")
        }
        val rawName = resolveDisplayName(uri) ?: "Selected_File"
        val name = WorkspacePathGuard.sanitizeDisplayTitle(rawName, fallback = "Selected_File")
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(8192)
            var read = input.read(buf)
            while (read > 0) {
                digest.update(buf, 0, read)
                totalBytes += read
                read = input.read(buf)
            }
        } ?: throw IllegalStateException("Unable to read selected file.")

        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        Sha256FileCheck(
            displayName = name,
            sizeBytes = totalBytes,
            sha256 = hex
        )
    }

    private fun detectExifOrXmpMarkers(bytes: ByteArray): Boolean {
        val scanLimit = minOf(bytes.size, 128 * 1024)
        val headerStr = String(bytes, 0, scanLimit, Charsets.ISO_8859_1)
        return headerStr.contains("Exif\u0000\u0000") ||
            headerStr.contains("http://ns.adobe.com/xap") ||
            headerStr.contains("GPS") ||
            headerStr.contains("eXIf")
    }

    private fun decodeScaledBitmapSafe(uri: Uri, maxDimension: Int): Bitmap? {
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
        val decoded = BitmapExifHelper.applyExifOrientation(context, uri, rawDecoded)

        val maxSide = maxOf(decoded.width, decoded.height)
        return if (maxSide > maxDimension) {
            val scale = maxDimension.toFloat() / maxSide.toFloat()
            val matrix = Matrix().apply { postScale(scale, scale) }
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }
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
}
