# Fix Log: RT-16 — Transactional Batch DB Inserts & Batch URL Probing

## Before Fix

### The Finding
In `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:111-144`, `enqueueUrls()` runs `engine.probeUrl()` (which clears and rebuilds `gallery_dl.config` from scratch) and `db.upsertJob(item)` (a separate autocommit SQLite `fsync` transaction) sequentially once per URL. Enqueuing a 200-URL batch triggers 200 config rebuilds and 200 flash fsyncs.

### What Needs to Be Fixed
1. Add `probe_urls(urls_json, config_json)` to `android_bridge.py` (and `GalleryDlEngine.probeUrls()`) so a batch applies configuration once, probes all URLs in a single pass, and clears config in `finally:`.
2. Add transactional `upsertJobs(jobs: List<DownloadJobItem>)` to `GalleryDlDatabase.kt` using `beginTransaction()` / `setTransactionSuccessful()` / `endTransaction()`.
3. Update `GalleryRepository.enqueueUrls()` to use `engine.probeUrls()` and `db.upsertJobs()`.

### How It Should Be Fixed & Why
Batching both the Python config application and the SQLite transaction reduces $O(N)$ config rebuilds and $O(N)$ flash fsyncs down to $O(1)$ while keeping exact per-URL extractor metadata in the queue UI.

---

## After Fix

### What Was Fixed
- `app/src/main/python/android_bridge.py`: Added `probe_urls(urls_json, config_json)` which initializes `gallery_dl.config` once under `_config_mutation_lock`, probes every URL in the list, and clears config in `finally:`.
- `app/src/main/kotlin/com/gallerydl/android/engine/GalleryDlEngine.kt`: Added `probeUrls(urls, configJson)`.
- `app/src/main/kotlin/com/gallerydl/android/data/GalleryDlDatabase.kt`: Added transactional `upsertJobs(jobs: List<DownloadJobItem>)` wrapped in `beginTransaction()` / `setTransactionSuccessful()` / `endTransaction()`.
- `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt`: Updated `enqueueUrls()` to batch-probe via `engine.probeUrls()` and bulk-persist via `db.upsertJobs(newJobs)`.

Before (`GalleryRepository.kt:117-137`):
```kotlin
val newJobs = cleaned.mapIndexed { idx, url ->
    val probe = runCatching { engine.probeUrl(...) }.getOrNull()
    val item = DownloadJobItem(...)
    db.upsertJob(item) // N separate autocommit transactions
    item
}
```

After (`GalleryRepository.kt`):
```kotlin
val probes = runCatching { engine.probeUrls(cleaned, settings.value.rawConfigJson) }.getOrDefault(emptyMap())
val newJobs = cleaned.mapIndexed { idx, url -> ... }
db.upsertJobs(newJobs) // Single SQLite transaction
```

### How It Was Fixed
Batching config initialization in Python and wrapping SQLite inserts in a single transaction eliminates $N-1$ redundant JSON parses/config clears and $N-1$ flash storage `fdatasync` calls during batch URL imports.

### How It Relates to the Rest of the App
Speeds up `DownloadScreen` batch `.txt` / multi-line enqueues and `MainActivity` multi-URL Share Sheet intake.

### Test Result After Fix
- `./gradlew assembleDebug testDebugUnitTest --offline --no-daemon`: `BUILD SUCCESSFUL`.
