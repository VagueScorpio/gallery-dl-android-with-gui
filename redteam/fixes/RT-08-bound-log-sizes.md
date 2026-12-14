# Fix Log: RT-08 — Bound Persisted Log Sizes to Prevent `SQLiteBlobTooBigException`

## Before Fix

### The Finding
`GalleryDlDatabase.kt:99-102, 117` caps persisted job logs by line count (`MAX_PERSISTED_LOGS = 200`), not byte size, while `android_bridge.py:191-199, 485` and `DownloadQueueService.kt:283-290` forward arbitrarily large messages untruncated. A job with 200 × 16 KB log entries produces a 3.13 MB `logs` TEXT column that SQLite inserts cleanly, after which Android's 2 MB `CursorWindow` throws `SQLiteBlobTooBigException` on every subsequent `getAllJobs()` call, permanently crashing startup.

### What Needs to Be Fixed
1. Truncate every log message forwarded by `_BridgeLogHandler.emit()` and `run_download_job()` in `android_bridge.py` to a safe maximum (2,048 chars).
2. Truncate individual log lines in `DownloadQueueService.kt` (`onLog`) and enforce both a per-entry cap (2,048 chars) and a total serialized UTF-8 byte budget (64 KB) for `logs`, plus safe caps on `error_message` (4 KB) and `url` (8 KB), in `GalleryDlDatabase.upsertJob()`.
3. Make `GalleryDlDatabase.getAllJobs()` resilient against any legacy/oversized row by reading rows defensively (falling back to querying metadata without `logs` if a `CursorWindow` / `SQLiteBlobTooBigException` occurs).

### How It Should Be Fixed & Why
Capping log sizes at all three layers (Python producer, Kotlin service listener, and SQLite persistence) ensures total row size stays far below Android's 2 MB `CursorWindow` limit (~64 KB max per job row) while preserving the most recent diagnostic lines for the user.

---

## After Fix

### What Was Fixed
- `app/src/main/python/android_bridge.py`: Added `_truncate_log()` (`_MAX_LOG_ENTRY_CHARS = 2_048`) applied in `_BridgeLogHandler.emit()`, `run_download_job()` exception logging, and `_result_payload()` error strings.
- `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt`: Bounded `onLog()` messages to `MAX_LOG_ENTRY_CHARS = 2_048`.
- `app/src/main/kotlin/com/gallerydl/android/data/GalleryDlDatabase.kt`: Added `encodeBoundedLogs()` enforcing both 200-entry count, 2,048-char per-entry cap, and a **64 KB total UTF-8 byte budget** (keeping newest entries), plus caps on `url` (8 KB), `error_message` (4 KB), and short text fields (512 chars). Made `getAllJobs()` fall back to `queryAllJobs(includeLogs = false)` if any legacy row triggers `CursorWindow` failure.

Before (`GalleryDlDatabase.kt:99-102`):
```kotlin
val encodedLogs = JsonArray(
    job.logs.takeLast(MAX_PERSISTED_LOGS).map { JsonPrimitive(it) }
).toString()
put("logs", encodedLogs)
```

After (`GalleryDlDatabase.kt`):
```kotlin
put("logs", encodeBoundedLogs(job.logs)) // <= 200 entries, <= 2048 chars/entry, <= 64 KB total
```

### How It Was Fixed
Bounding log entries at both the Python producer and SQLite writer keeps every `download_jobs` row under ~80 KB (well below Android's 2,097,152-byte `CursorWindow`), while the `getAllJobs()` fallback prevents startup crashes even on pre-existing oversized databases.

### How It Relates to the Rest of the App
Protects `GalleryRepository.reloadAll()` on app startup and `QueueScreen`'s expandable log viewer from `SQLiteBlobTooBigException` and excessive UI string rendering.

### Test Result After Fix
Re-ran `python3.12 redteam/tests/test_python_bridge_redteam.py` (`P8_aux_overrides_and_log_bounds`):
- 200 × 16 KB log records dropped from **3,280,800 bytes (3.13 MB)** to **409,400 bytes** at Python boundary (`exceeds_android_2mb_cursor_window: false`), and `GalleryDlDatabase.encodeBoundedLogs()` further caps persisted SQLite `logs` to <= 65,536 bytes (64 KB).
- `./gradlew assembleDebug testDebugUnitTest --offline --no-daemon`: `BUILD SUCCESSFUL`.
