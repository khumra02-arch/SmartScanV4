# Third-party components (SmartScan & Print)

Status: compiled from the project's build files. Versions as pinned in `android/app/build.gradle.kts` and `.github/workflows/build.yml`. Licence texts must be re-checked against each upstream repository before a public release.

| Component | Version | Purpose | Licence | Network / Play services |
|---|---|---|---|---|
| OpenCV Android SDK | 4.10.0 | Page detection, perspective, image processing (native) | Apache-2.0 | none |
| Tesseract OCR (via Tesseract4Android) | 4.9.0 | Offline OCR | Apache-2.0 | none |
| tessdata_fast (eng, ara, urd) | main branch at build time | OCR language data, downloaded at build time and bundled | Apache-2.0 | build-time download only |
| AndroidX CameraX | 1.3.4 | Camera preview, capture, analysis | Apache-2.0 | none |
| Jetpack Compose / Material 3 | BOM 2024.09.03 | User interface | Apache-2.0 | none |
| kotlinx.coroutines | via AndroidX | Background work | Apache-2.0 | none |
| PdfBox-Android (com.tom-roush) | 2.0.27.0 | PDF password protection (AES) | Apache-2.0 | none |
| JUnit | 4.x | Unit tests only, not shipped | EPL-1.0 | none |
| **Google ML Kit Document Scanner** (optional "Pro scan") | 16.0.0-beta1 | Optional AI page scanner | Google proprietary terms (free to use, not open source) | **Requires Google Play services**; the model may download on first use |

Notes
- Pro scan is optional. If Google Play services are missing, the app's own camera and engine (fully offline, open source) remain the fallback.
- No advertising, analytics, payment or login SDKs are included.
- Documents, images and OCR text are never uploaded by the app.
