# Independent Inspector Audit Report — v1.0

## 1. Summary

- **Project:** GalleryDL for Android (`gallery-dl-android`)
- **Project Root:** `/home/vaguescorpio/Antigravity Projects/Claude Code MCP App Token Saving/gallery-dl-android`
- **Audit Date:** 2026-12-13
- **Scope:** Full line-by-line inspection of all 43 project-authored source, build, manifest, resource, documentation, and test files (6,187 lines), plus cross-boundary verification against the vendored `gallery_dl` 1.33.0-dev Python package.
- **Languages & Stack:** Kotlin (2.3.20), Jetpack Compose Material 3, Python 3.12 (via Chaquopy 17.2.0), Android Gradle Plugin 9.0.1 / Gradle 9.1.0, SQLite (`SQLiteOpenHelper`), Coil 3.1.0, Android API 26–36 (`arm64-v8a`, `x86_64`), installable APK.

**Verdict:** The application compiles cleanly and completes basic single-URL and Share Sheet downloads end-to-end, but an outsider line-by-line inspection reveals **3 Critical** and **8 High** defects that will bite real users in production. The most urgent risks are (1) plaintext site passwords and browser cookies exposed to Android cloud backups because the backup rules XML files are empty starter templates, (2) a Python worker thread deadlock when Android 15+ triggers `DownloadQueueService.onTimeout()` or destroys the service mid-download, (3) a `..` path-traversal hole in `MediaStoreExporter.sanitizePathSegment()`, (4) broken Lightbox swipe navigation caused by `detectTransformGestures` stealing drags from `HorizontalPager`, (5) a bitmask bug capping `failedCount` at 1 per job, and (6) Main-thread Python/SQLite calls racing with background IO updates on `_jobs`.

### Counts by Severity

| Severity | Count |
| --- | ---: |
| Critical | 3 |
| High | 8 |
| Medium | 9 |
| Low | 4 |
| **Total Defects** | **24** |
| Optimizations (Category J) | 4 |

### Counts by Category

| Category | Count | Finding IDs |
| --- | ---: | --- |
| A — Crashes & stability | 1 | F-009 (also F-007, F-014, F-021) |
| B — Logic errors | 4 | F-004, F-012, F-013 (also F-005, F-010, F-011) |
| C — Code conflicts | 0 | Covered in Cross-File Conflicts & F-016, F-024 |
| D — Code that goes nowhere | 1 | F-024 (see Dead Code Inventory) |
| E — Error handling | 3 | F-007, F-014, F-020 |
| F — Resources & memory | 1 | F-016 (also F-002, OPT-001) |
| G — Concurrency & threading | 4 | F-002, F-006, F-008, F-011, F-015 |
| H — Input, files & paths | 3 | F-003, F-010, F-023 |
| I — Security | 2 | F-001, F-018 (also F-003) |
| J — Performance & optimization | 4 | OPT-001 through OPT-004 |
| K — UI & user-facing behavior | 3 | F-005, F-017, F-022 (also F-015) |
| L — Build, config & dependencies | 1 | F-019 (also F-024) |
| M — Portability & platform | 0 | Covered in F-019 |
| N — Maintainability & documentation | 0 | Noted under Checked & Clean / F-024 |
| O — Language & framework specifics | 1 | F-021 |

---

## 2. Scope and Coverage

### Files Inspected vs. Skipped

- **Inspected (Read+Cross-checked):** 43 authored files (6,187 lines total).
- **Skipped (Generated / Vendored / Binary):**
  - `.git/`, `.gradle/`, `.kotlin/`, `build/`, `app/build/` — VCS and Gradle build outputs.
  - `app/src/main/python/gallery_dl/` (353 `.py` files + generated `__pycache__/*.pyc`) — upstream vendored `gallery-dl` 1.33.0-dev library (interface boundaries called by `android_bridge.py` were cross-checked).
  - `app/src/main/python/__pycache__/android_bridge.cpython-312.pyc` — generated Python bytecode.
  - `gradle/wrapper/gradle-wrapper.jar` and `app/src/main/res/mipmap-*/ic_launcher*.webp` — binary jar and launcher icon bitmaps.

### Coverage Ledger

| File | Lines | Status |
| --- | ---: | --- |
| `.gitignore` | 19 | Read+Cross-checked |
| `README.md` | 48 | Read+Cross-checked |
| `build.gradle.kts` | 7 | Read+Cross-checked |
| `gradle.properties` | 7 | Read+Cross-checked |
| `gradle/libs.versions.toml` | 46 | Read+Cross-checked |
| `gradle/wrapper/gradle-wrapper.properties` | 8 | Read+Cross-checked |
| `gradlew` | 172 | Read+Cross-checked |
| `gradlew.bat` | 84 | Read+Cross-checked |
| `local.properties` | 7 | Read+Cross-checked |
| `settings.gradle.kts` | 37 | Read+Cross-checked |
| `app/.gitignore` | 1 | Read+Cross-checked |
| `app/build.gradle.kts` | 117 | Read+Cross-checked |
| `app/src/main/AndroidManifest.xml` | 83 | Read+Cross-checked |
| `app/src/main/python/android_bridge.py` | 538 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/GalleryDlApplication.kt` | 71 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/MainActivity.kt` | 107 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/data/GalleryDlDatabase.kt` | 322 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt` | 352 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/data/SettingsStore.kt` | 61 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/engine/GalleryDlEngine.kt` | 158 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/model/Models.kt` | 127 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt` | 467 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/storage/MediaStoreExporter.kt` | 142 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/ui/GalleryDlApp.kt` | 134 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/ui/GalleryDlViewModel.kt` | 319 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/ui/screens/DownloadScreen.kt` | 472 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/ui/screens/GalleryScreen.kt` | 502 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/ui/screens/QueueScreen.kt` | 394 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/ui/screens/SettingsScreen.kt` | 621 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/ui/theme/Color.kt` | 275 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/ui/theme/Theme.kt` | 65 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/ui/theme/Type.kt` | 36 | Read+Cross-checked |
| `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt` | 74 | Read+Cross-checked |
| `app/src/main/res/drawable/ic_launcher_background.xml` | 170 | Read+Cross-checked |
| `app/src/main/res/drawable/ic_launcher_foreground.xml` | 30 | Read+Cross-checked |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` | 6 | Read+Cross-checked |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml` | 6 | Read+Cross-checked |
| `app/src/main/res/values/strings.xml` | 4 | Read+Cross-checked |
| `app/src/main/res/values/themes.xml` | 5 | Read+Cross-checked |
| `app/src/main/res/xml/backup_rules.xml` | 13 | Read+Cross-checked |
| `app/src/main/res/xml/data_extraction_rules.xml` | 19 | Read+Cross-checked |
| `app/src/main/res/xml/file_paths.xml` | 9 | Read+Cross-checked |
| `app/src/test/kotlin/com/gallerydl/android/FormattersTest.kt` | 59 | Read+Cross-checked |

---

## 3. Findings

### Critical

#### F-001 — Plaintext site passwords and session cookies are included in Android Auto Backup and device transfer
- **ID:** F-001
- **Severity:** Critical
- **Confidence:** Confirmed
- **Category:** I (Security)
- **Location:**
  - `app/src/main/AndroidManifest.xml:31-33`
  - `app/src/main/res/xml/backup_rules.xml:8-13`
  - `app/src/main/res/xml/data_extraction_rules.xml:6-19`
  - `app/src/main/kotlin/com/gallerydl/android/data/GalleryDlDatabase.kt:53-60, 214-221`
  - `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:306-307`
