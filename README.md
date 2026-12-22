# CleanDraft

Zero-snooping, offline PDF studio for Android: merge, split, sign, redact, scrub metadata and run on-device OCR — all inside a vault-protected workspace, with no way for a single byte to leave the device.

## Privacy model

- **No network access — ever.** The app does not request the `INTERNET` or `ACCESS_NETWORK_STATE` permission. This is not just policy: it is enforced by a unit test (`ManifestGuardTest`), so the promise cannot regress unnoticed.
- **Vault-protected workspace.** Documents live in an app-private workspace behind the app's vault lock. Ending the session also clears any sensitive text CleanDraft placed on the clipboard.
- **Clipboard hygiene.** Text copied from the OCR screen auto-clears after 60 seconds, and a clip that another app placed in the meantime is never touched.
- **Encryption survives processing.** Password-protected PDFs stay protected in every output: edit, split, sign, form-fill, markup/redact, OCR, watermark/page numbers and compression all re-apply your password before saving.

See [PRIVACY.md](PRIVACY.md) for the full Privacy Policy used for Google Play distribution.

## Features

- **Merge & split** — combine PDFs or split into chunks, with a share-sheet merge queue
- **Page tools** — reorder, rotate and extract pages
- **Metadata scrub & Paranoid Raster Export** — strip identifying metadata, scripts, and links, or flatten every page to static images on export/share
- **Compression** — per-image recompression, with the vector structure preserved
- **Signing** — draw your signature; optional audit stamp with SHA-256 checksum
- **Redaction, verification & markups** — blackout redaction flattened to pixels with automated post-save zero-text verification, plus highlights and on-device PII sweep (Email, Phone, SSN, Card, Aadhaar, PAN, GSTIN, IFSC, IBAN, Passport MRZ)
- **Watermark & page numbers**
- **Form filling** — interactive AcroForm fill, flattened or editable output
- **On-device OCR** — turn scans into searchable PDFs using on-device text recognition
- **Share-sheet intake** — mixed batches (PDFs + images + text files) are classified per item and routed correctly

## Build from source

Requirements: JDK 21 and the Android SDK (compileSdk 36.1).

The debug build type expects a debug keystore at the repository root (it is gitignored):

```bash
keytool -genkeypair -keystore debug.keystore -alias androiddebugkey \
  -storepass android -keypass android -keyalg RSA -keysize 2048 \
  -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
```

Build and test (this is exactly what CI runs on every push and pull request):

```bash
./gradlew assembleDebug
./gradlew :app:testDebugUnitTest
```

## Releases and updates

Releases are cut by pushing a `vX.Y.Z` tag. CI then runs the test suite, stamps the tag into `versionName`/`versionCode`, builds **one signed APK and one signed AAB**, and publishes both as a GitHub Release.

| Channel | Status |
| --- | --- |
| **GitHub Releases + [Obtainium](https://github.com/ImranR98/Obtainium)** | Available now |
| **Play Store** | Not listed yet — every release ships a signed AAB ready for the Play Console |
| **IzzyOnDroid** | Planned — redistributes the release APKs |
| **F-Droid** | Not requested yet — see the note below |

### Updating with Obtainium

1. Install Obtainium and add a GitHub app pointing at `SumitRedhu/CleanDraft`.
2. Obtainium tracks the releases here and offers the signed APK whenever a new tag is published.

All release builds are signed with the same upload key, so updates — via Obtainium, sideloading, or a store — install directly over the previous version. A signature mismatch would force users to uninstall first, so the release key must never change after the first public release.

### Versioning

Tags drive both the display version and the internal version code:

```
vX.Y.Z  ->  versionName "X.Y.Z"
            versionCode X*1_000_000 + Y*10_000 + Z*100
```

The scheme is strictly increasing, so every channel (Obtainium, Play, F-Droid tooling) can reliably detect updates.

### A note on F-Droid

F-Droid builds apps itself from source and requires every dependency to be free software. CleanDraft currently uses Google's bundled ML Kit text-recognition library for on-device OCR, which F-Droid policy treats as non-free; inclusion would require replacing that dependency with a free OCR engine (or making it optional). IzzyOnDroid, which redistributes pre-built release APKs, does not have this restriction.

### Maintainer: release signing setup

CI signs release artifacts using repository secrets, consumed by the signing configuration that already exists in `app/build.gradle.kts` (key alias `upload`):

| Secret | Value |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | Base64 of the upload keystore (`KEYSTORE_BASE64` also accepted) |
| `STORE_PASSWORD` | Keystore password |
| `KEY_PASSWORD` | Key password |

```bash
keytool -genkeypair -v -keystore my-upload-key.jks -alias upload \
  -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 my-upload-key.jks   # paste the output as the RELEASE_KEYSTORE_BASE64 secret
```

Cut a release by pushing a SemVer tag (or triggering **Actions → Release → Run workflow**):

```bash
git tag v1.0.0
git push origin v1.0.0
```

## License

Apache License 2.0 — see [LICENSE](LICENSE).
