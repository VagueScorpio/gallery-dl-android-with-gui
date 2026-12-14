# Red Team Findings Report
Project: GalleryDL Android (`gallery-dl-android`)
Date: 2026-12-13
Scope: All 45 authored files (6,270 lines: Kotlin UI/service/data/crypto/storage/engine/tests, `android_bridge.py`, Gradle Kotlin DSL, `AndroidManifest.xml`, XML resources, ProGuard rules) plus upstream `gallery_dl` integration boundaries (`config.py`, `job.py`, `path.py`, `downloader/http.py`, `postprocessor/__init__.py`, `extractor/oauth.py`). Excluded generated/vendored directories: `.git/`, `.gradle/`, `build/`, `app/build/`, `audit/`, and the 353 vendored extractor modules under `app/src/main/python/gallery_dl/`.

## Summary
Counts by severity: **2 Critical, 6 High, 6 Medium, 2 Low, 1 Info** (17 total; 11 reproduced locally with test harnesses or the local Android 16 emulator, 5 code-verified as **Unconfirmed** runtime triggers, 1 user-approved informational item).

The app's Kotlin UI and Android foreground-service scaffolding are clean on the surface, but the trust boundary between untrusted input (`gallery-dl.conf`, Android Share Sheet `ACTION_SEND` intents, imported `.txt`/cookie files, and site credential keys) and the embedded Python `gallery-dl` runtime has serious holes. A pasted `gallery-dl.conf` can escape `staging_dir` via three independent path-override vectors and wire up `exec`/`python` postprocessors; an `oauth:*` URL permanently deadlocks the Python job lock with no way to cancel; a crafted URL string triggers quadratic $O(N^2)$ CPU and heap churn on the Main UI thread (~9.6 seconds at 100 KB on desktop HotSpot); and several config/credential edge cases silently downgrade security or break every subsequent download.

## Findings
| ID | Severity | Title | File:Line | Status |
|---|---|---|---|---|
| RT-01 | Critical | Arbitrary file-write sandbox escape via `gallery-dl.conf` path overrides & directory traversal | `app/src/main/python/android_bridge.py:128-147` | Fixed |
| RT-02 | Critical | Dangerous `exec` / `python` postprocessors and unsafe config hooks accepted in `gallery-dl.conf` | `app/src/main/python/android_bridge.py:128-133, 382-393` | Fixed |
| RT-03 | High | Permanent uncancellable download queue deadlock via `oauth:*` extractors | `app/src/main/python/android_bridge.py:361, 450-469` | Fixed |
| RT-04 | High | Silent plaintext password downgrade when Android Keystore fails | `app/src/main/kotlin/com/gallerydl/android/data/CredentialCrypto.kt:27-62` | Fixed |
| RT-05 | High | Cloud Backup & Device Transfer expose `gallery-dl.conf` (`raw_config_json`) secrets | `app/src/main/res/xml/backup_rules.xml:4` | Fixed |
| RT-06 | High | Quadratic $O(N^2)$ CPU & heap DoS (Main-Thread ANR) in `Formatters.trimTrailingUrlPunctuation` | `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt:34-51` | Fixed |
| RT-07 | High | Foreground service shutdown race strands new jobs & risks `ForegroundServiceDidNotStartInTimeException` | `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt:148-184` | Fixed |
| RT-08 | High | Unbounded log entry byte size risks permanent startup crash (`SQLiteBlobTooBigException`) | `app/src/main/kotlin/com/gallerydl/android/data/GalleryDlDatabase.kt:99-102, 117` | Fixed |
| RT-09 | Medium | `validate_config_json` accepts invalid section types that crash every probe & download | `app/src/main/python/android_bridge.py:128-181, 382-393` | Fixed |
| RT-10 | Medium | Site login name colliding with scalar extractor option breaks all probes & downloads | `app/src/main/python/android_bridge.py:158-171` | Fixed |
| RT-11 | Medium | Plaintext site credentials persist indefinitely in global `gallery_dl.config._config` memory | `app/src/main/python/android_bridge.py:125, 353-379, 436-491` | Fixed |
| RT-12 | Medium | Arbitrary non-HTTP URI schemes accepted via URL parser & exported Share Sheet | `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt:27-29` | Fixed |
| RT-13 | Medium | Unbounded file & Share Sheet IPC reads allow `OutOfMemoryError` crashes | `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:368-373` | Fixed |
| RT-14 | Medium | Concurrent job lifecycle races (`deleteJob`, `retryJob`, `pause`/`resume`/`cancel`) & unsynchronized `WakeLock` | `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:202-300` | Fixed |
| RT-15 | Low | Unsanitized CRLF in `User-Agent` breaks HTTP downloads & global root logger leaks cross-thread logs | `app/src/main/python/android_bridge.py:154-155, 412-415` | Fixed |
| RT-16 | Low | Non-transactional per-URL DB inserts & sequential full-config probes stall large batch queues | `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:111-144` | Fixed |
| RT-17 | Info | Cleartext HTTP traffic globally enabled (`usesCleartextTraffic="true"`) | `app/src/main/AndroidManifest.xml:40` | Deferred (User-Approved) |

---

