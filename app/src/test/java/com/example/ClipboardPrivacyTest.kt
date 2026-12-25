package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ui.components.ClipboardPrivacyHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.time.Duration

/**
 * Regression tests for the OCR screen clipboard privacy fix: sensitive text
 * copied via "Copy" used to sit on the system clipboard indefinitely.
 *
 * Policy under test (mirrors password-manager behavior):
 *  - our clip auto-clears SENSITIVE_CLIP_CLEAR_DELAY_MS after the last copy
 *  - our clip is cleared immediately when the user ends the vault session
 *  - a clip another app placed afterwards is never touched
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardPrivacyTest {

    private lateinit var context: Context
    private lateinit var clipboard: ClipboardManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }

    private fun clipIsCleared(): Boolean {
        val current = clipboard.primaryClip ?: return true
        return current.itemCount == 0 || current.getItemAt(0).text.isNullOrBlank()
    }

    @Test
    fun `sensitive clip auto-clears after the delay`() {
        val outcome = ClipboardPrivacyHelper.copySensitiveText(context, "OCR Text", "secret extracted text")
        assertTrue(outcome.success)
        assertEquals("secret extracted text", clipboard.primaryClip!!.getItemAt(0).text.toString())

        shadowOf(Looper.getMainLooper()).idleFor(
            Duration.ofMillis(ClipboardPrivacyHelper.SENSITIVE_CLIP_CLEAR_DELAY_MS + 1_000)
        )

        assertTrue("clip should have been auto-cleared", clipIsCleared())
    }

    @Test
    fun `a clip replaced by another app is not cleared`() {
        ClipboardPrivacyHelper.copySensitiveText(context, "OCR Text", "secret extracted text")

        // Simulate another app taking over the clipboard.
        clipboard.setPrimaryClip(ClipData.newPlainText("other", "someone else's text"))

        shadowOf(Looper.getMainLooper()).idleFor(
            Duration.ofMillis(ClipboardPrivacyHelper.SENSITIVE_CLIP_CLEAR_DELAY_MS + 1_000)
        )

        assertEquals(
            "must not clear a foreign clip",
            "someone else's text",
            clipboard.primaryClip!!.getItemAt(0).text.toString()
        )
    }

    @Test
    fun `ending the vault session clears our clip immediately`() {
        ClipboardPrivacyHelper.copySensitiveText(context, "OCR Text", "secret extracted text")
        assertEquals("secret extracted text", clipboard.primaryClip!!.getItemAt(0).text.toString())

        // The manual-lock path (setAppUnlocked(false)).
        ClipboardPrivacyHelper.clearSensitiveClipIfStillOurs(context)

        assertTrue("clip should be cleared when the session ends", clipIsCleared())
    }

    @Test
    fun `ending the vault session leaves a foreign clip alone`() {
        ClipboardPrivacyHelper.copySensitiveText(context, "OCR Text", "secret extracted text")
        clipboard.setPrimaryClip(ClipData.newPlainText("other", "someone else's text"))

        ClipboardPrivacyHelper.clearSensitiveClipIfStillOurs(context)

        assertEquals(
            "must not clear a foreign clip when the session ends",
            "someone else's text",
            clipboard.primaryClip!!.getItemAt(0).text.toString()
        )
    }

    @Test
    fun `clearing without a prior sensitive copy is a no-op`() {
        clipboard.setPrimaryClip(ClipData.newPlainText("other", "someone else's text"))

        ClipboardPrivacyHelper.clearSensitiveClipIfStillOurs(context)

        assertEquals(
            "someone else's text",
            clipboard.primaryClip!!.getItemAt(0).text.toString()
        )
    }

    @Test
    fun `panic wipe clears foreground clipboard even if set elsewhere`() {
        clipboard.setPrimaryClip(ClipData.newPlainText("label", "sensitive copied note"))

        ClipboardPrivacyHelper.clearClipboardOnPanicWipe(context)

        assertTrue("panic wipe must clear active foreground clipboard", clipIsCleared())
    }
}