- **What is wrong:** `AndroidManifest.xml` enables `android:allowBackup="true"` and points to `backup_rules.xml` and `data_extraction_rules.xml`, both of which are still empty starter templates with commented-out examples. Meanwhile, `site_credentials.password` is stored in plaintext inside `gallery_dl_android.db`, and browser session cookies are stored in plaintext under `filesDir/cookies/`. Additionally, `filesDir/downloads/` is also backed up.
- **How it fails:** On any Android device with cloud backup enabled (default on Pixels and Samsung phones), Android backs up the unencrypted SQLite database (all site passwords) and all imported `cookies.txt` session tokens off-device. Worse, large files in `filesDir/downloads/` quickly exceed Android's 25 MB Auto Backup quota, breaking backup entirely.
- **Evidence:**
  ```xml
  <!-- backup_rules.xml -->
  <full-backup-content>
      <!-- ... commented out ... -->
  </full-backup-content>
  ```
  ```kotlin
  // GalleryDlDatabase.kt:218
  put("password", credential.password)
  ```
- **Recommended fix:** Explicitly exclude `database` (`gallery_dl_android.db`), `file` (`cookies/`, `downloads/`, `gallery_dl_archive.sqlite3`) from both `backup_rules.xml` and `data_extraction_rules.xml` (only backing up non-sensitive preferences, or set `android:allowBackup="false"`), and encrypt stored passwords at rest using Android Keystore (`AES/GCM/NoPadding`) before persisting to SQLite.
- **Fix risk:** Medium (adding Keystore encryption requires migrating or re-saving any existing plaintext rows cleanly).
- **Status:** Verified

---

#### F-002 — `onTimeout()` and `onDestroy()` leak the Python worker thread and permanently deadlock `_config_lock`
- **ID:** F-002
- **Severity:** Critical
- **Confidence:** Confirmed
- **Category:** G (Concurrency & threading) / F (Resources & memory)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt:85-93, 433-437`
  - `app/src/main/python/android_bridge.py:49-56, 437-476`
- **What is wrong:** `DownloadQueueService.onTimeout()` calls `repo.pauseJob(id)` and then stops the service (`stopSelf(startId)`). Inside Python, `run_download_job()` runs synchronously while holding `_config_lock`, and pausing blocks that worker thread indefinitely inside `while not self.pause_event.is_set(): self.pause_event.wait(0.25)`. Calling `serviceScope.cancel()` in `onDestroy()` cannot interrupt a synchronous Chaquopy JNI/Python call, and `onDestroy()` never calls `repo.engine.cancelJob(id)`.
- **How it fails:** When Android 15/16 triggers the `dataSync` timeout (or the OS destroys the service while a job is running/paused), the Python worker thread remains alive forever waiting on `pause_event` while holding `_config_lock`. Every subsequent download attempt in the app hangs permanently waiting to acquire `_config_lock` until the user force-stops the app.
- **Evidence:**
  ```kotlin
  // DownloadQueueService.kt:85-93
  override fun onTimeout(startId: Int, fgsType: Int) {
      currentJobId.get()?.let { id ->
          repo.pauseJob(id)
      }
      releaseWakeLock()
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf(startId)
  }
  ```
  ```python
  # android_bridge.py:437
  with _config_lock:
      ...
      exit_code = dl_job.run()
  ```
- **Recommended fix:** In `onTimeout()` and `onDestroy()`, call `repo.engine.cancelJob(id)` so Python immediately exits `run_download_job()` and releases `_config_lock`. For `onTimeout()`, mark the interrupted job as `PAUSED` or `QUEUED` (not permanently `CANCELLED`) after Python unwinds so the user can resume it cleanly in a fresh service session.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-003 — Path traversal in `MediaStoreExporter.sanitizePathSegment()` permits `..` directory escape
- **ID:** F-003
- **Severity:** Critical
- **Confidence:** Confirmed
- **Category:** H (Input, files & paths) / I (Security)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/storage/MediaStoreExporter.kt:52, 87, 138-140`
- **What is wrong:** `sanitizePathSegment` allows `.` in the character allowlist (`[^a-zA-Z0-9._-]`), so inputs like `".."` or `"."` are returned unchanged. The sanitized value is interpolated straight into `RELATIVE_PATH = "$baseDir/GalleryDL/$safeCategory"` (API 29+) and `File(Environment.getExternalStoragePublicDirectory(baseDir), "GalleryDL/$safeCategory")` (API 26–28).
- **How it fails:** If an extractor or user-configured category evaluates to `".."`, legacy export resolves to the parent directory (`Pictures/`, `Movies/`, or `Download/`) and MediaStore on API 29+ either rejects the insert with `IllegalArgumentException` (failing export silently) or resolves outside `GalleryDL/`.
- **Evidence:**
  ```kotlin
  fun sanitizePathSegment(raw: String): String {
      return raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "general" }
  }
  ```
- **Recommended fix:** Strip leading/trailing dots, collapse repeated dots or reject `.` and `..`, and cap segment length (e.g., `val cleaned = raw.replace(Regex("[^a-zA-Z0-9_-]"), "_").trim('_'); cleaned.ifBlank { "general" }`). Add unit tests for `".."`, `"."`, `"../foo"`.
- **Fix risk:** Low.
- **Status:** Verified

---

### High

#### F-004 — Bitmask logic bug caps `failedCount` at 1 per download job
- **ID:** F-004
- **Severity:** High
- **Confidence:** Confirmed
- **Category:** B (Logic errors)
- **Location:** `app/src/main/python/android_bridge.py:301-306`
- **What is wrong:** `_AndroidDownloadJob.handle_url()` checks `if (self.status & 4) and not (prev_status & 4): self._stats["failed"] += 1`. In `gallery-dl`, `self.status` is a cumulative bitmask (`self.status |= 4` on every download failure). Once the first file fails, bit 4 remains set for the entire rest of the job, so `not (prev_status & 4)` is always `False` for every subsequent failure.
- **How it fails:** If a 50-image gallery has 20 failed files, the UI always reports `Failed: 1`.
- **Evidence:**
  ```python
  def handle_url(self, url: str, kwdict: Dict[str, Any]) -> None:
      self._control.check()
      prev_status = self.status
      super().handle_url(url, kwdict)
      if (self.status & 4) and not (prev_status & 4):
          self._stats["failed"] += 1
  ```
- **Recommended fix:** Track the downloaded and skipped counts before calling `super().handle_url(url, kwdict)` (or register an `"error"` hook on `self.hooks` / clear and restore the `4` bit around `super().handle_url`) so every individual failed file increments `self._stats["failed"]` accurately.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-005 — `detectTransformGestures` steals single-finger horizontal drags from `HorizontalPager` in Lightbox
- **ID:** F-005
- **Severity:** High
- **Confidence:** Confirmed
- **Category:** K (UI & user-facing behavior) / B (Logic errors)
- **Location:** `app/src/main/kotlin/com/gallerydl/android/ui/screens/GalleryScreen.kt:295-331`
- **What is wrong:** Each page inside `HorizontalPager` attaches `.pointerInput(page) { detectTransformGestures { ... } }`. Compose's `detectTransformGestures` unconditionally consumes pointer drag changes even when `scale == 1f` and only one finger is touching the screen.
- **How it fails:** Users viewing a gallery in the full-screen Lightbox cannot swipe left or right to move to the previous/next photo.
- **Evidence:**
  ```kotlin
  HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
      ...
      Box(
          modifier = Modifier
              .fillMaxSize()
              .pointerInput(page) {
                  detectTransformGestures { _, pan, zoom, _ -> ... }
              }
  ```
