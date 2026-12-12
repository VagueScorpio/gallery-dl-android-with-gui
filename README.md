# GalleryDL for Android

A native Material 3 Jetpack Compose Android GUI powered by the embedded Python **`gallery-dl`** engine (via [Chaquopy](https://chaquo.com/chaquopy/)), giving full support for **290+ gallery and image-hosting extractors** directly on-device.

## Features

- **URL Downloader & Live Extractor Detection:** Paste any gallery, album, artist, or post URL and immediately verify which `gallery-dl` extractor matches before starting. Search all bundled extractors from the built-in Supported Sites explorer.
- **Android Share Sheet Target:** Share links directly from Chrome, Reddit, X, Pixiv, or any other Android app via **"Download with GalleryDL"** (supports both review-before-download and automatic enqueueing).
- **Batch URLs & Input File Import:** Paste multi-line URL lists or import `gallery-dl` `.txt` input files (supports `#` comments and duplicate deduplication).
- **Background Download Queue & Foreground Service:** Sequential FIFO download queue running inside a `dataSync` Foreground Service with live progress notification (current file, transfer speed, saved/skipped counts, plus **Pause/Resume** and **Cancel** notification actions) and expandable per-job console logs.
- **Built-in Gallery Viewer & Scoped Storage Export:** Browse downloaded files in a searchable, site-filterable grid with a full-screen swipeable, pinch-to-zoom Lightbox, metadata sheet, Share/Open External via `FileProvider`, and automatic export to public `Pictures/GalleryDL`, `Movies/GalleryDL`, and `Download/GalleryDL` folders via `MediaStore`.
- **Cookies, Site Logins & `gallery-dl.conf` Editor:** Import Netscape `cookies.txt` files (or paste directly), store per-site extractor credentials (`username`/`password`), edit raw `gallery-dl.conf` JSON with live syntax validation/formatting, and toggle SQLite duplicate archiving, rate limits, and custom User-Agent.

## Project Structure

```text
gallery-dl-android/
├── app/src/main/python/
│   ├── android_bridge.py        # Chaquopy bridge (AndroidDownloadJob, pause/cancel, progress/logging)
│   └── gallery_dl/              # Bundled gallery-dl source package (all extractors/downloaders)
└── app/src/main/kotlin/com/gallerydl/android/
    ├── GalleryDlApplication.kt  # Chaquopy bootstrap & notification channels
    ├── MainActivity.kt          # Compose host & ACTION_SEND Share Sheet intake
    ├── engine/GalleryDlEngine.kt
    ├── data/                    # SQLite persistence, SettingsStore, GalleryRepository
    ├── storage/MediaStoreExporter.kt
    ├── service/DownloadQueueService.kt
    └── ui/                      # ViewModel + Download, Queue, Gallery, Settings screens
```

## Build & Install

```bash
# Build debug APK and run JVM unit tests
./gradlew assembleDebug testDebugUnitTest

# APK output
# app/build/outputs/apk/debug/app-debug.apk

# Install onto a connected Android device or emulator (arm64-v8a / x86_64)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Requirements

- Android 8.0+ (`minSdk = 26`, `compileSdk = 36`, `targetSdk = 36`)
- Supported ABIs: `arm64-v8a`, `x86_64` (Python 3.12 via Chaquopy 17.2.0)
- Build host requires Python 3.12 (`/usr/bin/python3.12`) for Chaquopy pip wheel resolution
