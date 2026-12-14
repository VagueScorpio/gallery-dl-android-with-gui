# Fix Log: RT-10 — Prevent Site Login Key Collision with Scalar Extractor Options

## Before Fix

### The Finding
In `app/src/main/python/android_bridge.py:158-171`, `_apply_configuration()` runs `config.set(("extractor", site_key), "username", username)`. If a user saves a Site Login whose `site` matches any scalar option under `extractor` (e.g., `"filename"`, `"sleep-request"`, `"retries"`, `"base-directory"`, `"archive"`, `"cookies"`, `"user-agent"`), `config.set` attempts dict item assignment on a string/number and crashes every `probe_url()` and `run_download_job()` with `TypeError`.

### What Needs to Be Fixed
1. In `android_bridge.py:_apply_configuration()`, skip any credential whose `site_key` is invalid, reserved (matches a global scalar extractor option), or already holds a non-dict value in `config._config["extractor"]`.
2. In `GalleryDlViewModel.saveCredential()`, validate the site name format (`[a-z0-9][a-z0-9._-]{0,63}`) and reject reserved option names with a clear snackbar error before saving to SQLite.

### How It Should Be Fixed & Why
Validating at UI entry gives immediate user feedback while the defensive `isinstance(..., dict)` check in `_apply_configuration()` ensures no existing or imported credential row can ever crash the Python config loader.

---

## After Fix

### What Was Fixed
- `app/src/main/python/android_bridge.py`: Added `_SITE_KEY_RE` and `_RESERVED_EXTRACTOR_KEYS`, plus an `existing is not None and not isinstance(existing, dict)` guard before `config.set(("extractor", site_key), ...)` in `_apply_configuration()`.
- `app/src/main/kotlin/com/gallerydl/android/util/Formatters.kt`: Added `isValidCredentialSiteName()` matching the same regex and reserved extractor key set.
- `app/src/main/kotlin/com/gallerydl/android/data/GalleryRepository.kt` & `GalleryDlViewModel.kt`: Reject invalid or reserved site names before saving to SQLite and display an error snackbar.
- `app/src/test/kotlin/com/gallerydl/android/FormattersTest.kt`: Added `isValidCredentialSiteName_blocksReservedExtractorKeys` unit test.

Before (`android_bridge.py:164-170`):
```python
site_key = site.strip().lower()
...
config.set(("extractor", site_key), "username", username)
```

After (`android_bridge.py`):
```python
site_key = str(site).strip().lower()
if not _SITE_KEY_RE.match(site_key) or site_key in _RESERVED_EXTRACTOR_KEYS:
    continue
existing = extractor_section.get(site_key)
if existing is not None and not isinstance(existing, dict):
    continue
```

### How It Was Fixed
Blocking reserved scalar extractor option names (`filename`, `sleep-request`, `retries`, `base-directory`, etc.) in both Kotlin UI validation and Python `_apply_configuration()` guarantees a site login entry can never collide with a scalar node inside `config._config["extractor"]`.

### How It Relates to the Rest of the App
Protects `SettingsScreen`'s `AddCredentialDialog` -> `GalleryDlViewModel.saveCredential` -> `GalleryRepository.saveCredential` -> `android_bridge._apply_configuration`.

### Test Result After Fix
- Re-ran `python3.12 redteam/tests/test_python_bridge_redteam.py` (`P4_credential_collision_and_retention`): `site_key_collision_probe_error: ""` (zero `TypeError`).
- `./gradlew testDebugUnitTest --offline --no-daemon`: `isValidCredentialSiteName_blocksReservedExtractorKeys` PASSED.