- **Recommended fix:** Use `awaitEachGesture` + `awaitFirstDown` to only consume single-finger pan events when `scale > 1f` (and always allow two-finger pinch zoom), letting single-finger horizontal drags propagate to `HorizontalPager` when `scale == 1f`.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-006 — Non-atomic `_jobs` state mutations race across threads and block the Main (UI) thread on Python/SQLite
- **ID:** F-006
- **Severity:** High
- **Confidence:** Confirmed
- **Category:** G (Concurrency & threading)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:126, 137-155, 184-233`
  - `app/src/main/kotlin/com/gallerydl/android/ui/GalleryDlViewModel.kt:190-192, 227, 294-299`
- **What is wrong:**
  1. `updateJobInMemoryAndDb` reads `_jobs.value`, maps it, and assigns `_jobs.value = updatedList` without using `MutableStateFlow.update { ... }` or a lock. Concurrent updates from `DownloadQueueService` (`Dispatchers.IO`) and UI actions overwrite each other.
  2. `enqueueUrls()` overwrites `_jobs.value = db.getAllJobs()`, discarding in-memory live progress fields (`bytesDownloaded`, `bytesTotal`, `bytesPerSecond`) of any currently running job because SQLite does not persist those columns.
  3. `pauseJob()`, `resumeJob()`, and `cancelJob()` execute synchronously on the **Main thread** when invoked from `GalleryDlViewModel`, performing Chaquopy Python calls (which contend for the Python GIL) and synchronous SQLite `db.upsertJob()` disk writes on the UI thread. Similarly, `resolveDisplayName()`, `clearDuplicateArchive()`, and `archiveSizeBytes()` run `ContentResolver.query` and `File` I/O on the Main thread.
- **How it fails:** Tapping Pause/Cancel during an active download can freeze the UI (or trigger ANR if SQLite/GIL is contended), and an in-flight `onFileProgress` callback can overwrite `PAUSED`/`CANCELLED` back to `RUNNING`. Adding a new URL while another job is running resets the running job's progress bar and speed readout to zero until the next progress tick.
- **Evidence:**
  ```kotlin
  // GalleryRepository.kt:143-150
  val updatedList = _jobs.value.map { item -> ... }
  _jobs.value = updatedList
  ```
  ```kotlin
  // GalleryRepository.kt:184-196 (called directly from Compose onClick -> ViewModel.pauseJob)
  fun pauseJob(jobId: String) {
      engine.pauseJob(jobId)
      updateJobInMemoryAndDb(jobId, persist = true) { ... }
  }
  ```
- **Recommended fix:** Use `_jobs.update { ... }` (or a `Mutex`/synchronized lock) for all `_jobs` and `_media` mutations; merge newly enqueued jobs into `_jobs` instead of replacing the whole list from SQLite; dispatch `pauseJob`, `resumeJob`, `cancelJob`, `resolveDisplayName`, `clearDuplicateArchive`, and `archiveSizeBytes` onto `Dispatchers.IO`.
- **Fix risk:** Medium (keep state transitions deterministic when Pause/Cancel races with `executeSingleJob` completion).
- **Status:** Verified

---

#### F-007 — Null `openOutputStream()` publishes a corrupt 0-byte file to Android MediaStore
- **ID:** F-007
- **Severity:** High
- **Confidence:** Confirmed
- **Category:** E (Error handling) / A (Crashes & stability)
- **Location:** `app/src/main/kotlin/com/gallerydl/android/storage/MediaStoreExporter.kt:64-77`
- **What is wrong:** `resolver.openOutputStream(uri)?.use { ... }` uses a safe call (`?.`). If `openOutputStream` returns `null`, no bytes are copied, no exception is thrown, `IS_PENDING` is flipped to `0`, and `uri.toString()` is returned as a successful export.
- **How it fails:** Under transient storage/permission errors, a broken 0-byte image or video appears permanently in the user's Photos/Gallery app.
- **Evidence:**
  ```kotlin
  resolver.openOutputStream(uri)?.use { out ->
      FileInputStream(sourceFile).use { input ->
          input.copyTo(out)
      }
  }
  val doneValues = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
  resolver.update(uri, doneValues, null, null)
  ```
- **Recommended fix:** Replace `?.use` with `val out = resolver.openOutputStream(uri) ?: throw IOException("Unable to open output stream for $uri")` so the `catch` block deletes the pending MediaStore row.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-008 — Service shutdown race (`stopSelf()` without `startId`) and startup recovery gap strand queued jobs
- **ID:** F-008
- **Severity:** High
- **Confidence:** Confirmed
- **Category:** G (Concurrency & threading) / B (Logic errors)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt:46-79, 140-169`
  - `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:55-61`
- **What is wrong:**
  1. `DownloadQueueService.startQueueProcessorIfNeeded()` calls parameterless `stopSelf()` in `finally` after `getNextQueuedJob()` returns `null`. If a new `ACTION_START_QUEUE` arrives between `getNextQueuedJob() == null` and `stopSelf()`, the service kills itself immediately and drops the new job.
  2. On app startup, `GalleryRepository.init` runs `db.resetInterruptedJobsToQueued()` asynchronously on `Dispatchers.IO`, never starts `DownloadQueueService` for those recovered jobs, and can race with a cold-start Share Sheet `enqueueUrls()` call.
- **How it fails:** Rapidly enqueuing a second URL right as a first finishes can leave the new job stuck in `QUEUED` indefinitely. Jobs interrupted by a crash/kill are reset to `QUEUED` on relaunch but never resume until the user enqueues another URL.
- **Evidence:**
  ```kotlin
  // DownloadQueueService.kt:164-168
  } finally {
      releaseWakeLock()
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
  }
  ```
- **Recommended fix:** Track `lastStartId` in `onStartCommand`, re-check `repo.getNextQueuedJob()` before calling `stopSelf(lastStartId)`, and gate `GalleryRepository` startup initialization behind a `CompletableDeferred` (or synchronous light init) before `enqueueUrls` runs, optionally kicking off `DownloadQueueService` or exposing a "Resume Queue" button for recovered queued jobs.
- **Fix risk:** Medium.
- **Status:** Verified

---

#### F-009 — Lightbox `items[page]` delete crash and unguarded/silent `shareMediaItem` / `openMediaExternally`
- **ID:** F-009
- **Severity:** High
- **Confidence:** Confirmed
- **Category:** A (Crashes & stability) / E (Error handling)
- **Location:** `app/src/main/kotlin/com/gallerydl/android/ui/screens/GalleryScreen.kt:194-199, 299, 479-502`
- **What is wrong:**
  1. Inside `HorizontalPager`, line 299 indexes `items[page]` directly without bounds check. When the user deletes the last item in a multi-item gallery, `items` shrinks while the pager is settling on the old `page` index, risking `IndexOutOfBoundsException`.
  2. `shareMediaItem()` does not wrap `FileProvider.getUriForFile()` or `context.startActivity()` in `runCatching` (unlike `openMediaExternally()`).
  3. Both `shareMediaItem()` and `openMediaExternally()` check `if (!file.exists()) return` and silently do nothing instead of falling back to `item.publicUri` (which `GalleryRepository.reloadAll()` explicitly keeps alive!) or showing an error message.
