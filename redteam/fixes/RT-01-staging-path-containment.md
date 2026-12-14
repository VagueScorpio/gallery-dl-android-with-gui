# Fix Log: RT-01 — Enforce `staging_dir` Path Containment & Strip Override Keys

## Before Fix

### The Finding
In `app/src/main/python/android_bridge.py:128-147`, `_apply_configuration()` merges raw user `gallery-dl.conf` JSON into `gallery_dl.config._config` and only sets `("extractor", "base-directory")` and `("extractor", "archive")`. Because `gallery_dl.config.interpolate()` gives top-level keys (`{"base-directory": ...}`) and per-site keys (`{"extractor": {"directlink": {"base-directory": ...}}}`) higher priority, and `"path-subl": {}` disables `..` sanitization, a pasted config can write downloaded files, archives, `.part` files, and logfiles anywhere writable by the app UID. On the Kotlin side, `GalleryRepository.recordDownloadedFile()` and `deleteMedia()` accept any `filePath` without checking canonical containment inside `settingsStore.stagingRootDir`.

### What Needs to Be Fixed
1. Strip/reject app-managed filesystem keys (`base-directory`, `archive`, `cookies`, `cookies-update`, `part-directory`, `path-subl`, `path-restrict`, `logfile`, `unsupportedfile`, `errorfile`, `subconfigs`, `config-map`) at every nesting level of user `config_json` in both `validate_config_json()` and `_apply_configuration()`.
2. Enforce canonical containment (`os.path.realpath(path)` inside `os.path.realpath(staging_dir)`) inside `_AndroidDownloadJob` / `_AndroidOutput` so no file write or callback can escape `staging_dir`.
3. Enforce canonical containment (`file.canonicalPath` inside `settingsStore.stagingRootDir.canonicalPath`) in `GalleryRepository.recordDownloadedFile()` and `GalleryRepository.deleteMedia()`.

### How It Should Be Fixed & Why
Recursively inspecting and rejecting forbidden keys in one shared sanitizer guarantees both the Settings editor (`validate_config_json`) and runtime execution (`_apply_configuration`) enforce identical boundaries regardless of top-level vs per-site nesting. Adding a canonical realpath check at both the Python `_AndroidDownloadJob` / `_AndroidOutput` layer and the Kotlin `GalleryRepository` layer provides defense-in-depth against path traversal or symlinks even if an upstream extractor constructs an unexpected path.

---

## After Fix

### What Was Fixed
- `app/src/main/python/android_bridge.py`: Added `_FORBIDDEN_PATH_KEYS` (15 path/sandbox keys stripped recursively at every nesting level by `_sanitize_config_node`), `_is_path_within_dir()`, and runtime realpath containment guards in `_AndroidDownloadJob.handle_directory()` and `_AndroidOutput.start()` / `success()`.
- `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt`: Added `isPathInsideStaging(file)` canonical path verification in `recordDownloadedFile()` and `deleteMedia()`.

Before (`android_bridge.py:128-137`):
```python
if config_json and config_json.strip():
    parsed = json.loads(config_json)
    util.combine_dict(config._config, parsed)
if staging_dir:
    config.set(("extractor",), "base-directory", staging_dir)
```

After (`android_bridge.py`):
```python
if config_json and config_json.strip():
    sanitized = _parse_and_sanitize_config(config_json, strict=False)
    util.combine_dict(config._config, sanitized)
# Plus realpath confinement in _AndroidDownloadJob.handle_directory and _AndroidOutput
```

### How It Was Fixed
Any user config key in `_FORBIDDEN_PATH_KEYS` (`base-directory`, `archive`, `cookies`, `cookies-update`, `part-directory`, `path-subl`, `path-restrict`, `path-remove`, `logfile`, `unsupportedfile`, `errorfile`, `subconfigs`, `config-map`, `config-file`) is rejected in `validate_config_json()` and stripped at runtime in `_apply_configuration()`. Defense-in-depth `os.path.realpath` containment in `_AndroidDownloadJob` / `_AndroidOutput` blocks literal `..` directory traversal even if configured via `"directory": ["..", "..."]`, and Kotlin `GalleryRepository` refuses to record or delete any file outside `stagingRootDir.canonicalPath`.

### How It Relates to the Rest of the App
Protects `GalleryDlDatabase` (`gallery_dl_android.db`), `SettingsStore` XML files, and `files/cookies/` from being overwritten or deleted via crafted `gallery-dl.conf` files, and ensures `GalleryScreen`'s `FileProvider` only ever shares files legitimately inside `files/downloads/`.

### Test Result After Fix
Re-ran `python3.12 redteam/tests/test_python_bridge_redteam.py` (`P1_base_directory_and_traversal` and `P8_aux_overrides_and_log_bounds`):
- `top_level_base_dir_escape`: `escaped_staging: false` (wrote inside `staging_a/directlink/...`)
- `per_site_base_dir_escape`: `escaped_staging: false` (wrote inside `staging_b/directlink/...`)
- `directory_dotdot_escape`: `escaped_staging: false`, `written_paths: []` (`Blocked directory outside staging root`)
- `per_site_archive_escaped: false`, `part_directory_escaped: false`, `output_logfile_accepted: false`.
- `./gradlew assembleDebug testDebugUnitTest --offline --no-daemon`: `BUILD SUCCESSFUL`.
