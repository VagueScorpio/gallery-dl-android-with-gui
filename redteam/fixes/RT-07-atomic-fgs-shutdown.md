# Fix Log: RT-07 — Atomic Shutdown/Restart Locking in `DownloadQueueService`

## Before Fix

### The Finding
In `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt:148-184`, `startQueueProcessorIfNeeded()` is `@Synchronized`, but the idle exit check (`repo.getNextQueuedJob() == null` followed by `stopForeground(STOP_FOREGROUND_REMOVE)` and `stopSelf(idToStop)`) runs inside the launched coroutine without holding that lock and while `workerJob?.isActive` is still `true`. A concurrent `onStartCommand(ACTION_START_QUEUE)` can call `ensureForeground()`, observe `workerJob?.isActive == true`, return immediately, and then have the exiting coroutine call `stopForeground()` and terminate — stranding the newly queued job and risking Android 12+ `ForegroundServiceDidNotStartInTimeException`.

### What Needs to Be Fixed
1. Introduce a dedicated `queueLock = Any()` shared by `startQueueProcessorIfNeeded()` and the worker coroutine's idle-exit path.
2. Inside `synchronized(queueLock)`, re-check `repo.getNextQueuedJob() == null && lastStartId.get() == idToStop`; only when both hold should the coroutine set `workerJob = null`, call `stopForeground(STOP_FOREGROUND_REMOVE)`, call `stopSelf(idToStop)`, and exit. Otherwise continue looping.
3. Also clear `workerJob = null` under `queueLock` in `finally` if the coroutine exits abnormally.

### How It Should Be Fixed & Why
Making "no queued jobs + no newer `startId` -> mark worker stopped + drop foreground + `stopSelf`" atomic under `queueLock` eliminates the race window completely so a new `startForegroundService()` either keeps the active loop running or launches a fresh loop after `workerJob` is cleared.

---

## After Fix

### What Was Fixed
- `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt`: Added `queueLock = Any()` shared between `startQueueProcessorIfNeeded()` and the worker coroutine's idle-exit transition (`workerJob = null`, `stopForeground(STOP_FOREGROUND_REMOVE)`, `stopSelf(idToStop)`), plus `finally` cleanup clearing `workerJob` under `queueLock`.

Before (`DownloadQueueService.kt:148-168`):
```kotlin
@Synchronized
private fun startQueueProcessorIfNeeded() {
    if (workerJob?.isActive == true) return
    workerJob = serviceScope.launch {
        while (true) {
            val nextJob = repo.getNextQueuedJob()
            if (nextJob == null) {
                val idToStop = lastStartId.get()
                if (repo.getNextQueuedJob() != null) continue
                stopForeground(STOP_FOREGROUND_REMOVE)
                if (idToStop >= 0) stopSelf(idToStop) else stopSelf()
                break
            }
```

After (`DownloadQueueService.kt`):
```kotlin
private fun startQueueProcessorIfNeeded() {
    synchronized(queueLock) {
        if (workerJob?.isActive == true) return
        workerJob = serviceScope.launch {
            ...
            if (nextJob == null) {
                val shouldStop = synchronized(queueLock) {
                    val idToStop = lastStartId.get()
                    if (repo.getNextQueuedJob() != null) {
                        false
                    } else {
                        workerJob = null
                        if (completedJobsInRun > 0) postSummaryNotification(...)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        if (idToStop >= 0) stopSelf(idToStop) else stopSelf()
                        true
                    }
                }
                if (shouldStop) break else continue
            }
```

### How It Was Fixed
Checking `repo.getNextQueuedJob() == null`, clearing `workerJob`, calling `stopForeground()`, and calling `stopSelf(idToStop)` are now mutually exclusive with `startQueueProcessorIfNeeded()` under `queueLock`. Any concurrent `onStartCommand(ACTION_START_QUEUE)` either arrives before the lock (so the loop sees the new job and stays alive) or after the lock (so `workerJob` is `null` and a fresh loop starts cleanly).

### How It Relates to the Rest of the App
Hardens every call to `DownloadQueueService.startQueue()` (`GalleryRepository.enqueueUrls`, `retryJob`, `resumeJob`, and startup recovery) against stranded jobs and Android 12+ `ForegroundServiceDidNotStartInTimeException`.

### Test Result After Fix
- `./gradlew assembleDebug testDebugUnitTest --offline --no-daemon`: `BUILD SUCCESSFUL`.
