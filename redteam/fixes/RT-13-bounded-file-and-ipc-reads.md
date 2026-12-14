# Fix Log: RT-13 — Enforce Bounded Reads on Imported Files & Share Sheet IPC

## Before Fix

### The Finding
1. `GalleryRepository.importCookieFromUri()` (`GalleryRepository.kt:370`) and `GalleryDlViewModel.importBatchFile()` (`GalleryDlViewModel.kt:155`) call `bufferedReader().use { it.readText() }` with no byte cap while both pickers allow `"*/*"`, enabling `OutOfMemoryError` crashes if a large file is picked.
2. `MainActivity.handleIncomingIntent()` (`MainActivity.kt:54-80`) concatenates unbounded `EXTRA_TEXT`/`EXTRA_HTML_TEXT`/`clipData` on the Main thread with no size or item cap, and `GalleryDlViewModel.handleSharedText()` auto-enqueues unbounded URLs when `autoEnqueueSharedUrls` is enabled.

### What Needs to Be Fixed
1. Add a shared bounded UTF-8 text stream reader (`Formatters.readBoundedText(inputStream, maxBytes)`) and enforce limits: 2 MB max for cookies files (`importCookieFromUri` / `importCookieText`), 1 MB max for batch URL files (`importBatchFile`).
2. Cap `MainActivity.handleIncomingIntent()` to max 50 `clipData` items and 128 KB combined text on intake.
3. Cap `handleSharedText()` auto-enqueue to 25 URLs (if more are shared, fall back to the confirmation banner instead of silently starting hundreds of background jobs).

### How It Should Be Fixed & Why
Reading streams in fixed 8 KB chunks with a running byte counter prevents JVM heap spikes before allocation occurs, and bounding Share Sheet intake protects the UI thread and prevents external apps from flooding the background queue.

---

## After Fix

### What Was Fixed
- `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt`: Added `FileTooLargeException`, `MAX_COOKIE_FILE_BYTES` (2 MB), `MAX_BATCH_FILE_BYTES` (1 MB), `MAX_SHARED_TEXT_CHARS` (128 KB), and `readBoundedText(inputStream, maxBytes)` which reads in 8 KB chunks and aborts before allocating unbounded heap.
- `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt`: Switched `importCookieFromUri()` to `Formatters.readBoundedText(..., MAX_COOKIE_FILE_BYTES)` and added UTF-8 byte cap in `importCookieText()`.
- `app/src/main/kotlin/com/gallerydl/android/ui/GalleryDlViewModel.kt`: Switched `importBatchFile()` to `Formatters.readBoundedText(..., MAX_BATCH_FILE_BYTES)` with clear error reporting, and capped `handleSharedText()` auto-enqueue to `MAX_AUTO_ENQUEUE_SHARED_URLS = 25` (falling back to confirmation banner for larger shared batches).
- `app/src/main/kotlin/com/gallerydl/android/MainActivity.kt`: Bounded `handleIncomingIntent()` to `MAX_SHARED_CLIP_ITEMS = 50` and `MAX_SHARED_TEXT_CHARS = 128 KB`.
- `app/src/test/kotlin/com/gallerydl/android/FormattersTest.kt`: Added `readBoundedText_enforcesMaxBytes` unit test.

Before (`GalleryRepository.kt:370` & `GalleryDlViewModel.kt:155`):
```kotlin
context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
```

After (`GalleryRepository.kt` & `GalleryDlViewModel.kt`):
```kotlin
context.contentResolver.openInputStream(uri)?.use { stream ->
    Formatters.readBoundedText(stream, Formatters.MAX_COOKIE_FILE_BYTES) // or MAX_BATCH_FILE_BYTES
}
```

### How It Was Fixed
Bounded streaming reads fail fast with `FileTooLargeException` before large files can exhaust the Android JVM heap, and Share Sheet intake caps protect the UI thread and queue against external app flooding.

### How It Relates to the Rest of the App
Hardens both document pickers (`DownloadScreen` batch `.txt`, `SettingsScreen` cookies file), pasted cookies dialog, and exported `MainActivity` Share Sheet intake.

### Test Result After Fix
- `./gradlew testDebugUnitTest --offline --no-daemon`: `readBoundedText_enforcesMaxBytes` PASSED.
- `./gradlew assembleDebug --offline --no-daemon`: `BUILD SUCCESSFUL`.