### RT-01: Arbitrary file-write sandbox escape via `gallery-dl.conf` path overrides & directory traversal
- Severity: Critical
- Location: `app/src/main/python/android_bridge.py:128-147`, `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:173-200, 317-325`
- Category: injection / path traversal
- What's wrong: `_apply_configuration()` merges user-supplied `config_json` directly into `gallery_dl.config._config` via `util.combine_dict` and then only sets `("extractor", "base-directory")` and `("extractor", "archive")`. Because of how `gallery_dl.config.interpolate()` resolves keys, a user-pasted config can override `staging_dir`, `archive`, `part-directory`, and `output.logfile` to point anywhere writable by the app UID (such as `/data/data/com.gallerydl.android/databases/`, `shared_prefs/`, or `files/cookies/`), or disable `path-subl` so `directory: ["..", "..."]` traverses out of `staging_dir`. On the Kotlin side, `GalleryRepository.recordDownloadedFile()` and `deleteMedia()` accept whatever `filePath` Python reports without verifying it resides under `settingsStore.stagingRootDir`, meaning deleting a media entry can delete arbitrary app-private files.
- How to reproduce: Run `python3.12 redteam/tests/test_python_bridge_redteam.py` (tests `P1_base_directory_and_traversal` and `P8_aux_overrides_and_log_bounds`). It runs a local loopback `127.0.0.1` HTTP server and passes three configs to `android_bridge.run_download_job()`:
  1. `{"base-directory": "<escape_dir>"}`
  2. `{"extractor": {"directlink": {"base-directory": "<escape_dir>"}}}`
  3. `{"extractor": {"path-subl": {}, "directory": ["..", "escaped_traversal"]}}`
  Plus per-site `archive`, `downloader.part-directory`, and `output.logfile`.
- What happens (crash, leak, wrong result): All three vectors bypassed `staging_dir` and wrote files outside the staging directory (`escaped_staging: true` for all three). Per-site `archive`, `downloader.part-directory`, and `output.logfile` also resolved to attacker-chosen outside paths (`per_site_archive_escaped: true`, `part_directory_escaped: true`, `output_logfile_accepted: true`).
- Why it happens (root cause, down to memory/OS where it matters): In `gallery_dl/config.py:270-281`, `config.interpolate(path, key)` checks top-level `if key in conf: return conf[key]` **first** (beating `("extractor", "base-directory")`), and then walks down `path` overwriting `default = conf[key]` at each deeper level (so `extractor.<site>.base-directory` beats `extractor.base-directory`). In `gallery_dl/path.py:126-132`, `"path-subl": {}` clears the default `{".": "․", "..": "․․"}` substitution table, letting `os.makedirs` / `open()` resolve `..` segments directly on the Linux VFS outside `staging_dir`.
- Recommended fix:
  1. In `android_bridge.py`, recursively strip/reject app-managed path and filesystem-escape keys (`base-directory`, `archive`, `cookies`, `cookies-update`, `part-directory`, `path-subl`, `path-restrict`, `logfile`, `unsupportedfile`, `errorfile`, `subconfigs`, `config-map`) at every nesting level of user `config_json` before merging, AND enforce canonical path containment (`os.path.realpath(path).startswith(os.path.realpath(staging_dir) + os.sep)`) inside `_AndroidDownloadJob` / `_AndroidOutput`.
  2. In `GalleryRepository.kt`, verify `file.canonicalPath` is strictly inside `settingsStore.stagingRootDir.canonicalPath` in both `recordDownloadedFile()` and `deleteMedia()`.
- Related code affected: `android_bridge.py:_apply_configuration`, `android_bridge.py:validate_config_json`, `android_bridge.py:_AndroidOutput.success`, `GalleryRepository.kt:recordDownloadedFile`, `GalleryRepository.kt:deleteMedia`, `GalleryScreen.kt:resolveShareableUri`.

---

### RT-02: Dangerous `exec` / `python` postprocessors and unsafe config hooks accepted in `gallery-dl.conf`
- Severity: Critical
- Location: `app/src/main/python/android_bridge.py:128-133, 382-393`
- Category: injection / code execution
- What's wrong: `validate_config_json()` and `_apply_configuration()` accept arbitrary `gallery-dl.conf` dictionaries without blocking `gallery-dl`'s code-execution primitives: `postprocessors` of type `exec` (runs OS subprocesses via `subprocess.Popen`) and `python` (imports and invokes arbitrary Python callables), `actions` / `keywords-eval` / `filter` / `image-filter` / `chapter-filter` / `post-filter` (which invoke Python `eval()` / `compile()`), and `\fE` Python-eval format strings. Android users routinely copy-paste community `gallery-dl.conf` files from forums or GitHub Gists; pasting a malicious snippet turns a gallery download into arbitrary code execution inside the app's sandbox (with full access to decrypted cookies, site credentials, and private storage).
- How to reproduce: Run `python3.12 redteam/tests/test_python_bridge_redteam.py` (test `P2_dangerous_postprocessors`). It validates and loads a config containing `{"extractor": {"postprocessors": [{"name": "exec", "command": ["echo", "sentinel"]}, {"name": "python", "function": "builtins:len"}]}}` and inspects `dl_job.hooks` after `dl_job.initialize()` (without executing any command).
- What happens (crash, leak, wrong result): `validate_config_json` returns `{"valid": true}` and `_AndroidDownloadJob.initialize()` registers `ExecPP.exec_list` on the `after` hook and `PythonPP.run` on the `file` hook (`exec_or_python_wired: true`).
- Why it happens (root cause, down to memory/OS where it matters): `gallery_dl/postprocessor/__init__.py` dynamically loads `exec` and `python` postprocessor modules from any `postprocessor` / `postprocessors` config key (top-level, `extractor`, or per-site), and `android_bridge.py` performs zero sanitization or blocklisting on merged config keys.
- Recommended fix: Add a recursive config sanitizer in `android_bridge.py` (shared by `validate_config_json` and `_apply_configuration`) that rejects or strips dangerous postprocessors (`exec`, `python`, `actions`, `ugoira` external converters if unbundled) across both top-level `"postprocessor"` and nested `"postprocessors"` lists/dicts, rejects `keywords-eval` and `actions` keys, and rejects `\fE` / `\fM` / `\fF` Python-execution format specifiers in config strings. Surface a clear validation error in the Settings config editor explaining why unsafe keys were rejected.
- Related code affected: `android_bridge.py:validate_config_json`, `android_bridge.py:_apply_configuration`, `SettingsScreen.kt` (config editor feedback), `GalleryDlViewModel.kt:saveRawConfig`.

---