- **How it fails:** Deleting the last photo in Lightbox can crash the app; tapping Share on a media item whose local cache file was removed silently does nothing, or crashes if `FileProvider` rejects the path.
- **Evidence:**
  ```kotlin
  // GalleryScreen.kt:299
  val item = items[page]
  // GalleryScreen.kt:480-489
  val file = File(item.filePath)
  if (!file.exists()) return
  val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
  ...
  context.startActivity(Intent.createChooser(intent, "Share ${item.fileName}"))
  ```
- **Recommended fix:** Use `val item = items.getOrNull(page) ?: return@HorizontalPager`; resolve URI from `FileProvider` when `file.exists()` else `Uri.parse(item.publicUri)` when non-blank; wrap both `shareMediaItem` and `openMediaExternally` in `runCatching` and surface a Snackbar on failure.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-010 — URL extractor regex truncates valid parentheses `)` and drops bulleted URL lines starting with `-`
- **ID:** F-010
- **Severity:** High
- **Confidence:** Confirmed
- **Category:** H (Input, files & paths) / B (Logic errors)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt:9, 15`
  - `app/src/main/python/android_bridge.py:368, 377`
- **What is wrong:** `URL_REGEX = Regex("""https?://[^\s<>'"\])]+""")` stops at `)` so any URL containing balanced parentheses (extremely common on Wikipedia, Wikimedia Commons, Danbooru tags, etc., e.g. `https://en.wikipedia.org/wiki/Cat_(disambiguation)` or `File:Foo_(2024).jpg`) is truncated mid-URL. Additionally, `line.startsWith("-")` skips lines like `- https://imgur.com/a/xyz` when users paste markdown or bulleted lists.
- **How it fails:** Valid URLs with parentheses fail to match extractors or 404 when downloaded; bulleted URL lists are silently ignored.
- **Evidence:**
  ```kotlin
  private val URL_REGEX = Regex("""https?://[^\s<>'"\])]+""", RegexOption.IGNORE_CASE)
  if (line.isEmpty() || line.startsWith("#") || line.startsWith("-")) return@forEach
  ```
- **Recommended fix:** Match non-whitespace URL characters including `)`, then trim unbalanced trailing `)` / `]` / punctuation only when the closing bracket has no matching opener in the URL. For `-` lines, only skip CLI flag lines (e.g. `line.startsWith("--")` or `Regex("^-[a-zA-Z]\\b")`) when no `http://`/`https://` URL is present on the line. Add unit tests covering Wikipedia parenthesized URLs and bullet lists.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-011 — `probe_url()` reads global `gallery_dl.config._config` concurrently without holding `_config_lock`
- **ID:** F-011
- **Severity:** High
- **Confidence:** Confirmed
- **Category:** G (Concurrency & threading)
- **Location:** `app/src/main/python/android_bridge.py:124-131, 336-344`
- **What is wrong:** `probe_url()` attempts a non-blocking `_config_lock.acquire(blocking=False)`. When a download job is active, `acquired` is `False` and `probe_url()` calls `extractor.find(cleaned)` without holding `_config_lock`, even if `run_download_job()` is inside `_apply_configuration()` mutating `config._config` (`config.clear()` / `util.combine_dict()`).
- **How it fails:** Typing a URL while a download job is initializing can hit `RuntimeError: dictionary changed size during iteration` or read a half-cleared `config._config`.
- **Evidence:**
  ```python
  acquired = _config_lock.acquire(blocking=False)
  try:
      if acquired:
          _apply_configuration(...)
      extr = extractor.find(cleaned)
  ```
- **Recommended fix:** Protect only `_apply_configuration()` with a short `_config_init_lock` (released before `dl_job.run()` executes network I/O, or serialize config initialization briefly), so `probe_url()` never reads `config._config` mid-mutation while still staying non-blocking during active downloads.
- **Fix risk:** Low.
- **Status:** Verified

---

### Medium

