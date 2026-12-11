package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.ui.CleanDraftApp
import com.example.ui.CleanDraftViewModel
import com.example.ui.theme.CleanDraftTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {

    private val cleanDraftViewModel: CleanDraftViewModel by viewModels()
    private val pendingExternalIntentFlow = MutableStateFlow<Intent?>(null)
    private var incomingIntentConsumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        incomingIntentConsumed = savedInstanceState?.getBoolean(KEY_INTENT_CONSUMED, false) ?: false
        if (!incomingIntentConsumed) {
            pendingExternalIntentFlow.value = intent
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    cleanDraftViewModel.uiState,
                    pendingExternalIntentFlow
                ) { state, pendingIntent ->
                    state to pendingIntent
                }.collect { (state, pendingIntent) ->
                    if (state.privacySettings.flagSecureEnabled) {
                        window.setFlags(
                            WindowManager.LayoutParams.FLAG_SECURE,
                            WindowManager.LayoutParams.FLAG_SECURE
                        )
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                    if (state.isAppUnlocked == true && pendingIntent != null) {
                        incomingIntentConsumed = true
                        pendingExternalIntentFlow.value = null
                        handleIncomingIntent(pendingIntent)
                    }
                }
            }
        }
        setContent {
            CleanDraftTheme {
                CleanDraftApp(viewModel = cleanDraftViewModel)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_INTENT_CONSUMED, incomingIntentConsumed)
    }

    override fun onStart() {
        super.onStart()
        cleanDraftViewModel.onAppForegrounded()
    }

    override fun onResume() {
        super.onResume()
        cleanDraftViewModel.onActivityResumed()
    }

    override fun onPause() {
        cleanDraftViewModel.onActivityPaused()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            cleanDraftViewModel.onAppBackgrounded()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        incomingIntentConsumed = false
        setIntent(intent)
        pendingExternalIntentFlow.value = intent
    }

    private fun resolveEffectiveType(declaredType: String, uri: Uri): String {
        if (declaredType.isNotBlank() && declaredType != "*/*" && declaredType != "application/octet-stream") {
            return declaredType
        }
        return runCatching { contentResolver.getType(uri).orEmpty() }
            .getOrDefault("")
            .ifBlank { declaredType }
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        val action = incoming.action ?: return
        val type = incoming.type.orEmpty()

        when (action) {
            Intent.ACTION_VIEW -> {
                val uri = incoming.data ?: return
                val effectiveType = resolveEffectiveType(type, uri)
                val lower = uri.toString().lowercase()
                when {
                    effectiveType == "application/pdf" || effectiveType == "application/x-pdf" || lower.endsWith(".pdf") ->
                        cleanDraftViewModel.handleIncomingPdfUris(listOf(uri), mergeQueue = false)
                    effectiveType.startsWith("image/") ->
                        cleanDraftViewModel.handleIncomingImageUris(listOf(uri))
                    effectiveType == "text/markdown" || effectiveType == "text/plain" ||
                        lower.endsWith(".md") || lower.endsWith(".txt") ->
                        cleanDraftViewModel.importMarkdownOrTextFile(uri)
                }
            }
            Intent.ACTION_SEND -> {
                val uri = IntentCompat.getParcelableExtra(incoming, Intent.EXTRA_STREAM, Uri::class.java)
                val sharedText = incoming.getStringExtra(Intent.EXTRA_TEXT)
                if (uri != null) {
                    val effectiveType = resolveEffectiveType(type, uri)
                    val lower = uri.toString().lowercase()
                    when {
                        effectiveType == "application/pdf" || effectiveType == "application/x-pdf" || lower.endsWith(".pdf") ->
                            cleanDraftViewModel.handleIncomingPdfUris(listOf(uri), mergeQueue = false)
                        effectiveType.startsWith("image/") ->
                            cleanDraftViewModel.handleIncomingImageUris(listOf(uri))
                        effectiveType == "text/markdown" || effectiveType == "text/plain" ||
                            lower.endsWith(".md") || lower.endsWith(".txt") ->
                            cleanDraftViewModel.importMarkdownOrTextFile(uri)
                    }
                } else if (!sharedText.isNullOrBlank()) {
                    val subject = incoming.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
                    cleanDraftViewModel.openMarkdownWithText(subject, sharedText)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = IntentCompat.getParcelableArrayListExtra(
                    incoming,
                    Intent.EXTRA_STREAM,
                    Uri::class.java
                ).orEmpty()
                if (uris.isEmpty()) return
                // Share sheets often hand over MIXED batches (e.g. two scans
                // plus a photo). Routing the whole batch by the first item's
                // type — the old behavior — sent PDFs to the image importer
                // and images to the PDF importer, silently dropping the
                // mismatched files. Classify every stream by its own type so
                // mixed batches import everything.
                val classification = classifyIncomingStreams(uris, type) { uri ->
                    runCatching { contentResolver.getType(uri) }.getOrNull()
                }
                // Text files first so that, for mixed batches, the final
                // screen state settles on the Files tab / merge queue for the
                // more actionable PDFs.
                classification.texts.forEach { cleanDraftViewModel.importMarkdownOrTextFile(it) }
                if (classification.images.isNotEmpty()) {
                    cleanDraftViewModel.handleIncomingImageUris(classification.images)
                }
                if (classification.pdfs.isNotEmpty()) {
                    cleanDraftViewModel.handleIncomingPdfUris(
                        classification.pdfs,
                        mergeQueue = classification.pdfs.size >= 2
                    )
                }
            }
        }
    }

    companion object {
        private const val KEY_INTENT_CONSUMED = "cleandraft_incoming_intent_consumed"
    }
}

/**
 * Classification of an ACTION_SEND_MULTIPLE stream batch by per-item type.
 */
internal data class IncomingStreamClassification(
    val pdfs: List<Uri>,
    val images: List<Uri>,
    val texts: List<Uri>
)

/**
 * Classifies each shared stream individually. Per-item type lookup takes
 * precedence (senders of mixed batches declare only the first item's type
 * or a generic wildcard); the declared type is used as a fallback when an
 * item's own type cannot be resolved; well-known file extensions break
 * remaining ties.
 */
internal fun classifyIncomingStreams(
    uris: List<Uri>,
    declaredType: String,
    lookupType: (Uri) -> String?
): IncomingStreamClassification {
    val pdfs = mutableListOf<Uri>()
    val images = mutableListOf<Uri>()
    val texts = mutableListOf<Uri>()
    uris.forEach { uri ->
        val lower = uri.toString().lowercase()
        val lookedUp = runCatching { lookupType(uri).orEmpty() }.getOrDefault("")
        val effectiveType = when {
            lookedUp.isNotBlank() && lookedUp != "*/*" && lookedUp != "application/octet-stream" -> lookedUp
            declaredType.isNotBlank() && declaredType != "*/*" && declaredType != "application/octet-stream" -> declaredType
            else -> lookedUp.ifBlank { declaredType }
        }
        when {
            effectiveType == "application/pdf" || effectiveType == "application/x-pdf" ||
                lower.endsWith(".pdf") -> pdfs.add(uri)
            effectiveType.startsWith("image/") -> images.add(uri)
            effectiveType == "text/markdown" || effectiveType == "text/plain" ||
                lower.endsWith(".md") || lower.endsWith(".txt") -> texts.add(uri)
        }
    }
    return IncomingStreamClassification(pdfs = pdfs, images = images, texts = texts)
}