### RT-03: Permanent uncancellable download queue deadlock via `oauth:*` extractors
- Severity: High
- Location: `app/src/main/python/android_bridge.py:361, 450-469`
- Category: concurrency / denial of service (hang)
- What's wrong: `gallery-dl` includes interactive desktop CLI OAuth helper extractors (`oauth:reddit`, `oauth:flickr`, `oauth:deviantart`, `oauth:mastodon:<url>`, `oauth:smugmug`, `oauth:tumblr`). `android_bridge.py` does not block `oauth` extractors. When queued, `OAuthBase.recv()` binds a TCP socket on `localhost:6414` and calls blocking `server.accept()` with **no socket timeout** on Linux/Android while holding the global `_job_run_lock`.
- How to reproduce: Run `python3.12 redteam/tests/test_python_bridge_redteam.py` (tests `P5_non_http_schemes` and `P7_oauth_permanent_deadlock`). It calls `probe_url("oauth:reddit")` and runs `run_download_job("rt-oauth", "oauth:reddit", ...)` in a worker thread, then calls `cancel_job("rt-oauth")`.
- What happens (crash, leak, wrong result): `probe_url` reports `{"supported": true, "category": "oauth", "extractor": "OAuthReddit"}`. `run_download_job` blocks indefinitely in `server.accept()` (`finished_before_cancel: false, lock_before: true`). Calling `cancel_job("rt-oauth")` returns `true` yet has **no effect** (`finished_after_cancel: false, lock_after: true`). Every subsequent download job in the queue is permanently deadlocked until the OS kills the process.
- Why it happens (root cause, down to memory/OS where it matters): In `gallery_dl/extractor/oauth.py:40-59`, `server.settimeout(1.0)` is guarded by `if util.WINDOWS:` so on Linux/Android the kernel `accept(2)` syscall blocks indefinitely in uninterruptible wait for a local connection that will never arrive. Cooperative `JobControl.check()` is never reached while blocked in `accept(2)`, and `_job_run_lock` is held across the entire `dl_job.run()` call. Even `DownloadQueueService.onTimeout()` on Android 15+ cannot unblock it.
- Recommended fix: Reject non-HTTP(S) URLs and interactive CLI-only extractors (`extr.category == "oauth"`) in both `probe_url()` and `run_download_job()` in `android_bridge.py`, returning a clear error explaining that interactive desktop OAuth extractors are unsupported on Android (use Cookies Manager or Site Logins instead).
- Related code affected: `android_bridge.py:probe_url`, `android_bridge.py:run_download_job`, `Formatters.kt:extractUrlsFromText`.

---

