# Fix Log: RT-11 — Clear Plaintext Credentials from Global Python Config & Scope to Job

## Before Fix

### The Finding
In `app/src/main/python/android_bridge.py:125, 158-171, 353-379, 436-491`, neither `run_download_job()` nor `probe_url()` clears `gallery_dl.config._config` on exit, leaving all plaintext usernames and passwords resident in global process memory indefinitely. Additionally, `GalleryRepository.probeUrl()` and `enqueueUrls()` pass all decrypted credentials across JNI to `probe_url()` even though URL matching never authenticates.

### What Needs to Be Fixed
1. Clear `gallery_dl.config._config` inside a `finally:` block (under `_config_mutation_lock`) in both `run_download_job()` and `probe_url()` (when `probe_url` mutated config).
2. Stop passing credentials to `probe_url()` in `GalleryRepository.kt` and `GalleryDlEngine.kt` (pass `null`/`"{}"` and ignore `credentials_json` inside `probe_url()`).
3. In `run_download_job()`, only inject credentials into `config._config` when executing the download job, and clear `config._config` immediately after `dl_job.run()` finishes.

### How It Should Be Fixed & Why
Minimizing secret lifetime in Python global state reduces memory exposure to crash dumps, tracebacks, or unrelated threads, and removing credentials from `probe_url` eliminates unnecessary JNI serialization of passwords on every keystroke in the URL box.

---

## After Fix

### What Was Fixed
- `app/src/main/python/android_bridge.py`: Added `finally: config.clear()` (under `_config_mutation_lock`) in `run_download_job()`, `probe_url()`, and `probe_urls()`, and stopped loading `credentials_json` inside `probe_url()`.
- `app/src/main/kotlin/com/gallerydl/android/engine/GalleryDlEngine.kt` & `GalleryRepository.kt`: Removed the `credentials` parameter from `probeUrl()` so plaintext passwords are no longer serialized across JNI during URL probing.

Before (`android_bridge.py:356-360, 468`):
```python
_apply_configuration(config_json=config_json, cookies_path=cookies_path, credentials_json=credentials_json)
...
exit_code = dl_job.run()
# config._config never cleared!
```

After (`android_bridge.py`):
```python
# probe_url / probe_urls pass credentials_json=None and clear config in finally:
try:
    ...
    exit_code = dl_job.run()
finally:
    with _config_mutation_lock:
        config.clear()
```

### How It Was Fixed
Clearing `gallery_dl.config._config` immediately on exit inside a `finally:` block ensures plaintext credentials only reside in global Python config for the duration of an active download job, and omitting credentials from `probe_url()` eliminates unnecessary secret transfers while typing URLs.

### How It Relates to the Rest of the App
Reduces in-memory secret exposure across `DownloadScreen` (live URL probing), `GalleryRepository.enqueueUrls`, and `DownloadQueueService`.

### Test Result After Fix
Re-ran `python3.12 redteam/tests/test_python_bridge_redteam.py` (`P4_credential_collision_and_retention`):
- `secret_retained_after_job: false`
- `secret_retained_after_probe: false`
- `./gradlew assembleDebug testDebugUnitTest --offline --no-daemon`: `BUILD SUCCESSFUL`.
