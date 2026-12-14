# Red Team Master Report
Project: GalleryDL Android (`gallery-dl-android`)
Date: 2026-12-13
Consultant: Jack Sparrow (Red Team Audit)

---

## 1. Project Overview & Architecture (Recon)
`gallery-dl-android` is a native Android GUI application (Kotlin 2.3.20 + Jetpack Compose Material 3, minSdk 26 / targetSdk 36, `arm64-v8a` & `x86_64`) embedding the upstream Python `gallery-dl` 1.33.0-dev engine (293 site extractors) via Chaquopy 17.2.0 (Python 3.12 + `requests==2.34.2`).

### Architecture & Data Flow
- **Entrypoints & IPC:** `GalleryDlApplication` (starts Chaquopy & creates notification channels) and exported `MainActivity` (`MAIN`/`LAUNCHER` + Android Share Sheet `ACTION_SEND` & `ACTION_SEND_MULTIPLE` for `text/plain`).
- **UI Layer:** `GalleryDlViewModel` + 4 Compose tabs (`DownloadScreen`, `QueueScreen`, `GalleryScreen` with Coil 3 lightbox + `FileProvider` share/open, `SettingsScreen` with Cookies Manager, Site Logins, and `gallery-dl.conf` JSON editor).
- **State & Persistence:** `GalleryRepository` coordinates `GalleryDlDatabase` (`gallery_dl_android.db` SQLite tables: `download_jobs`, `downloaded_media`, `site_credentials`, `cookie_profiles`), `CredentialCrypto` (Android Keystore AES-256-GCM), `SettingsStore` (`gallery_dl_settings.xml` + `gallery_dl_config_private.xml`, `files/downloads/`, `files/cookies/`, `gallery_dl_archive.sqlite3`), and `MediaStoreExporter` (Scoped Storage `Pictures/Movies/Download/GalleryDL/<site>`).
- **Background Execution:** `DownloadQueueService` (`dataSync` Foreground Service with rolling `PARTIAL_WAKE_LOCK` and Android 15+ `onTimeout` handling) invokes `GalleryDlEngine` -> Chaquopy JNI -> `android_bridge.py` -> `gallery_dl`.

### Trust Boundaries Audited
1. **Exported Android Share Sheet IPC** (`MainActivity.handleIncomingIntent` -> `Formatters.extractUrlsFromText` -> `GalleryDlViewModel.handleSharedText`).
2. **User-supplied `gallery-dl.conf` JSON** (`SettingsScreen` -> `SettingsStore` -> `android_bridge.py` -> `gallery_dl.config._config`).
3. **Document pickers (`OpenDocument` `*/*`) & clipboard** (Netscape `cookies.txt` and batch URL `.txt` files).
4. **Site credentials & cookies** (SQLite + Android Keystore + JNI transfer + Python process-global `config._config` + Android Auto Backup / Device Transfer).
5. **Chaquopy JNI / Python engine boundary** (`DownloadProgressListener` callbacks, file paths written to disk, log streams persisted into SQLite, `_job_run_lock` concurrency).
6. **Android Foreground Service & Coroutine concurrency** (`DownloadQueueService` lifecycle + `GalleryRepository` job state transitions).

---

## 2. Scope Reviewed & Tested
- **Authored files audited line by line:** All **45 authored files (6,270 lines)** covering every Kotlin source file, `android_bridge.py`, `AndroidManifest.xml`, XML backup/FileProvider/resource files, ProGuard rules, Gradle build scripts, version catalog, and `FormattersTest.kt`.
- **Upstream `gallery_dl` integration points inspected:** `config.py`, `job.py`, `path.py`, `downloader/http.py`, `postprocessor/__init__.py`, `extractor/oauth.py`.
- **Local verification harnesses:**
  - [test_python_bridge_redteam.py](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/tests/test_python_bridge_redteam.py) — 8 automated test groups (`P1`–`P8`) running against a local loopback `127.0.0.1` HTTP server and bundled `gallery_dl`.
  - [FormattersRedTeamHarness.java](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/tests/FormattersRedTeamHarness.java) — standalone JVM harness compiled directly against `Formatters.class` for `O(N^2)` timing and scheme filtering.
  - [FormattersTest.kt](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/app/src/test/kotlin/com/gallerydl/android/FormattersTest.kt) — expanded from 4 to 8 JUnit unit tests.
  - Live Android 16 emulator (`emulator-5554`) Share Sheet `ACTION_SEND` test verifying non-HTTP URI intake before fix.

---

## 3. All Findings & Final Status
Total: **17 findings** (2 Critical, 6 High, 6 Medium, 2 Low, 1 Info) — **16 Fixed, 1 Deferred (User-Approved)**.