### RT-04: Silent plaintext password downgrade when Android Keystore fails
- Severity: High
- Location: `app/src/main/kotlin/com/gallerydl/android/data/CredentialCrypto.kt:27-62`
- Category: secrets / cryptography
- What's wrong: `CredentialCrypto.encrypt()` wraps Android Keystore AES-256-GCM encryption in `runCatching { ... }.getOrElse { plaintext }`. If the Keystore throws (e.g., OEM TEE/Knox error, invalidated key after lock-screen reset, or transient `KeyStoreException` on Samsung/Xiaomi devices), `encrypt()` logs an error and **silently returns the raw plaintext password**, which `GalleryDlDatabase.upsertCredential()` persists unencrypted in `site_credentials`. Because `decrypt()` treats any string without the `enc:v1:` prefix as legacy plaintext, the downgrade is invisible to the user forever.
- How to reproduce: **Unconfirmed** live on emulator (the emulator's software Keystore is healthy). Confirmed directly by reading `CredentialCrypto.kt:38-41` (`getOrElse { err -> ... plaintext }`) and `CredentialCrypto.kt:46-49`.
- What happens (crash, leak, wrong result): User passwords/API keys are silently stored in plaintext in `gallery_dl_android.db` whenever Android Keystore throws an exception.
- Why it happens (root cause, down to memory/OS where it matters): Fallback-to-plaintext error handling defeats the security guarantee of at-rest encryption; a transient Keystore failure becomes permanent plaintext persistence.
- Recommended fix: Never fall back to returning plaintext in `encrypt()`. On `KeyStoreException` / `UnrecoverableKeyException`, retry once after deleting/recreating a corrupted key alias (only if no existing encrypted rows depend on it, or fail closed), and if encryption still fails, throw a typed exception so `GalleryRepository.saveCredential()` aborts the save and `GalleryDlViewModel` surfaces an error snackbar to the user instead of silently writing plaintext.
- Related code affected: `CredentialCrypto.kt`, `GalleryDlDatabase.kt:upsertCredential`, `GalleryRepository.kt:saveCredential`, `GalleryDlViewModel.kt:saveCredential`.

---

### RT-05: Cloud Backup & Device Transfer expose `gallery-dl.conf` (`raw_config_json`) secrets
- Severity: High
- Location: `app/src/main/res/xml/backup_rules.xml:4`, `app/src/main/res/xml/data_extraction_rules.xml:5, 8`, `app/src/main/kotlin/com/gallerydl/android/data/SettingsStore.kt:41, 69`
- Category: secrets / data exposure
- What's wrong: Both `backup_rules.xml` and `data_extraction_rules.xml` explicitly include `gallery_dl_settings.xml` in Android Auto Backup (cloud backup) and device-to-device transfer, with comments stating only non-sensitive settings are backed up. However, `SettingsStore.kt` stores `raw_config_json` (`gallery-dl.conf`) inside `gallery_dl_settings.xml` in plaintext. Users commonly put OAuth refresh tokens, API keys, proxy credentials, or site passwords inside `gallery-dl.conf`.
- How to reproduce: Inspect `backup_rules.xml:4`, `data_extraction_rules.xml:5, 8`, and `SettingsStore.kt:27, 41, 62, 69` (`PREFS_NAME = "gallery_dl_settings"`, `KEY_RAW_CONFIG = "raw_config_json"`).
- What happens (crash, leak, wrong result): Any secrets stored in `gallery-dl.conf` are automatically uploaded to cloud backup and transferred off-device unencrypted inside `gallery_dl_settings.xml`.
- Why it happens (root cause, down to memory/OS where it matters): Sensitive raw config JSON shares the same `SharedPreferences` XML file as benign UI toggles (`export_public`, `retries`, etc.).
- Recommended fix: Move `raw_config_json` into a separate `SharedPreferences` file (e.g., `gallery_dl_raw_config`, excluded from backup rules) or encrypt it via `CredentialCrypto` / disable `android:allowBackup="false"` if cloud backup of settings isn't required. Keeping UI toggles in `gallery_dl_settings.xml` and storing `raw_config_json` in an excluded file (`gallery_dl_config_private.xml`) preserves backup of safe toggles while preventing secret exfiltration.
- Related code affected: `SettingsStore.kt`, `backup_rules.xml`, `data_extraction_rules.xml`, `AndroidManifest.xml`.

---

### RT-06: Quadratic $O(N^2)$ CPU & heap DoS (Main-Thread ANR) in `Formatters.trimTrailingUrlPunctuation`
- Severity: High
- Location: `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt:34-51`, `app/src/main/kotlin/com/gallerydl/android/MainActivity.kt:54-80`, `app/src/main/kotlin/com/gallerydl/android/ui/screens/DownloadScreen.kt:101-103`
- Category: memory / algorithmic complexity (DoS / ANR)
- What's wrong: `trimTrailingUrlPunctuation()` loops character-by-character from the end of a URL, calling `s.count { it == ')' } > s.count { it == '(' }` (two full-string scans) and `s = s.dropLast(1)` (allocating and copying a brand-new `String` of length $L-1$) on **every** trailing `)` or `]` character. That makes both CPU time and heap allocations $O(N^2)$. This function runs synchronously on the Android **Main UI Thread** both in `MainActivity.handleIncomingIntent()` -> `viewModel.handleSharedText()` (reachable by any app via exported `ACTION_SEND`) and in `DownloadScreen.kt:101` (`remember(batchInput)`) on every edit.
- How to reproduce: Compile and run `redteam/tests/FormattersRedTeamHarness.java` (and the 25k/50k/100k stress test) against compiled `Formatters.class` with `"https://example.com/" + ")".repeat(N)`.
- What happens (crash, leak, wrong result): Confirmed quadratic blowup on desktop x86_64 HotSpot JVM:
  - `N = 25,000` -> **742 ms**
  - `N = 50,000` -> **2,206 ms**
  - `N = 100,000` -> **9,623 ms** (~10 GB temporary `char[]`/`byte[]` GC churn for a single 100 KB string)
  On mobile ARM64 ART on the Main UI Thread, a single 50–100 KB shared text payload causes an immediate 5-second Android ANR crash.
- Why it happens (root cause, down to memory/OS where it matters): Each `dropLast(1)` copies $k$ chars into a new heap `String` and `.count {}` iterates $2k$ times, yielding $\sum_{k=1}^{N} 3k \approx 1.5 N^2$ operations and $\sim N^2$ bytes of garbage allocated on the main thread.
- Recommended fix: Compute `openParen`/`closeParen` and `openBracket`/`closeBracket` counts **once** in $O(N)$ before the loop, track a shrinking `end` index (`var end = raw.length`), decrement the appropriate counter in $O(1)$ per trimmed char, and call `raw.substring(0, end)` **once** at the end. Also cap individual URL length (e.g., 8,192 chars) and total extracted text length.
- Related code affected: `Formatters.kt:extractUrlsFromText`, `MainActivity.kt:handleIncomingIntent`, `DownloadScreen.kt:101-103`, `GalleryDlViewModel.kt:handleSharedText`.

---

### RT-07: Foreground service shutdown race strands new jobs & risks `ForegroundServiceDidNotStartInTimeException`
- Severity: High
- Location: `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt:50-78, 148-184`
- Category: concurrency / platform (Android FGS contract)
- What's wrong: In `startQueueProcessorIfNeeded()`, when `repo.getNextQueuedJob()` returns `null`, the worker coroutine calls `stopForeground(STOP_FOREGROUND_REMOVE)` and `stopSelf(idToStop)` **outside** the `@Synchronized` lock while `workerJob?.isActive` is still `true`. If a new `ACTION_START_QUEUE` arrives via `startForegroundService()` during that window:
  1. `onStartCommand()` updates `lastStartId`, calls `ensureForeground()`, and calls `startQueueProcessorIfNeeded()`.
  2. `startQueueProcessorIfNeeded()` sees `workerJob?.isActive == true` and returns immediately without starting a new loop.
  3. The exiting coroutine then executes `stopForeground(STOP_FOREGROUND_REMOVE)` (undoing `ensureForeground()` for the new start!), calls `stopSelf(oldStartId)` (which is a no-op because `newStartId > oldStartId`), and terminates.
- How to reproduce: **Unconfirmed** live trigger (narrow microsecond race window between `onStartCommand` on Main thread and `workerJob` exit on `Dispatchers.IO`). Verified deterministically by line-by-line inspection of `DownloadQueueService.kt:50-78, 148-184`.
- What happens (crash, leak, wrong result): The newly enqueued job is left stranded in `QUEUED` indefinitely, the service remains alive in a non-foreground state, and Android 12+ can throw a fatal `ForegroundServiceDidNotStartInTimeException` crash.
- Why it happens (root cause, down to memory/OS where it matters): Checking `workerJob?.isActive` and transitioning the worker to "stopped + `stopForeground`/`stopSelf`" are not mutually exclusive under the same lock (`@Synchronized` only guards `startQueueProcessorIfNeeded`, not the exit check inside the launched coroutine).
- Recommended fix: Guard the idle-exit check, `workerJob = null`, `stopForeground()`, and `stopSelf(idToStop)` inside a single synchronized lock shared with `startQueueProcessorIfNeeded()` (e.g., `synchronized(queueLock)`): only call `stopForeground` + `stopSelf(idToStop)` if `repo.getNextQueuedJob() == null && lastStartId.get() == idToStop`; otherwise loop and keep processing!
- Related code affected: `DownloadQueueService.kt:onStartCommand`, `DownloadQueueService.kt:startQueueProcessorIfNeeded`, `DownloadQueueService.kt:onTimeout`.

---

### RT-08: Unbounded log entry byte size risks permanent startup crash (`SQLiteBlobTooBigException`)
- Severity: High
- Location: `app/src/main/kotlin/com/gallerydl/android/data/GalleryDlDatabase.kt:99-102, 117`, `app/src/main/python/android_bridge.py:191-199, 485`, `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt:283-290`
- Category: memory / database / error handling
- What's wrong: `GalleryDlDatabase` caps persisted logs by **line count** (`MAX_PERSISTED_LOGS = 200`), NOT by **byte size**. `_BridgeLogHandler.emit()` and `run_download_job()` (`traceback.format_exc()`) forward arbitrarily large log strings (e.g., dumped HTML error pages or giant tracebacks) untruncated into `DownloadJobItem.logs`. SQLite happily writes a >2 MB `logs` TEXT column via `upsertJob()`, but Android's `SQLiteCursor` reads rows into a fixed 2 MB (`2,097,152` bytes) native `CursorWindow`. Once a single job row exceeds ~2 MB, `db.getAllJobs()` throws `SQLiteBlobTooBigException` on every subsequent app launch, permanently bricking the app until the user wipes app data.
- How to reproduce: Run `python3.12 redteam/tests/test_python_bridge_redteam.py` (test `P8_aux_overrides_and_log_bounds`). It emits 200 log records of 16 KB each through `_BridgeLogHandler`. (Live DB corruption was intentionally not injected into the running emulator DB.)
- What happens (crash, leak, wrong result): `_BridgeLogHandler` forwarded all 200 records untruncated, totaling **3,280,800 bytes (3.13 MB)** — well over Android's 2,097,152-byte `CursorWindow` limit (`exceeds_android_2mb_cursor_window: true`).
- Why it happens (root cause, down to memory/OS where it matters): Android's `libandroid_runtime` `CursorWindow` allocates a fixed 2 MB ashmem buffer per window; a single row larger than the window cannot be read by `Cursor.moveToNext()` / `getString()` and throws `SQLiteBlobTooBigException`.
- Recommended fix:
  1. Truncate every log message in `android_bridge.py:_BridgeLogHandler.emit()` and `run_download_job()` (e.g., max 2,048 chars per entry).
  2. Enforce both per-entry (e.g., 2,048 chars) and total serialized byte budget (e.g., max 64 KB) in `GalleryDlDatabase.upsertJob()` (and truncate `error_message` / `url` safely).
  3. Wrap per-row cursor reads or fall back gracefully in `getAllJobs()` so a corrupt/oversized row cannot brick startup.
- Related code affected: `android_bridge.py:_BridgeLogHandler`, `android_bridge.py:run_download_job`, `DownloadQueueService.kt:onLog`, `GalleryDlDatabase.kt:upsertJob`, `GalleryDlDatabase.kt:getAllJobs`.

---

### RT-09: `validate_config_json` accepts invalid section types that crash every probe & download
- Severity: Medium
- Location: `app/src/main/python/android_bridge.py:128-181, 382-393`
- Category: input handling / error handling
- What's wrong: `validate_config_json()` only checks `isinstance(parsed, dict)`. If the user saves `{"extractor": "oops"}`, `{"downloader": 42}`, `{"output": []}`, or `{"downloader": {"retries": "bad"}}`, Settings shows a green **"Valid JSON configuration"** checkmark and lets them save it. From that point on, every `probe_url()` and `run_download_job()` fails with an unhandled `TypeError`.
- How to reproduce: Run `python3.12 redteam/tests/test_python_bridge_redteam.py` (tests `P3_config_type_confusion` and `P6_settings_edge_cases`).
- What happens (crash, leak, wrong result):
  - `{"extractor": "oops"}`: `validate_valid: true` -> `probe_url` & `run_download_job` crash with `TypeError: 'str' object does not support item assignment`.
  - `{"downloader": 42}`: `validate_valid: true` -> crashes with `TypeError: 'int' object does not support item assignment`.
  - `{"output": []}`: `validate_valid: true` -> crashes with `TypeError: list indices must be integers or slices, not str`.
  - `{"downloader": {"retries": "bad"}}`: `validate_valid: true` -> download crashes inside `HttpDownloader.__init__` with `TypeError: '<' not supported between instances of 'str' and 'int'`.
- Why it happens (root cause, down to memory/OS where it matters): `gallery_dl.config.set(("extractor",), ...)` indexes `conf["extractor"][key] = value` assuming `conf["extractor"]`, `conf["downloader"]`, and `conf["output"]` are `dict`s, and `HttpDownloader.__init__` compares `self.retries < 0` assuming `retries` is numeric.
- Recommended fix: Validate in `validate_config_json()` (and guard defensively in `_apply_configuration()`) that top-level `extractor`, `downloader`, `output`, `postprocessor`, `cache`, and `netrc` (if present) are JSON objects (`dict`), that `retries` (if present) is an integer (not bool/str), and cap JSON nesting depth and size (e.g., max 256 KB / depth 32).
- Related code affected: `android_bridge.py:validate_config_json`, `android_bridge.py:_apply_configuration`, `GalleryDlViewModel.kt:saveRawConfig`.

---

### RT-10: Site login name colliding with scalar extractor option breaks all probes & downloads
- Severity: Medium
- Location: `app/src/main/python/android_bridge.py:158-171`, `app/src/main/kotlin/com/gallerydl/android/ui/GalleryDlViewModel.kt:240-247`
- Category: input handling / crash
- What's wrong: Adding a Site Login whose site name matches any scalar key under `extractor` (such as `"filename"` or `"sleep-request"`, both present in `AppSettings.DEFAULT_CONFIG_JSON`, or `"retries"`, `"base-directory"`, `"archive"`, `"cookies"`, `"user-agent"`) causes `_apply_configuration()` to execute `config.set(("extractor", site_key), "username", username)` on a `str`/`float`/`int` node.
- How to reproduce: Run `python3.12 redteam/tests/test_python_bridge_redteam.py` (test `P4_credential_collision_and_retention`). It passes `credentials_json='{"filename": {"username": "alice", "password": "secret"}}'` alongside `DEFAULT_CONFIG_JSON`.
- What happens (crash, leak, wrong result): `probe_url()` (and every subsequent `run_download_job()`) fails with `TypeError: 'str' object does not support item assignment` until the user deletes that credential.
- Why it happens (root cause, down to memory/OS where it matters): `config._config["extractor"]["filename"]` is `"{filename}.{extension}"` (`str`). `config.set(("extractor", "filename"), "username", "alice")` fetches `conf = conf["extractor"]["filename"]` and attempts `conf["username"] = "alice"` on the string.
- Recommended fix: Validate `site_key` in both `GalleryDlViewModel.saveCredential()` (e.g., must match `[a-z0-9][a-z0-9._-]{0,63}` and not be a reserved global extractor option) and in `android_bridge.py:_apply_configuration()` (verify `site_key` is not in reserved scalar keys and that any existing `config._config["extractor"].get(site_key)` is `None` or a `dict` before calling `config.set`).
- Related code affected: `android_bridge.py:_apply_configuration`, `GalleryDlViewModel.kt:saveCredential`, `SettingsScreen.kt:AddCredentialDialog`.

---

### RT-11: Plaintext site credentials persist indefinitely in global `gallery_dl.config._config` memory
- Severity: Medium
- Location: `app/src/main/python/android_bridge.py:125, 158-171, 353-379, 436-491`, `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:93-104, 118-125`
- Category: secrets / memory hygiene
- What's wrong: `_apply_configuration()` populates all saved plaintext usernames and passwords into Python's process-global `gallery_dl.config._config` dictionary, and neither `run_download_job()` nor `probe_url()` calls `config.clear()` in a `finally:` block. Furthermore, `GalleryRepository.probeUrl()` and `enqueueUrls()` pass **all** decrypted credentials across JNI to `probe_url()`, even though URL-pattern probing does not authenticate or make network requests.
- How to reproduce: Run `python3.12 redteam/tests/test_python_bridge_redteam.py` (test `P4_credential_collision_and_retention`). It inspects `config.get(("extractor", "danbooru"), "password")` after both `run_download_job()` and `probe_url()` return.
- What happens (crash, leak, wrong result): `secret_retained_after_job: true` and `secret_retained_after_probe: true` — plaintext credentials remain in global Python memory indefinitely after execution finishes.
- Why it happens (root cause, down to memory/OS where it matters): `config.clear()` is only called at the *start* of the next `_apply_configuration()`, never on exit, so secrets persist in heap memory for the lifetime of the app process and can leak into crash diagnostics or subsequent unrelated operations.
- Recommended fix:
  1. Call `config.clear()` inside a `finally:` block (under `_config_mutation_lock`) in both `run_download_job()` and `probe_url()` (when `probe_url` mutated config).
  2. Stop passing `credentials` to `probe_url()` altogether in `GalleryRepository.kt` and `GalleryDlEngine.kt`.
  3. In `run_download_job()`, only inject credentials matching the matched extractor's `category` / `basecategory` (or clear immediately after `dl_job.run()`).
- Related code affected: `android_bridge.py:probe_url`, `android_bridge.py:run_download_job`, `GalleryDlEngine.kt:probeUrl`, `GalleryRepository.kt:probeUrl`, `GalleryRepository.kt:enqueueUrls`.

---

### RT-12: Arbitrary non-HTTP URI schemes accepted via URL parser & exported Share Sheet
- Severity: Medium
- Location: `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt:27-29`, `app/src/main/kotlin/com/gallerydl/android/MainActivity.kt:54-80`
- Category: input handling / IPC
- What's wrong: `Formatters.extractUrlsFromText()` has a fallback branch `else if (!CLI_FLAG_LINE.matches(line) && line.contains("://")) { urls.add(line) }` that accepts **any** string containing `://`, including `file://`, `content://`, `javascript://`, `ftp://`, and plain prose containing `://`. Meanwhile, `MainActivity.handleIncomingIntent()` (exported via `ACTION_SEND` / `ACTION_SEND_MULTIPLE`) appends `clipData.getItemAt(i).uri?.toString()` (typically `content://...`) directly into the text passed to `extractUrlsFromText()`.
- How to reproduce:
  1. Local JVM: run `redteam/tests/FormattersRedTeamHarness.java` (test `K2`).
  2. Live Android 16 emulator: `adb -s emulator-5554 shell am start -a android.intent.action.SEND -t text/plain -n com.gallerydl.android/.MainActivity --es android.intent.extra.TEXT "'file:///data/data/com.gallerydl.android/databases/gallery_dl_android.db\ncontent://com.example/doc/1'"`.
- What happens (crash, leak, wrong result): All 5 non-HTTP test strings (`file://`, `content://`, `javascript://`, `ftp://`, prose with `://`) were accepted by `Formatters`. On the live emulator, `MainActivity` displayed `"Shared 2 URLs from Android Share Sheet"` containing both `file:///data/data/com.gallerydl.android/databases/gallery_dl_android.db` and `content://com.example/doc/1`.
- Why it happens (root cause, down to memory/OS where it matters): The `line.contains("://")` fallback bypasses the `https?://` scheme check, and `MainActivity` blindly stringifies `ClipData` `content://` URIs into the shared text buffer.
- Recommended fix: Restrict `Formatters.extractUrlsFromText()` strictly to `http://` and `https://` URLs (removing the permissive `line.contains("://")` fallback) and strip control/NUL characters (`\u0000-\u001F`). In `MainActivity.handleIncomingIntent()`, only append `item.uri` if its scheme is `http` or `https` (ignore `content://` / `file://` URIs). Also reject non-`http(s)` URLs in `android_bridge.py`.
- Related code affected: `Formatters.kt:extractUrlsFromText`, `MainActivity.kt:handleIncomingIntent`, `android_bridge.py:probe_url`, `android_bridge.py:run_download_job`, `FormattersTest.kt`.

---

### RT-13: Unbounded file & Share Sheet IPC reads allow `OutOfMemoryError` crashes
- Severity: Medium
- Location: `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:368-373`, `app/src/main/kotlin/com/gallerydl/android/ui/GalleryDlViewModel.kt:151-170`, `app/src/main/kotlin/com/gallerydl/android/MainActivity.kt:54-80`
- Category: memory / resource exhaustion
- What's wrong:
  1. Both `GalleryRepository.importCookieFromUri()` and `GalleryDlViewModel.importBatchFile()` call `contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }` with **no size cap**, while both file pickers pass `"*/*"` MIME filter (`DownloadScreen.kt:360`, `SettingsScreen.kt:171`). Selecting a large file (e.g., a 150 MB video/ZIP) loads the entire file as a UTF-16 `String` (300 MB+) into the Android JVM heap -> `OutOfMemoryError` crash.
  2. `MainActivity.handleIncomingIntent()` reads unlimited `EXTRA_TEXT`, `EXTRA_SUBJECT`, `EXTRA_HTML_TEXT`, `StringArrayListExtra`, and `clipData` items on the Main thread with no character limit and no cap on extracted URL count; if `autoEnqueueSharedUrls` is enabled, any third-party app on the device can fire an `ACTION_SEND` intent with thousands of URLs to trigger immediate background downloads without confirmation.
- How to reproduce: **Unconfirmed** live OOM trigger (not executed to avoid crashing the test emulator). Code-verified directly at `GalleryRepository.kt:370`, `GalleryDlViewModel.kt:155`, `MainActivity.kt:59-79`, and `GalleryDlViewModel.kt:172-193`.
- What happens (crash, leak, wrong result): Selecting a large binary file in either document picker crashes the app with `OutOfMemoryError`; a massive `ACTION_SEND` intent can freeze/OOM the UI thread or flood the download queue.
- Why it happens (root cause, down to memory/OS where it matters): `Reader.readText()` copies every byte into an expanding `StringWriter` buffer in JVM heap (typical Android per-app heap limit is 256–512 MB), with no upper bound check before allocation.
- Recommended fix: Create a bounded stream reader helper (e.g., max 2 MB for `cookies.txt` and 1 MB for batch URL `.txt` files) that stops reading and returns a clear user error if the file exceeds the limit. Cap `MainActivity.handleIncomingIntent()` combined text (e.g., 128 KB max, max 50 `clipData` items) and cap extracted URLs per share/batch (e.g., max 500 URLs; require confirmation or cap auto-enqueue to e.g. 25 URLs per Share intent).
- Related code affected: `GalleryRepository.kt:importCookieFromUri`, `GalleryRepository.kt:importCookieText`, `GalleryDlViewModel.kt:importBatchFile`, `GalleryDlViewModel.kt:handleSharedText`, `MainActivity.kt:handleIncomingIntent`.

---

### RT-14: Concurrent job lifecycle races (`deleteJob`, `retryJob`, `pause`/`resume`/`cancel`) & unsynchronized `WakeLock`
- Severity: Medium
- Location: `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:202-300`, `app/src/main/kotlin/com/gallerydl/android/service/DownloadQueueService.kt:126-146, 254-269`
- Category: concurrency / state corruption
- What's wrong: Four related concurrency flaws exist in job lifecycle management:
  1. `deleteJob(jobId)` immediately deletes the DB row and recursively deletes `stagingDir` while the Python worker thread is still executing; `executeSingleJob`'s `onFileSuccess` still holds a local `runningJob` reference and can call `recordDownloadedFile()`, inserting orphan `downloaded_media` rows for a deleted job.
  2. `retryJob(jobId)` does not check `status.isTerminal`; if invoked on an active job (or via rapid double-tap), it resets the DB/memory status to `QUEUED` while Python is still executing that same `jobId`, risking concurrent execution of the same `jobId` and clobbering `_job_controls[jobId]`.
  3. `pauseJob()`, `resumeJob()`, and `cancelJob()` each spawn independent coroutines on `Dispatchers.IO` with no serialization, so rapid button taps can execute `engine.pauseJob` / `engine.resumeJob` / `updateJobInMemoryAndDb` out of order and desync UI status from Python's `JobControl`.
  4. `DownloadQueueService.wakeLock` is read/written from both the Main thread (`onTimeout`, `onDestroy`) and `Dispatchers.IO` (`startQueueProcessorIfNeeded`) without synchronization, and its 30-minute timeout is never renewed during long multi-file galleries.
- How to reproduce: **Unconfirmed** live race trigger. Code-verified at `GalleryRepository.kt:202-300` and `DownloadQueueService.kt:126-146, 254-269`.
- What happens (crash, leak, wrong result): Orphan media records after job deletion, job status stuck `PAUSED` while running (or `RUNNING` while paused), duplicate concurrent runs of the same job ID, or `WakeLock` expiring mid-gallery / racing across threads.
- Why it happens (root cause, down to memory/OS where it matters): `CoroutineScope(SupervisorJob() + Dispatchers.IO)` dispatches independent `launch` calls across a multi-threaded pool with no `Mutex` serializing state transitions per job, and `recordDownloadedFile` never checks whether `jobId` is still present in `_jobs`.
- Recommended fix:
  1. Serialize job control mutations (`pauseJob`, `resumeJob`, `cancelJob`, `retryJob`, `deleteJob`) through a `Mutex` in `GalleryRepository`.
  2. Guard `retryJob()` with `if (!target.status.isTerminal) return`.
  3. In `recordDownloadedFile()` / `onFileSuccess()`, verify the job still exists in `_jobs` (not deleted) before inserting media; only delete `stagingDir` in `deleteJob()` when the job is not currently active (or clean up in `executeSingleJob`'s `finally` block if the job was deleted while running).
  4. Synchronize `acquireWakeLock()` / `releaseWakeLock()` in `DownloadQueueService` and refresh the 30-minute rolling timeout on `onFileSuccess` / `onFileStart`.
- Related code affected: `GalleryRepository.kt`, `DownloadQueueService.kt`.

---

### RT-15: Unsanitized CRLF in `User-Agent` breaks HTTP downloads & global root logger leaks cross-thread logs
- Severity: Low
- Location: `app/src/main/python/android_bridge.py:154-155, 412-415, 490`, `app/src/main/kotlin/com/gallerydl/android/ui/screens/SettingsScreen.kt:447-468`
- Category: input handling / logging
- What's wrong:
  1. Custom `userAgent` is trimmed (`userAgentDraft.trim()`) but not stripped of embedded `\r`, `\n`, or control characters. Pasting a multi-line User-Agent string causes `urllib3`/`requests` to fail every HTTP download with `InvalidHeader`.
  2. `run_download_job()` attaches `_BridgeLogHandler` to Python's global root logger (`logging.getLogger().addHandler(log_handler)`), so log messages emitted on other threads (e.g., a concurrent `probe_url()` warning) leak into the active download job's log list.
- How to reproduce: Run `python3.12 redteam/tests/test_python_bridge_redteam.py` (test `P6_settings_edge_cases`, `crlf_user_agent`).
- What happens (crash, leak, wrong result): `crlf_user_agent` logged `[downloader.http][warning] Invalid leading whitespace, reserved character(s), or returncharacter(s) in header value` and failed the download (`status: "FAILED"`, `failed: 1`, exit code 4).
- Why it happens (root cause, down to memory/OS where it matters): `String.trim()` only strips leading/trailing whitespace, leaving internal CR/LF intact; `logging.getLogger()` is process-global across all Python threads.
- Recommended fix: Strip `\r`, `\n`, and control characters from `userAgent` (and validate `rateLimit` format) in both `SettingsScreen`/`SettingsStore` and `android_bridge.py:_apply_configuration()`. Filter `_BridgeLogHandler` to the worker thread (`record.thread == worker_thread_id`) so concurrent threads cannot pollute the active job's logs.
- Related code affected: `android_bridge.py:_apply_configuration`, `android_bridge.py:_BridgeLogHandler`, `SettingsScreen.kt:447-477`.

---

### RT-16: Non-transactional per-URL DB inserts & sequential full-config probes stall large batch queues
- Severity: Low
- Location: `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt:111-144`, `app/src/main/kotlin/com/gallerydl/android/data/GalleryDlDatabase.kt:86-107`
- Category: performance / resource handling
- What's wrong: When enqueuing a batch of $N$ URLs, `GalleryRepository.enqueueUrls()` invokes `engine.probeUrl()` (which acquires `_config_mutation_lock`, clears global config, re-parses `rawConfigJson`, and loads credentials) and calls `db.upsertJob(item)` (a separate autocommit SQLite transaction + disk `fsync`) **once per URL**. For a 200-URL batch `.txt` file, this performs 200 full config rebuilds and 200 synchronous SQLite fsyncs sequentially.
- How to reproduce: **Unconfirmed** on-device timing benchmark. Code-verified at `GalleryRepository.kt:117-137` and `GalleryDlDatabase.kt:87-107`.
- What happens (crash, leak, wrong result): Multi-second UI progress stall while importing large batch URL lists (`isEnqueuing` remains true for the entire loop).
- Why it happens (root cause, down to memory/OS where it matters): SQLite autocommit mode issues a full `fdatasync(2)` to flash storage for every single `INSERT` unless batched in `beginTransaction()` / `setTransactionSuccessful()`.
- Recommended fix: Add `upsertJobs(jobs: List<DownloadJobItem>)` wrapped in a single SQLite transaction in `GalleryDlDatabase`, and add a batch `probe_urls(urls, config_json)` entrypoint (or skip redundant per-URL probing during large batches since `DownloadQueueService` resolves the extractor on `onExtractorMatched`).
- Related code affected: `GalleryRepository.kt:enqueueUrls`, `GalleryDlDatabase.kt`, `android_bridge.py`.

---

### RT-17: Cleartext HTTP traffic globally enabled (`usesCleartextTraffic="true"`)
- Severity: Info
- Location: `app/src/main/AndroidManifest.xml:40`
- Category: network security
- What's wrong: `android:usesCleartextTraffic="true"` allows unencrypted `http://` connections across the app. On untrusted Wi-Fi networks, HTTP requests (and any cookies without the `Secure` flag or HTTP credentials) can be intercepted or tampered with by an on-path attacker.
- How to reproduce: Inspect `app/src/main/AndroidManifest.xml:40`.
- What happens (crash, leak, wrong result): Plain `http://` URLs are permitted without TLS.
- Why it happens (root cause, down to memory/OS where it matters): Intentionally configured per explicit user requirement to support both HTTP-only and HTTPS-only gallery sites.
- Recommended fix: Keep enabled as requested by the user. Optionally warn in the UI/logs if a user enters an `http://` URL while cookies or site logins are active, so credentials aren't accidentally sent over cleartext.
- Related code affected: `AndroidManifest.xml`.
