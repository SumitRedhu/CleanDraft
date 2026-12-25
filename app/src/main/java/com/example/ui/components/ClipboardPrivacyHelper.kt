package com.example.ui.components

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle

object ClipboardPrivacyHelper {

    const val MAX_CLIPBOARD_BYTES = 180_000
    const val MAX_INLINE_SHARE_CHARS = 100_000

    /**
     * How long the sensitive clip we own survives after the last copy. Bounds
     * exposure if the user walks away without clearing it, while leaving the
     * copy-then-paste-elsewhere flow intact.
     */
    const val SENSITIVE_CLIP_CLEAR_DELAY_MS = 60_000L

    data class CopyResult(
        val success: Boolean,
        val message: String
    )

    // Handler on the main looper drives the auto-clear; the clip itself lives
    // process-globally in the system service, so this object holds the only
    // bookkeeping of which clip belongs to us.
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingClear: Runnable? = null

    // Identity of the clip we last set — we only ever clear OUR clip, never
    // one another app (or the user) placed on the clipboard afterwards.
    private var ownedClipLabel: CharSequence? = null
    private var ownedClipText: CharSequence? = null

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
            ownedClipLabel = label
            ownedClipText = text
            scheduleAutoClear(cm)
            CopyResult(success = true, message = "Copied extracted text to clipboard.")
        } catch (_: Exception) {
            CopyResult(
                success = false,
                message = "Clipboard limit exceeded. Use Share or .TXT export."
            )
        }
    }

    /**
     * Clears our clip immediately if — and only if — it is still the primary
     * clip. Called when the user explicitly ends the vault session.
     */
    fun clearSensitiveClipIfStillOurs(context: Context) {
        cancelScheduledAutoClear()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (isPrimaryClipOurs(cm)) {
            clearPrimaryClipCompat(cm)
        }
        ownedClipLabel = null
        ownedClipText = null
    }

    /**
     * Best-effort clipboard wipe invoked while CleanDraft is in the foreground
     * during a user-initiated Panic Wipe. Android 10+ allows primary-clip writes
     * only from the focused foreground app.
     */
    fun clearClipboardOnPanicWipe(context: Context) {
        cancelScheduledAutoClear()
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clearPrimaryClipCompat(cm)
        }
        ownedClipLabel = null
        ownedClipText = null
    }

    private fun scheduleAutoClear(cm: ClipboardManager) {
        cancelScheduledAutoClear()
        val runnable = Runnable {
            pendingClear = null
            if (isPrimaryClipOurs(cm)) {
                clearPrimaryClipCompat(cm)
            }
            ownedClipLabel = null
            ownedClipText = null
        }
        pendingClear = runnable
        mainHandler.postDelayed(runnable, SENSITIVE_CLIP_CLEAR_DELAY_MS)
    }

    private fun cancelScheduledAutoClear() {
        pendingClear?.let { mainHandler.removeCallbacks(it) }
        pendingClear = null
    }

    private fun isPrimaryClipOurs(cm: ClipboardManager): Boolean {
        val label = ownedClipLabel ?: return false
        val text = ownedClipText ?: return false
        val current = cm.primaryClip ?: return false
        if (current.description?.label != label) return false
        return current.itemCount > 0 && current.getItemAt(0)?.text == text
    }

    private fun clearPrimaryClipCompat(cm: ClipboardManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                cm.clearPrimaryClip()
                return
            } catch (_: UnsupportedOperationException) {
                // Some environments (older Robolectric shadows) do not
                // implement clearPrimaryClip(); fall through to overwriting
                // with an empty clip.
            }
        }
        cm.setPrimaryClip(ClipData.newPlainText("", ""))
    }
}
