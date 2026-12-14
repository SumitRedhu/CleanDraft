package com.example.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy

/**
 * A document loaded with the user's password is decrypted in memory; saving it
 * directly (or with `isAllSecurityToBeRemoved = true`) silently turns the
 * processed workspace copy into an UNPROTECTED file. Every flow that loads a
 * password-protected source and saves a new copy must call this right before
 * saving, mirroring the metadata-scrub flow.
 *
 * The protection is re-applied with full access: the password — not permission
 * bits — is the protection the user chose for these documents, and a processed
 * copy must not become less usable than its source.
 */
internal fun PDDocument.reapplyPasswordProtection(password: String?) {
    if (password.isNullOrEmpty()) return
    // protect() resets isAllSecurityToBeRemoved, which is exactly what we want
    // here: any earlier "save decrypted" intent is overridden.
    isAllSecurityToBeRemoved = false
    val policy = StandardProtectionPolicy(password, password, AccessPermission()).apply {
        encryptionKeyLength = 256
        isPreferAES = true
    }
    protect(policy)
}