#### F-012 — Child extractors overwrite parent job's category permanently
- **ID:** F-012
- **Severity:** Medium
- **Confidence:** Confirmed
- **Category:** B (Logic errors)
- **Location:** `app/src/main/python/android_bridge.py:295-299`
- **What is wrong:** `_AndroidDownloadJob.handle_directory()` mutates the shared `self._stats["category"] = self.extractor.category` without restoring it after a child job finishes.
- **How it fails:** Downloading a Reddit post that links to an Imgur image or Redgifs clip overwrites the Reddit job's category to `imgur` for the rest of the job and its final status card.
- **Recommended fix:** Save and restore `self._stats["category"]` around child job dispatch (or pass `self.extractor.category` directly to `onFileSuccess` rather than mutating shared `stats["category"]` from child jobs).
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-013 — `password.strip()` silently corrupts passwords with leading or trailing spaces
- **ID:** F-013
- **Severity:** Medium
- **Confidence:** Confirmed
- **Category:** B (Logic errors) / H (Input, files & paths)
- **Location:** `app/src/main/python/android_bridge.py:161`
- **What is wrong:** `password = (entry.get("password") or "").strip()` strips leading and trailing whitespace from passwords (whereas Kotlin's `GalleryDlDatabase.kt:218` and `GalleryRepository.kt:288` intentionally preserve password whitespace).
- **How it fails:** Any site password or API token containing a leading/trailing space silently fails authentication.
- **Recommended fix:** Remove `.strip()` on `password` (`password = entry.get("password") or ""`).
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-014 — Uncaught `IOException` / `SecurityException` during cookie import crashes the app
- **ID:** F-014
- **Severity:** Medium
- **Confidence:** Confirmed
- **Category:** E (Error handling) / A (Crashes & stability)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/ui/GalleryDlViewModel.kt:225-246`
  - `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:302-328`
- **What is wrong:** `importCookieFile()` and `importPastedCookies()` launch in `viewModelScope` without `runCatching` around `contentResolver.openInputStream(uri)` or `destFile.writeText(rawText)`.
- **How it fails:** Selecting a revoked/cloud document URI that throws `SecurityException`/`IOException`, or importing cookies when disk is full, throws an uncaught coroutine exception that crashes the app.
- **Recommended fix:** Wrap `importCookieFromUri` and `importCookieText` calls in `runCatching`, handle failures gracefully, and emit a clear Snackbar error message.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-015 — Double-tap enqueues duplicate jobs, cold-start Share Sheet drops Snackbar messages, and multi-URL share leaves `_batchInput` populated
- **ID:** F-015
- **Severity:** Medium
- **Confidence:** Confirmed
- **Category:** G (Concurrency & threading) / K (UI & user-facing behavior)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/ui/GalleryDlViewModel.kt:97-125, 160-182, 309-311`
  - `app/src/main/kotlin/com/gallerydl/android/MainActivity.kt:35-41`
- **What is wrong:**
  1. `enqueueSingleUrl()` and `enqueueBatchInput()` keep their buttons enabled while `repository.enqueueUrls()` suspends (which probes every URL in Python and can take seconds for large batches). Tapping twice queues duplicate jobs.
  2. In `MainActivity.onCreate()`, `handleIncomingIntent(intent)` executes *before* `setContent` attaches the `LaunchedEffect` collector on `_messages` (`MutableSharedFlow(replay = 0)`). Any message emitted on cold-start Share Sheet intake is dropped.
  3. `enqueuePendingSharedUrls()` clears `_urlInput` but forgets to clear `_batchInput` when multiple URLs were shared (which line 165 populated).
- **How it fails:** Users accidentally double-queue batch lists, see no feedback when sharing invalid text on cold launch, and still see already-queued URLs sitting in the Batch box after tapping "Download Now".
- **Recommended fix:** Add an `isEnqueuing: StateFlow<Boolean>` guard; use `Channel<String>(Channel.BUFFERED)` exposed via `receiveAsFlow()` so messages emitted before composition are buffered and delivered once the UI mounts; clear `_batchInput` when multi-URL shared items are enqueued.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-016 — Orphaned staging files on job deletion, duplicate SQLite media rows on re-download, and stale counters on retry
- **ID:** F-016
- **Severity:** Medium
- **Confidence:** Confirmed
- **Category:** F (Resources & memory) / B (Logic errors)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:179-180, 235-268`
  - `app/src/main/kotlin/com/gallerydl/android/data/GalleryDlDatabase.kt:37-48, 165-179`
  - `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt:299-313`
- **What is wrong:**
  1. `deleteJob()` and `clearFinishedJobs()` delete rows from `download_jobs` but never clean up partial/orphan staging files in `filesDir/downloads/<jobId>` (for failed/cancelled jobs with no media entries).
  2. `downloaded_media` uses a random `UUID` primary key with no `UNIQUE(file_path)` constraint. Re-downloading the same file inserts duplicate SQLite rows; `GalleryRepository` deduplicates only in memory (`line 180`), so all duplicate tiles reappear on app restart.
  3. `retryJob()` does not reset `downloadedCount`, `skippedCount`, `failedCount`, or `currentFile`, and `DownloadQueueService.kt:303-304` uses `maxOf(it.downloadedCount, result.downloaded)`, preserving stale counts from an earlier attempt.
- **How it fails:** Internal app storage grows silently with orphaned `.part` files; retried galleries show stale counts and duplicate thumbnails after restart.
- **Recommended fix:** Reset counters/currentFile in `retryJob()`; delete `filesDir/downloads/<jobId>` when deleting a job that has no remaining `downloaded_media` references (or clean `.part` files); deduplicate `downloaded_media` by `file_path` in SQLite (delete existing row with same `file_path` before insert, or `UNIQUE` index in schema v2).
- **Fix risk:** Medium (keep staging files that are still referenced by `downloaded_media` intact when clearing finished jobs!).
- **Status:** Verified

---

#### F-017 — Misleading unsupported-URL UI claim, stale Battery Optimization status, and stale Gallery category filter
- **ID:** F-017
- **Severity:** Medium
- **Confidence:** Confirmed
- **Category:** K (UI & user-facing behavior)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/ui/screens/DownloadScreen.kt:260`
  - `app/src/main/kotlin/com/gallerydl/android/ui/screens/SettingsScreen.kt:85, 413-416`
  - `app/src/main/kotlin/com/gallerydl/android/ui/screens/GalleryScreen.kt:84-90`
- **What is wrong:**
  1. `DownloadScreen.kt:260` displays `"No dedicated extractor matched (will still attempt direct if queued)"`, but `android_bridge.py:450-460` immediately fails any URL where `extractor.find()` returns `None` (direct links already match `gallery-dl`'s `directlink` extractor and report `supported = true`).
  2. `SettingsScreen.kt:413` caches `isBatteryUnrestricted` via `remember(context)`, so returning from Android's Battery Optimization settings never refreshes the status.
  3. `GalleryScreen.kt:84` keeps `selectedCategory` pinned to a category even after its last item is deleted and the chip disappears, leaving the user stuck on an empty screen.
- **How it fails:** Users get contradictory guidance on unsupported URLs, think battery whitelist didn't take effect, and see "No matching files" after deleting the last photo in a filtered category.
- **Recommended fix:** Update the probe warning text to `"No supported gallery-dl extractor matched this URL"`; refresh `isBatteryUnrestricted` (and `archiveSize`) on `Lifecycle.Event.ON_RESUME`; reset `selectedCategory = "All"` via `LaunchedEffect(categories)` if `selectedCategory !in categories`.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-018 — Global `android:usesCleartextTraffic="true"` permits unencrypted HTTP app-wide
- **ID:** F-018
- **Severity:** Medium
- **Confidence:** Confirmed
- **Category:** I (Security)
- **Location:** `app/src/main/AndroidManifest.xml:40`
- **What is wrong:** Cleartext HTTP traffic is permitted globally for the entire application, even though nearly all supported gallery sites use HTTPS and users store credentials and session cookies in the app.
- **How it fails:** Any accidental `http://` link or downgrade exposes cookies/credentials or media traffic in plaintext on public Wi-Fi, and triggers Play Store / security scanner warnings.
- **Recommended fix:** Set `android:usesCleartextTraffic="false"` (or use a `network_security_config.xml` that disables cleartext by default and only permits explicit user opt-in if legacy HTTP sites are required). Note: confirm whether user relies on legacy HTTP-only imageboards before restricting.
- **Fix risk:** Low (behavior change for rare HTTP-only sites — hold for user decision if needed).
- **Status:** Ignored (user confirmed app should support both HTTP-only and HTTPS-only sites)

---

#### F-019 — Hardcoded Linux `buildPython` path, unpinned `requests` dependency, and missing `proguard-rules.pro`
- **ID:** F-019
- **Severity:** Medium
- **Confidence:** Confirmed
- **Category:** L (Build, config & dependencies) / M (Portability & platform)
- **Location:** `app/build.gradle.kts:31-35, 73, 75`
- **What is wrong:**
  1. `buildPython("/usr/bin/python3.12")` hardcodes a Linux-specific path; building on macOS, Windows, or Linux with pyenv/conda fails immediately.
  2. `install("requests")` is unpinned, making builds non-reproducible across machines/dates.
  3. `proguardFiles(..., "proguard-rules.pro")` references `app/proguard-rules.pro`, which does not exist in the repository (also Chaquopy + Kotlin callbacks like `DownloadProgressListener` require `-keep` rules if release minification is ever turned on).
- **How it fails:** Cloning the public GitHub repo on macOS/Windows fails Gradle sync/build; enabling `isMinifyEnabled = true` fails immediately on missing `proguard-rules.pro` and would strip `DownloadProgressListener` callbacks called from Python.
- **Recommended fix:** Resolve `buildPython` from `System.getenv("CHAQUOPY_BUILD_PYTHON") ?: providers.gradleProperty("chaquopy.buildPython").orNull` with sensible fallback (`python3.12` / `python3`); pin `requests==2.32.3` (or `requests==2.34.2` matching cached wheel); add `app/proguard-rules.pro` with `-keep interface com.gallerydl.android.engine.DownloadProgressListener { *; }`.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-020 — Silent error swallowing in MediaStore export, `startQueue()`, log persistence, and archive cleanup
- **ID:** F-020
- **Severity:** Medium
- **Confidence:** Confirmed
- **Category:** E (Error handling) / B (Logic errors)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/storage/MediaStoreExporter.kt:33-39`
  - `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt:456-464`
  - `app/src/main/kotlin/com/gallerydl/android/data/GalleryDlDatabase.kt:95, 110-111`
  - `app/src/main/kotlin/com/gallerydl/android/data/SettingsStore.kt:45-47`
- **What is wrong:**
  1. `MediaStoreExporter.exportToPublicStorage()` swallows all exceptions with `runCatching { ... }.getOrDefault("")` without even logging a warning.
  2. `DownloadQueueService.startQueue()` catches `ForegroundServiceStartNotAllowedException` and only logs it, leaving the job silently stuck in `QUEUED` with zero UI notice.
  3. `GalleryDlDatabase` joins logs with `"\n"` and splits on `"\n"`, fragmenting multi-line Python tracebacks into extra rows and blowing past the 200-entry history cap on reload.
  4. `SettingsStore.clearArchive()` deletes `gallery_dl_archive.sqlite3` but leaves behind SQLite `-journal`/`-wal`/`-shm` sidecar files if present.
- **How it fails:** Export failures on Android 8–9 (denied storage permission) or full disks vanish silently; multi-line errors truncate earlier logs on restart; leftover WAL files can corrupt or resurrect cleared archives.
- **Recommended fix:** Log export failures (and surface a job log entry `[warn] Public gallery export failed`); propagate/surface a warning if `startQueue` fails; serialize `logs` as a JSON string array in SQLite (with fallback to `split("\n")` for legacy rows); delete `-journal`, `-wal`, `-shm` alongside `archiveFile`.
- **Fix risk:** Low.
- **Status:** Verified

---

### Low

#### F-021 — Force-unwrap `!!` operators and unchecked `as JsonObject` casts
- **ID:** F-021
- **Severity:** Low
- **Confidence:** Confirmed
- **Category:** O (Language & framework specifics) / A (Crashes & stability)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/ui/screens/DownloadScreen.kt:240`
  - `app/src/main/kotlin/com/gallerydl/android/ui/screens/SettingsScreen.kt:291`
  - `app/src/main/kotlin/com/gallerydl/android/engine/GalleryDlEngine.kt:42, 65, 82, 117`
- **What is wrong:** Explicit `!!` on `probeResult!!` and `configValidation!!`, plus unchecked `as JsonObject` casts on parsed Python bridge JSON responses (which throw `ClassCastException` if a malformed/unexpected JSON primitive is ever returned).
- **How it fails:** Fragile Kotlin idioms; `as JsonObject` crashes with `ClassCastException` instead of a handled parse error on unexpected bridge payloads.
- **Recommended fix:** Capture into local `val` (`val result = probeResult; if (result != null)`) and use `.jsonObject` safely inside `runCatching` or explicit `as? JsonObject ?: error(...)`.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-022 — Settings UI polish & minor service/layout defects
- **ID:** F-022
- **Severity:** Low
- **Confidence:** Confirmed
- **Category:** K (UI & user-facing behavior) / B (Logic errors)
- **Location:**
  - `app/src/main/kotlin/com/gallerydl/android/ui/screens/SettingsScreen.kt:81-82, 87-91, 246, 387-409`
  - `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt:48-50, 74`
  - `app/src/main/kotlin/com/gallerydl/android/ui/screens/QueueScreen.kt:199-239`
- **What is wrong:**
  1. `SettingsScreen` writes `SharedPreferences` on every single keystroke in `rateLimitDraft` and `userAgentDraft`, and does not sync drafts if `settings` updates externally.
  2. `SettingsScreen.kt:246` masks passwords with `"•".repeat(cred.password.length.coerceIn(4, 12))`, leaking approximate password length and showing 4 dots even when password is empty.
  3. `SettingsScreen` silently discards unsaved edits in `rawConfigDraft` when switching tabs (because `rawConfigDraft` is local `remember` state).
  4. `DownloadQueueService.onStartCommand()` calls `ensureForeground()` twice in a row on `ACTION_START_QUEUE` (line 49 and line 74).
  5. `QueueScreen` `JobCard` header row lacks `Modifier.weight(1f)` / `TextOverflow.Ellipsis` on the category chip, risking timestamp clipping on narrow screens or large font scales.
- **Recommended fix:** Use a fixed mask (`"••••••••"` or `"(no password)"` if empty); move `rawConfigDraft` dirty tracking or hoist draft to ViewModel; debounce/save on focus loss or Save button; remove duplicate `ensureForeground()` call; add `Modifier.weight(1f)` + `maxLines = 1, overflow = TextOverflow.Ellipsis` to `JobCard` header.
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-023 — `os.makedirs(os.path.dirname(archive_path))` crashes on bare filename + non-atomic `SettingsStore.update()`
- **ID:** F-023
- **Severity:** Low
- **Confidence:** Confirmed
- **Category:** H (Input, files & paths) / G (Concurrency & threading)
- **Location:**
  - `app/src/main/python/android_bridge.py:138-139`
  - `app/src/main/kotlin/com/gallerydl/android/data/SettingsStore.kt:31-43`
- **What is wrong:** If `archive_path` ever lacks a directory component, `os.path.dirname(archive_path)` returns `""` and `os.makedirs("", exist_ok=True)` raises `FileNotFoundError`. In `SettingsStore.update()`, reading `_settings.value` and writing back without synchronization can drop concurrent setting changes.
- **Recommended fix:** Guard with `parent = os.path.dirname(archive_path); if parent: os.makedirs(parent, exist_ok=True)`. Synchronize `SettingsStore.update()` (`@Synchronized` or `_settings.updateAndGet { ... }`).
- **Fix risk:** Low.
- **Status:** Verified

---

#### F-024 — Dead code, half-wired `retries` setting, unused Gradle plugins/dependencies, and template boilerplate
- **ID:** F-024
- **Severity:** Low
- **Confidence:** Confirmed
- **Category:** D (Code that goes nowhere) / L (Build, config & dependencies)
- **Location:** See **Section 5 (Dead Code Inventory)** below for every exact file and line.
- **What is wrong:** Multiple dead functions (`parseBatchText` / `parse_batch_text`), unused data fields (`JobExecutionResult.files`), half-wired `AppSettings.retries` (persisted and plumbed to Python but never editable in the UI), unused `kotlin-serialization` plugin & `@Serializable` annotation, unused `buildConfig = true`, 5 unused `androidTest` dependencies (which also broke offline `lintDebug`!), deprecated `LocalClipboardManager`, and 250 lines of commented-out template palette code in `Color.kt` and `Type.kt`.
- **Recommended fix:** Remove proven dead code/plugins/unused deps (or wire up `retries` in Settings UI if desired) and clean template boilerplate.
- **Fix risk:** Low.
- **Status:** Verified

---

## 4. Optimization Opportunities (Category J)

| ID | Location | Opportunity | Expected Benefit | Change Risk |
| --- | --- | --- | --- | --- |
| **OPT-001** | `android_bridge.py:231, 431`, `GalleryDlEngine.kt:120`, `Models.kt:101` | Stop appending every downloaded path into `stats["files"]` and serializing/parsing it in JSON at job end (never read anywhere). | Eliminates unbounded memory growth and multi-MB JSON serialization on large galleries. | Low |
| **OPT-002** | `Formatters.kt:70-73` | Replace per-call `SimpleDateFormat` allocation with a cached `DateTimeFormatter` (`java.time`, available natively on `minSdk = 26`). | Removes repeated allocations during `LazyColumn` recompositions and fixes thread-safety of date formatting. | Low |
| **OPT-003** | `GalleryScreen.kt:209-212`, `SettingsScreen.kt:85` | Avoid calling `File.exists()` / `File.length()` synchronously on the Main/Composition thread inside `LazyVerticalGrid` items and Settings composition. | Smoother gallery scrolling on slower flash storage and eliminates StrictMode disk-read violations. | Low |
| **OPT-004** | `build.gradle.kts:5`, `app/build.gradle.kts:6, 46, 105, 112-116` | Remove unused `kotlin-serialization` plugin, `buildConfig = true`, and unused `androidTest` deps (until instrumented tests exist). | Faster Kotlin compilation and unblocks `./gradlew lintDebug --offline`. | Low |

---

## 5. Dead Code Inventory

Every item below was proven unused by full-project `grep` across `app/src/` and Gradle scripts:

1. **`GalleryDlEngine.parseBatchText()`** (`GalleryDlEngine.kt:75-78`) and **`android_bridge.parse_batch_text()`** + **`_URL_PATTERN`** (`android_bridge.py:368-389`): Zero callers anywhere; Kotlin uses `Formatters.extractUrlsFromText()` instead.
2. **`JobExecutionResult.files`** (`Models.kt:101`, `GalleryDlEngine.kt:120, 128`) and **`stats["files"]`** (`android_bridge.py:231, 431, 486, 497, 507, 518, 534`): Populated, serialized, and parsed, but `.files` is never read anywhere in Kotlin.
3. **`@Serializable` on `SiteCredential`** (`Models.kt:3, 56`) and **`kotlin-serialization` plugin** (`build.gradle.kts:5`, `app/build.gradle.kts:6`): `GalleryDlEngine` uses only manual `buildJsonObject` / `parseToJsonElement` DOM APIs; zero generated serializers are referenced.
4. **`buildConfig = true`** (`app/build.gradle.kts:46`): Zero references to `BuildConfig` anywhere in `app/src/`.
5. **`AppSettings.retries`** (`Models.kt:109`, `SettingsStore.kt:25, 38, 57`, `DownloadQueueService.kt:288`, `android_bridge.py:120, 145-147`): Half-wired setting — stored and passed to Python, never exposed in any UI control (always stays `4`).
6. **Unused `androidTest` dependencies** (`app/build.gradle.kts:105, 112-116`, `gradle/libs.versions.toml:7-10, 26, 28, 35-38`): `app/src/androidTest/` contains 0 files.
7. **Commented-out template boilerplate:** `Color.kt:38-273` (235 lines) and `Type.kt:20-35` (15 lines).

---

## 6. Cross-File Conflicts

1. **Password trimming mismatch:** `GalleryDlDatabase.kt:218` and `GalleryRepository.kt:288` intentionally preserve password whitespace, whereas `android_bridge.py:161` calls `.strip()`, silently altering saved passwords at runtime (see **F-013**).
2. **Unsupported URL behavior vs. UI copy:** `DownloadScreen.kt:260` tells the user unsupported URLs `"will still attempt direct if queued"`, whereas `android_bridge.py:451-460` immediately fails with `"No gallery-dl extractor found"` (see **F-017**).
3. **`retries` config conflict:** `AppSettings.DEFAULT_CONFIG_JSON` (`Models.kt:122`) sets `"downloader": { "retries": 4 }`, while `android_bridge.py:145-147` applies `settings.retries` only to `("extractor", "retries")` and never touches `("downloader", "retries")`.
4. **Media existence contract mismatch:** `GalleryRepository.reloadAll()` (`line 65`) keeps items alive when `filePath` is gone as long as `publicUri` is non-blank, and `MediaThumbnailTile` (`GalleryScreen.kt:211`) falls back to `item.publicUri`, but `shareMediaItem()` and `openMediaExternally()` (`GalleryScreen.kt:481, 494`) bail out if `filePath` does not exist (see **F-009**).

---

## 7. Checked and Clean

- **SQL injection safety:** Every query in `GalleryDlDatabase.kt` uses parameterized `?` bindings or `ContentValues`; no user input is concatenated into SQL strings.
- **Chaquopy native ABI & 16 KB alignment:** All 40 bundled `.so` binaries (`arm64-v8a` and `x86_64`) are 16 KB ELF-aligned (verified on the built debug APK).
- **Android 15/16 foreground service declaration:** `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` permissions and `android:foregroundServiceType="dataSync"` are properly paired in `AndroidManifest.xml`.
- **FileProvider configuration:** `file_paths.xml` scopes sharing strictly to `downloads/` and `cache/`, and `FileProvider` is `exported="false"` with `grantUriPermissions="true"`.
- **Stream/cursor resource closing:** All SQLite cursors, `FileInputStream`, `FileOutputStream`, and `BufferedReader` usages in Kotlin use `.use { ... }` blocks properly.
- **Integer overflow in progress bar:** `((job.bytesDownloaded * 100L) / job.bytesTotal)` uses `Long` arithmetic and guards `job.bytesTotal > 0L`.
- **Notification PendingIntent flags:** All `PendingIntent` instances use `FLAG_IMMUTABLE` (Android 12+ compliant).

---

## 8. Not Verified

- **Android Lint (`./gradlew lintDebug --offline`):** Could not complete offline because unused `androidTestImplementation` artifacts (`androidx.compose.ui:ui-test-junit4:1.10.6`, `androidx.test:core:1.7.0`, `espresso-core:3.7.0`, etc.) were not in the local Gradle cache and Step 3 prohibits network downloads.
- **Release build with R8 minification (`isMinifyEnabled = true`):** Not run (and currently blocked by missing `app/proguard-rules.pro` — see **F-019**).
- **Physical Pixel / Samsung / Android 8–9 hardware:** Emulator testing ran on Android 36 (`x86_64`); legacy API 26–28 `exportLegacy()` and physical OEM battery/One UI behaviors were verified by static code inspection only.
- **Instrumented UI tests (`androidTest`):** None exist yet in the repository.
- **Upstream vendored `gallery_dl` internals:** 353 upstream files were excluded from line-by-line inspection as third-party vendored code.

---

## 9. Fix Log

All 24 original target files were backed up to `audit/backup/` prior to any modification. No git commits were created.

| ID | File(s) | What Changed | How Verified | Final Status |
| --- | --- | --- | --- | --- |
| **F-001** | `backup_rules.xml`, `data_extraction_rules.xml`, `CredentialCrypto.kt`, `GalleryDlDatabase.kt` | Excluded `database`, `cookies/`, `downloads/`, and archive DB from cloud backup & device transfer; added Android Keystore AES-256-GCM encryption for stored credentials with legacy plaintext fallback. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-002** | `DownloadQueueService.kt` | Changed `onTimeout()` and `onDestroy()` to cancel active Python job immediately so `_config_lock` is released; added `timedOutBySystem` flag to re-queue timed-out jobs cleanly instead of deadlocking. | `./gradlew assembleDebug testDebugUnitTest --offline` + diff re-inspection | Verified |
| **F-003** | `MediaStoreExporter.kt`, `FormattersTest.kt` | Stripped `.` and unsafe path characters in `sanitizePathSegment()` and capped length to 64 chars; added traversal unit tests (`..`, `.`, `../etc/passwd`). | `FormattersTest.sanitizePathSegment_stripsUnsafeCharsAndTraversal` | Verified |
| **F-004** | `android_bridge.py` | Temporarily cleared & restored bit `4` around `super().handle_url()` so every individual failed file increments `failedCount`. | Python regression test asserting 3 consecutive failures yield `failed == 3` | Verified |
| **F-005** | `GalleryScreen.kt` | Replaced `detectTransformGestures` with `awaitEachGesture` that only consumes single-finger pan when `scale > 1f`, restoring smooth `HorizontalPager` swiping at `1x`. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-006** | `GalleryRepository.kt`, `GalleryDlViewModel.kt`, `DownloadQueueService.kt` | Switched `_jobs`/`_media` to atomic `MutableStateFlow.update`, merged newly enqueued jobs without wiping live progress, and moved `pauseJob`/`resumeJob`/`cancelJob`, `resolveDisplayName`, `clearDuplicateArchive`, and `archiveSizeBytes` off the Main thread. (Step 7 re-inspection added `onUpdated` callback so notification buttons refresh after async pause/resume.) | `./gradlew assembleDebug testDebugUnitTest --offline` + Step 7 re-inspection | Verified |
| **F-007** | `MediaStoreExporter.kt` | Replaced `openOutputStream(uri)?.use` with explicit `IOException` when `null`, ensuring the `catch` block deletes the pending MediaStore row. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-008** | `DownloadQueueService.kt`, `GalleryRepository.kt` | Tracked `lastStartId` and double-checked queue inside `@Synchronized` worker loop before `stopSelf(lastStartId)`; gated `enqueueUrls()` on `initialized` `CompletableDeferred` and resumed recovered queued jobs on startup. (Step 7 re-inspection moved `stopSelf` inside the worker loop to close a drain race.) | `./gradlew assembleDebug testDebugUnitTest --offline` + Step 7 re-inspection | Verified |
| **F-009** | `GalleryScreen.kt` | Switched `items[page]` to `items.getOrNull(page) ?: return@HorizontalPager`; added `resolveShareableUri()` fallback to `publicUri`, wrapped both Share and Open External in `runCatching`, and surfaced errors via Snackbar. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-010** | `Formatters.kt`, `FormattersTest.kt` | Updated URL extraction to preserve balanced parentheses (e.g. Wikipedia/Wikimedia URLs) and allow markdown bullet lines (`- https://...`) while skipping CLI flags. | `FormattersTest.extractUrlsFromText_handlesCommentsDuplicatesParenthesesAndBullets` | Verified |
| **F-011** | `android_bridge.py` | Split `_config_mutation_lock` from `_job_run_lock` so `probe_url()` never reads `config._config` mid-mutation while staying non-blocking during active downloads. | Python regression test (`probe_url` verified) | Verified |
| **F-012** | `android_bridge.py` | Tracked `current_category` separately with save/restore around child `handle_queue()` so nested extractors do not overwrite the parent job category. | Python regression test + `py_compile` | Verified |
| **F-013** | `android_bridge.py` | Removed `.strip()` on `password` in `_apply_configuration()`. | Python regression test asserting leading/trailing spaces preserved | Verified |
| **F-014** | `GalleryDlViewModel.kt` | Wrapped `importCookieFile()` and `importPastedCookies()` in `runCatching` and surfaced errors via Snackbar. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-015** | `GalleryDlViewModel.kt`, `DownloadScreen.kt` | Added `isEnqueuing` double-tap guard, replaced `_messages` `MutableSharedFlow` with buffered `Channel`, and cleared `_batchInput` after enqueuing multi-URL shares. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-016** | `GalleryRepository.kt`, `GalleryDlDatabase.kt` | Reset counters/currentFile on `retryJob()`, deduplicated `downloaded_media` by `file_path` in SQLite transaction, and cleaned up orphaned `filesDir/downloads/<jobId>` folders when deleting jobs with no saved media. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-017** | `DownloadScreen.kt`, `SettingsScreen.kt`, `GalleryScreen.kt` | Corrected unsupported-URL message, refreshed `isBatteryUnrestricted` & `archiveSize` on `Lifecycle.Event.ON_RESUME`, and reset `selectedCategory` to `"All"` when a filtered category becomes empty. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-018** | `AndroidManifest.xml` | Kept `usesCleartextTraffic="true"` per user decision to support both HTTP-only and HTTPS-only sites. | User confirmed | Ignored |
| **F-019** | `app/build.gradle.kts`, `app/proguard-rules.pro` | Replaced hardcoded `/usr/bin/python3.12` with `CHAQUOPY_BUILD_PYTHON` / Gradle property fallback to `python3.12`, pinned `requests==2.34.2`, and created `app/proguard-rules.pro` keeping `DownloadProgressListener` and Chaquopy bridge classes. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-020** | `MediaStoreExporter.kt`, `DownloadQueueService.kt`, `GalleryDlDatabase.kt`, `SettingsStore.kt` | Logged MediaStore export failures, returned `Boolean` from `startQueue()` with warning log on OEM block, encoded job logs as JSON arrays (with legacy newline fallback), and cleaned `-journal`/`-wal`/`-shm` archive sidecars. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-021** | `DownloadScreen.kt`, `SettingsScreen.kt`, `GalleryDlEngine.kt` | Removed `!!` force-unwraps and replaced unchecked `as JsonObject` casts with safe `parseJsonObject()`. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-022** | `SettingsScreen.kt`, `DownloadQueueService.kt`, `QueueScreen.kt` | Replaced per-keystroke SharedPreferences writes with explicit Save Network Settings action, used fixed password mask, removed duplicate `ensureForeground()`, and added ellipsis/weight to `JobCard` header row. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **F-023** | `android_bridge.py`, `SettingsStore.kt` | Guarded `os.makedirs(archive_parent)` when `archive_path` has no directory component; synchronized `SettingsStore.update()`. | Python regression test (`bare_archive.sqlite3`) + unit tests | Verified |
| **F-024** | `android_bridge.py`, `GalleryDlEngine.kt`, `Models.kt`, `SettingsScreen.kt`, `Color.kt`, `Type.kt` | Removed dead `parse_batch_text` / `parseBatchText` / `_URL_PATTERN`, removed unused `@Serializable`, wired `retries` setting into Settings UI & both `extractor`/`downloader` configs, and stripped 250 lines of commented template palette code. | Python regression test + `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **OPT-001** | `android_bridge.py`, `GalleryDlEngine.kt`, `Models.kt` | Removed unbounded `stats["files"]` accumulation and JSON serialization. | Python regression test + `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **OPT-002** | `Formatters.kt` | Replaced per-call `SimpleDateFormat` allocation with cached thread-safe `DateTimeFormatter`. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **OPT-003** | `GalleryScreen.kt`, `SettingsScreen.kt` | Removed synchronous `File.exists()` / `File.length()` calls from Compose UI composition. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
| **OPT-004** | `build.gradle.kts`, `app/build.gradle.kts`, `gradle/libs.versions.toml` | Removed unused `kotlin-serialization` plugin, disabled unused `buildConfig`, and removed 5 unused `androidTest` dependencies. | `./gradlew assembleDebug testDebugUnitTest --offline` | Verified |
