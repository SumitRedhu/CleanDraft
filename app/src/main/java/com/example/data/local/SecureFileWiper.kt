package com.example.data.local

import java.io.File
import java.io.RandomAccessFile

/**
 * Overwrites sensitive temporary/working files with zero bytes before unlinking.
 *
 * Note: Android flash storage (F2FS/eMMC wear-leveling) can still retain prior physical
 * blocks at the hardware layer, so this is best-effort hygiene to ensure no plaintext
 * bytes remain addressable via the filesystem after deletion.
 */
object SecureFileWiper {
    private const val ZERO_BUFFER_BYTES = 64 * 1024

    fun secureDelete(file: File?): Boolean {
        if (file == null || !file.exists()) return false
        if (file.isDirectory) {
            file.listFiles()?.forEach { secureDelete(it) }
            return file.delete()
        }
        runCatching {
            val length = file.length()
            if (length > 0L && file.canWrite()) {
                val zeroBuf = ByteArray(ZERO_BUFFER_BYTES)
                RandomAccessFile(file, "rw").use { raf ->
                    raf.seek(0L)
                    var remaining = length
                    while (remaining > 0L) {
                        val chunk = minOf(remaining, ZERO_BUFFER_BYTES.toLong()).toInt()
                        raf.write(zeroBuf, 0, chunk)
                        remaining -= chunk
                    }
                    runCatching { raf.fd.sync() }
                }
            }
        }
        return runCatching { file.delete() }.getOrDefault(false)
    }

    fun sweepStaleFiles(dir: File, maxAgeMs: Long = 30L * 60L * 1000L) {
        if (!dir.exists() || !dir.isDirectory) return
        val cutoff = System.currentTimeMillis() - maxAgeMs
        dir.listFiles()?.forEach { child ->
            if (child.lastModified() < cutoff) {
                secureDelete(child)
            }
        }
    }

    fun wipeDirectoryContents(dir: File) {
        if (!dir.exists() || !dir.isDirectory) return
        dir.listFiles()?.forEach { secureDelete(it) }
    }
}