| ID | Severity | Finding | Final Status | Fix Document |
|---|---|---|---|---|
| RT-01 | Critical | `gallery-dl.conf` path overrides & `..` traversal escape `staging_dir` | **Fixed** | [RT-01-staging-path-containment.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-01-staging-path-containment.md) |
| RT-02 | Critical | `exec` / `python` postprocessors & eval config keys accepted | **Fixed** | [RT-02-block-unsafe-postprocessors.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-02-block-unsafe-postprocessors.md) |
| RT-03 | High | `oauth:*` extractors permanently deadlock `_job_run_lock` (uncancellable) | **Fixed** | [RT-03-reject-oauth-deadlock.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-03-reject-oauth-deadlock.md) |
| RT-04 | High | Silent plaintext password downgrade when Keystore fails | **Fixed** | [RT-04-fail-closed-credential-crypto.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-04-fail-closed-credential-crypto.md) |
| RT-05 | High | Cloud Backup & Device Transfer expose `raw_config_json` secrets | **Fixed** | [RT-05-exclude-raw-config-from-backup.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-05-exclude-raw-config-from-backup.md) |
| RT-06 | High | $O(N^2)$ CPU & heap DoS (ANR) in `Formatters.trimTrailingUrlPunctuation` | **Fixed** | [RT-06-linear-url-trimmer.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-06-linear-url-trimmer.md) |
| RT-07 | High | `DownloadQueueService` idle-shutdown race strands jobs / FGS crash risk | **Fixed** | [RT-07-atomic-fgs-shutdown.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-07-atomic-fgs-shutdown.md) |
| RT-08 | High | Unbounded log entry byte size risks `SQLiteBlobTooBigException` on startup | **Fixed** | [RT-08-bound-log-sizes.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-08-bound-log-sizes.md) |
| RT-09 | Medium | `validate_config_json` accepts invalid section types crashing probes/jobs | **Fixed** | [RT-09-validate-config-schema.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-09-validate-config-schema.md) |
| RT-10 | Medium | Site login key colliding with scalar extractor option breaks all jobs | **Fixed** | [RT-10-credential-site-collision.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-10-credential-site-collision.md) |
| RT-11 | Medium | Plaintext site passwords persist indefinitely in global `config._config` | **Fixed** | [RT-11-clear-credentials-memory.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-11-clear-credentials-memory.md) |
| RT-12 | Medium | Non-HTTP URI schemes accepted via URL parser & exported Share Sheet | **Fixed** | [RT-12-restrict-http-url-schemes.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-12-restrict-http-url-schemes.md) |
| RT-13 | Medium | Unbounded file & Share Sheet IPC reads risk `OutOfMemoryError` | **Fixed** | [RT-13-bounded-file-and-ipc-reads.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-13-bounded-file-and-ipc-reads.md) |
| RT-14 | Medium | Concurrent job lifecycle races & unsynchronized/unrenewed `WakeLock` | **Fixed** | [RT-14-job-lifecycle-concurrency-and-wakelock.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-14-job-lifecycle-concurrency-and-wakelock.md) |
| RT-15 | Low | CRLF in `User-Agent` breaks HTTP downloads; global logger leaks logs | **Fixed** | [RT-15-ua-sanitization-and-log-isolation.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-15-ua-sanitization-and-log-isolation.md) |
| RT-16 | Low | Non-transactional per-URL DB inserts & sequential full-config probes | **Fixed** | [RT-16-transactional-batch-enqueue.md](file:///home/vaguescorpio/Antigravity%20Projects/Claude%20Code%20MCP%20App%20Token%20Saving/gallery-dl-android/redteam/fixes/RT-16-transactional-batch-enqueue.md) |
| RT-17 | Info | Cleartext HTTP traffic globally enabled (`usesCleartextTraffic="true"`) | **Deferred (User-Approved)** | — (Kept per user requirement for HTTP+HTTPS sites) |

---

## 4. How the Fixes Connect (Shared Root Causes)
1. **Desktop CLI engine embedded in a mobile sandbox (`RT-01`, `RT-02`, `RT-03`, `RT-09`, `RT-10`, `RT-11`, `RT-15`):** `gallery-dl` was built for trusted desktop CLI users with full filesystem, shell, and local-browser access. Consolidating a single strict/defensive config sanitizer (`_parse_and_sanitize_config`), HTTP(S)-only URL validator (`_validate_http_url`), realpath staging confinement, reserved credential key checks, thread-filtered logging, and `finally: config.clear()` in `android_bridge.py` closed seven distinct vulnerabilities at one unified boundary.
2. **Defense-in-depth across Kotlin and Python (`RT-01`, `RT-08`, `RT-10`, `RT-12`, `RT-15`):** Every security boundary is now enforced on **both** sides of the Chaquopy JNI bridge — canonical staging containment in Python & `GalleryRepository`, `http(s)` scheme allowlisting in `MainActivity`/`Formatters`/`android_bridge.py`, reserved site-name validation in `Formatters`/`GalleryDlViewModel`/`android_bridge.py`, log length/byte caps in `android_bridge.py`/`DownloadQueueService`/`GalleryDlDatabase`, and control-character stripping in `SettingsStore`/`android_bridge.py`.
3. **Secret hygiene across storage, backup, and memory (`RT-04`, `RT-05`, `RT-11`):** Passwords now fail closed in `CredentialCrypto`, `raw_config_json` is isolated in non-backed-up `gallery_dl_config_private.xml` with automatic migration, and Python global config is cleared immediately after every probe and job.
4. **Bounded resources & deterministic concurrency (`RT-06`, `RT-07`, `RT-08`, `RT-13`, `RT-14`, `RT-16`):** Eliminating quadratic string churn, unbounded stream reads, unbounded SQLite log blobs, FGS shutdown races, unsynchronized job mutations, and non-transactional batch inserts hardens the app against ANRs, OOMs, and state corruption under stress.

---

## 5. Verification & Test Results
All automated tests and red-team verification harnesses pass after applying all 16 fixes:

1. **Gradle Build & JUnit Suite (`./gradlew assembleDebug testDebugUnitTest --offline --no-daemon`):**
   - `BUILD SUCCESSFUL` — **8 / 8** tests in `FormattersTest` passed (including new regression tests for `RT-06` 100k-char linear timing, `RT-10` reserved credential keys, `RT-12` non-HTTP scheme rejection + HTTP-only compatibility, and `RT-13` `FileTooLargeException` bounded stream reading).
2. **Python Bridge Red-Team Suite (`python3.12 redteam/tests/test_python_bridge_redteam.py`):**
   - `P1_base_directory_and_traversal`: All 3 escape vectors blocked (`escaped_staging: false`).
   - `P2_dangerous_postprocessors`: `exec` / `python` rejected at validation (`valid: false`) and zero hooks wired (`exec_or_python_wired: false`).
   - `P3_config_type_confusion`: All malformed section/retries types rejected cleanly (`validate_valid: false`, zero `TypeError` at runtime).
   - `P4_credential_collision_and_retention`: Zero `TypeError` on colliding site name; `secret_retained_after_job: false`, `secret_retained_after_probe: false`.
   - `P5_non_http_schemes`: All 9 non-HTTP / `oauth:*` / `r:` / NUL-byte URLs rejected.
   - `P6_settings_edge_cases`: CRLF `User-Agent` sanitized and downloaded cleanly (`COMPLETED`); string `retries` sanitized cleanly (`COMPLETED`).
   - `P7_oauth_permanent_deadlock`: Returns immediately (`finished_before_cancel: true`, `lock_before: false`, `lock_after: false`).
   - `P8_aux_overrides_and_log_bounds`: `per_site_archive_escaped: false`, `part_directory_escaped: false`, `output_logfile_accepted: false`, `exceeds_android_2mb_cursor_window: false`.
3. **JVM `Formatters` Harness (`FormattersRedTeamHarness.java`):**
   - `K1` (`N = 100,000` trailing `)`): dropped from **9,623 ms** to **5 ms** (**1,925x speedup**).
   - `K2` (non-HTTP schemes): dropped from **5 accepted** to **0 accepted**.

---

## 6. Remaining Risks & Hardening Recommendations
- **Cleartext HTTP (`RT-17` — Deferred per User Requirement):** `usesCleartextTraffic="true"` remains enabled so both HTTP-only and HTTPS-only sites work. Consider surfacing a subtle warning in logs when cookies or site logins are active on a plain `http://` URL.
- **Plaintext `cookies.txt` on App-Private Storage:** Netscape cookie files remain stored in `files/cookies/` (protected by Android's `0700` app sandbox and excluded from cloud backup). Because upstream `gallery_dl` reads cookies via a filesystem path, keeping them in app-private storage is standard; if stronger at-rest protection is ever desired, encrypt them with `CredentialCrypto` and decrypt to a short-lived temp file only while a job runs (deleting in `finally:`).
- **Release Minification (`isMinifyEnabled = false`):** Release builds currently disable R8 shrinking/obfuscation to preserve Chaquopy reflection proxies; keep `app/proguard-rules.pro` maintained if R8 is enabled later.
- **Keep Dependencies Updated:** Periodically bump `requests`, Chaquopy, Coil, AndroidX, and the bundled `gallery_dl` extractors, and re-run both `redteam/tests/` harnesses after any upstream `gallery_dl` update to catch new config/postprocessor/extractor edge cases.
- **Note on Release APK:** The signed `v1.0.0` release APK on GitHub predates these red-team fixes; rebuild and publish `v1.0.1` (or `v1.1.0`) when you are ready to ship the hardened build.
