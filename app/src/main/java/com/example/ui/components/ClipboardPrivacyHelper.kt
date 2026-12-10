package com.example.ui.components

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

object ClipboardPrivacyHelper {

    const val MAX_CLIPBOARD_BYTES = 180_000
    const val MAX_INLINE_SHARE_CHARS = 100_000

    data class CopyResult(
        val success: Boolean,
        val message: String
    )

    fun copySensitiveText(context: Context, label: String, text: String): CopyResult {
        val byteCount = text.toByteArray(Charsets.UTF_8).size
        if (byteCount > MAX_CLIPBOARD_BYTES) {
            return CopyResult(
                success = false,
                message = "Extracted text is too large for clipboard (${byteCount / 1024} KB). Use Share or .TXT export."
            )
        }
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText(label, text).apply {
                description.extras = PersistableBundle().apply {
                    val extraKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        ClipDescription.EXTRA_IS_SENSITIVE
                    } else {
                        "android.content.extra.IS_SENSITIVE"
                    }
                    putBoolean(extraKey, true)
                }
            }
            cm.setPrimaryClip(clip)
            CopyResult(success = true, message = "Copied extracted text to clipboard.")
        } catch (_: Exception) {
            CopyResult(
                success = false,
                message = "Clipboard limit exceeded. Use Share or .TXT export."
            )
        }
    }
}
