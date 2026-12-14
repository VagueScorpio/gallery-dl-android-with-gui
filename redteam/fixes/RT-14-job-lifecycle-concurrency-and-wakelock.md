# Fix Log: RT-14 — Serialize Job Lifecycle Transitions & Synchronize/Renew `WakeLock`

## Before Fix

### The Finding
1. `GalleryRepository.deleteJob(jobId)` (`GalleryRepository.kt:288-300`) immediately deletes the DB row and `stagingDir` while the Python worker thread is still running, allowing `onFileSuccess` to call `recordDownloadedFile()` with a stale `runningJob` and insert orphan media rows.
2. `GalleryRepository.retryJob(jobId)` (`GalleryRepository.kt:261-286`) does not check `target.status.isTerminal`, allowing active jobs to be reset to `QUEUED` mid-flight.
3. `pauseJob()`, `resumeJob()`, and `cancelJob()` launch unsynchronized coroutines on `Dispatchers.IO`, allowing out-of-order state desync between Kotlin `JobStatus` and Python `JobControl`.
4. `DownloadQueueService.wakeLock` (`DownloadQueueService.kt:126-146`) is mutated unsynchronized across IO and Main threads and its 30-minute timeout is never renewed during long multi-file galleries.

### What Needs to Be Fixed
1. Add a `jobControlMutex = Mutex()` in `GalleryRepository` to serialize `pauseJob`, `resumeJob`, `cancelJob`, `retryJob`, and `deleteJob`.
2. Guard `retryJob` so only terminal jobs (`COMPLETED`, `FAILED`, `CANCELLED`) can be re-queued.
3. Track active job deletion / verify the job still exists in `_jobs` inside `recordDownloadedFile()` before inserting media, and defer staging-dir cleanup for an active job until `executeSingleJob`'s `finally` block (via `cleanupStagingIfJobDeleted(jobId)`).
4. Synchronize `acquireWakeLock()` / `releaseWakeLock()` in `DownloadQueueService` on a dedicated `wakeLockGuard` and refresh the 30-minute rolling timeout on `onFileStart` / `onFileSuccess`.

### How It Should Be Fixed & Why
Serializing state mutations through a coroutine `Mutex` prevents out-of-order engine/DB updates without blocking threads; verifying job existence before recording media stops orphan rows; and synchronizing + renewing the rolling `WakeLock` prevents both thread races and mid-gallery CPU sleep on huge galleries.

---

## After Fix

### What Was Fixed
- `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt`:
  - Added `jobControlMutex = Mutex()` serializing `pauseJob()`, `resumeJob()`, `cancelJob()`, `retryJob()`, `deleteJob()`, and `clearFinishedJobs()`.
  - Guarded `retryJob()` with `if (!target.status.isTerminal) return@withLock` and `cancelJob()` with `if (!target.status.isActive) return@withLock`.
  - Guarded `recordDownloadedFile()` with `if (_jobs.value.none { it.id == job.id }) return null` so late callbacks after job deletion cannot insert orphan media rows.
  - Updated `deleteJob()` to defer staging directory deletion when a job is active in Python, and added `cleanupStagingIfJobDeleted(jobId)`.
- `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt`:
  - Wrapped `executeSingleJob()` in `try { ... } finally { repo.cleanupStagingIfJobDeleted(jobId) }`.
  - Synchronized `acquireWakeLock()` and `releaseWakeLock()` on `wakeLockGuard = Any()`, and renewed the 30-minute rolling `WakeLock` timeout on `onFileStart()` and `onFileSuccess()`.

Before (`GalleryRepository.kt:261-263`):
```kotlin
fun retryJob(jobId: String) {
    scope.launch {
        updateJobInMemoryAndDb(jobId, persist = true) { ... }
```

After (`GalleryRepository.kt`):
```kotlin
fun retryJob(jobId: String) {
    scope.launch {
        jobControlMutex.withLock {
            val target = _jobs.value.firstOrNull { it.id == jobId } ?: return@withLock
            if (!target.status.isTerminal) return@withLock
            updateJobInMemoryAndDb(jobId, persist = true) { ... }
```

### How It Was Fixed
A single coroutine `Mutex` prevents out-of-order engine/DB job transitions; deferred staging cleanup + existence check prevent orphan media rows and active-directory deletion races; and synchronized rolling `WakeLock` renewal prevents both cross-thread races and premature CPU sleep on long galleries.

### How It Relates to the Rest of the App
Stabilizes all `QueueScreen` and notification action buttons (`Pause`, `Resume`, `Cancel`, `Retry`, `Delete`, `Clear Done`) and long background `DownloadQueueService` runs.

### Test Result After Fix
- `./gradlew assembleDebug testDebugUnitTest --offline --no-daemon`: `BUILD SUCCESSFUL`.
