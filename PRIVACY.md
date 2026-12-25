# Privacy Policy for CleanDraft

**Last updated:** December 25, 2026  
**Developer:** Sumit Redhu (`SumitRedhu/CleanDraft`)  
**Application ID:** `com.sumitredhu.cleandraft`

## Overview

CleanDraft is an offline-first Android PDF studio. CleanDraft does **not** collect, transmit, store, sell, or share any personal data, usage analytics, crash telemetry, or document contents with the developer or any third party.

## Zero Network Access

CleanDraft explicitly removes `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` in `AndroidManifest.xml` (verified by automated tests). The app cannot establish network connections or upload files off your device.

## Data Processed On-Device

All document operations—including viewing, merging, splitting, page reordering/rotation, signing, redaction, metadata scrubbing, compression, form filling, and optical character recognition (OCR)—are executed locally on your device.

- **Documents, Workspace & Encrypted Transcripts:** Imported or created PDFs and signatures are stored exclusively in CleanDraft's app-private storage, and cached OCR transcripts in the local Room database are encrypted at rest with an app-bound Android Keystore AES-256-GCM key (refusing plaintext fallback if the Keystore is unavailable). Android cloud/USB auto-backup is disabled (`android:allowBackup="false"`).
- **Decrypted Cache Hygiene:** Android's `PdfRenderer` requires an unlocked file handle to render password-protected PDFs. CleanDraft creates temporary decrypted cache copies under random filenames only during active rendering/OCR, overwrites and deletes them immediately in `finally` blocks, and wipes cache directories at startup and on vault lock (while noting that Android flash storage wear-leveling cannot guarantee hardware-level erasure if the OS kills the process mid-operation).
- **Clipboard Hygiene:** Sensitive text copied from the OCR screen is marked sensitive and automatically cleared from the clipboard after 60 seconds (or immediately when you lock the vault), without touching clipboard content placed by other apps.
- **Emergency Panic Wipe:** Triggering Panic Wipe in Privacy Shield (guarded by an explicit `WIPE` confirmation) clears in-memory session passwords and page caches, overwrites and deletes all workspace PDFs, legacy vault files, temp/export/scan caches, purges all Room document and signature rows, truncates SQLite WAL and runs `VACUUM`, deletes the Android Keystore transcript key, and clears the active clipboard best-effort while CleanDraft is in the foreground (on Android 10+, OS restrictions prevent apps from clearing clipboard items owned by other apps from the background; flash storage wear-leveling caveats also apply).
- **Biometric / Vault Lock:** If enabled, biometric authentication is handled directly by the Android OS (`BiometricPrompt`); CleanDraft never accesses or stores biometric credentials.

## Permissions Used

- **Camera (`android.permission.CAMERA`, optional):** Requested at runtime only when you open the document scanner to capture physical pages into PDFs. Images are processed locally on-device.
- **Files & Photos (Zero-Permission System Pickers):** CleanDraft uses Android's Storage Access Framework (`OpenDocument`) and Photo Picker (`PickVisualMedia`) rather than broad storage permissions, so the app only accesses files and photos you explicitly select.

## Third-Party Services & SDKs

CleanDraft bundles Google ML Kit's on-device text recognition library (`com.google.mlkit:text-recognition`) and PdfBox-Android (`com.tom-roush:pdfbox-android`) to process PDFs and OCR locally. Because network permissions are removed from the app manifest, no data leaves your device.

## Children's Privacy

CleanDraft does not knowingly collect any personal information from anyone, including children under 13, as zero data leaves the device.

## Changes to This Policy

Any updates to this policy will be published in this repository alongside the corresponding app release.

## Contact

If you have questions about this Privacy Policy, please contact the developer at **sumitredhu07@gmail.com** or open an issue at https://github.com/SumitRedhu/CleanDraft/issues.
