# Changelog

All notable changes to CleanDraft are documented in this file.

## [v1.1.1]

### Changed
- Maintenance release with no user-facing changes; safe in-place update over v1.1.0.
- Updated Kotlin coroutines to 1.11.0 across core, Android, and test artifacts.
- Updated KSP to 2.3.16 and AndroidX core-ktx to 1.20.0.
- Updated CI dependencies: actions/checkout 7, actions/setup-java 6, actions/upload-artifact 7, gradle/actions 6, and actions/cache 6.

## [v1.1.0]

### Added
- **Redaction Verification Report:** After applying blackout redactions, CleanDraft re-inspects the saved output PDF to prove zero recoverable text fragments remain on redacted pages and warns if additional PII patterns remain on untouched pages.
- **Paranoid Raster Export Mode:** Optional share-safe export setting in Privacy Shield that flattens every page into static bitmap pages on save/share to eliminate JavaScript, hidden layers, tracking links, and form fields.
- **Expanded On-Device PII Detection:** Added automatic recognition for Indian PAN, GSTIN, IFSC, ISO 13616 Mod-97 checksummed IBAN numbers, and TD3 Passport MRZ lines alongside Verhoeff-validated Aadhaar, email, SSN, payment cards, and phone numbers. Whole-document **All Pages PII** sweep added to the Redact screen.
- **CI Lint & Dependabot:** Added Android Lint gate to CI and weekly Gradle / GitHub Actions dependency monitoring.

### Changed & Hardened
- Bumped Compose BOM to 2026.12.00 (Compose UI 1.13.1, Material3 1.5.0) and raised compileSdk to 37.1 as the new artifacts require; CI now surfaces Gradle build errors as GitHub annotations.
- Switched `applicationId` to `com.sumitredhu.cleandraft`, enabled release R8 code shrinking + resource shrinking (`isMinifyEnabled = true`, `isShrinkResources = true`), and removed unused Firebase/secrets plugins and dead template catalog entries.
- Upgraded PDF password protection to **256-bit AES** (`encryptionKeyLength = 256`, `isPreferAES = true`) with a 6-character minimum passphrase and corrected UI encryption labels.
- Encrypted OCR transcripts stored in Room using an app-bound Android Keystore AES-256-GCM key that fails closed instead of falling back to plaintext storage.
- Added secure temp-file overwriting and aggressive stale-cache sweeping across decrypted preview/OCR/export directories.
- Made `exportSearchableOcrPdf` preserve pages that already contain embedded vector text while running ML Kit OCR only on scanned/image pages, and kept all-digital PDFs entirely off the ML Kit / raster pipeline.
- Omitted OCR transcripts by default in portable JSON backups with an explicit opt-in toggle.
- Encoded `BW_INK` camera scans losslessly to prevent JPEG ringing artifacts around crisp monochrome ink.
- Added [PRIVACY.md](PRIVACY.md).

## [v1.0.1]

### Fixed
- Fixed GitHub Actions CI & release test reliability for Robolectric Android SDK 36 artifact prefetching and caching.
- Preserved inherited page resources when copying/reordering pages and fixed opaque ARGB image compression and password preservation across document workflows.

## [v1.0.0]

### Added
- Initial release of CleanDraft zero-network offline PDF studio: PDF viewer, merge studio, split/reorder/rotate, drawing signatures with SHA-256 checksums, blackout redaction & highlights, metadata inspector & scrubber, watermark/page numbering, AcroForm fill, camera/photo scanner, and on-device ML Kit OCR.
