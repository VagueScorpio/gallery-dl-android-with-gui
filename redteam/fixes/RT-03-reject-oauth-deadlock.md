# Fix Log: RT-03 — Reject Interactive `oauth:*` & Non-HTTP(S) URLs in Python Bridge

## Before Fix

### The Finding
In `app/src/main/python/android_bridge.py:361, 450-469`, `probe_url()` and `run_download_job()` pass arbitrary strings straight to `extractor.find()`, which matches interactive desktop CLI OAuth helpers (`oauth:reddit`, `oauth:flickr`, `oauth:deviantart`, `oauth:mastodon:...`). Running an `oauth:*` job binds `localhost:6414` and blocks forever in `socket.accept()` while holding `_job_run_lock`, ignoring `cancel_job()` and permanently deadlocking the entire download queue.

### What Needs to Be Fixed
1. Validate URLs in both `probe_url()` and `run_download_job()`: require `http://` or `https://` scheme and reject NUL/control characters and excessive lengths.
2. Additionally reject any matched extractor whose `category == "oauth"` (or `recursive` / non-HTTP helper if reached indirectly) before instantiating `_AndroidDownloadJob`, returning a clear message pointing the user to Cookies Manager / Site Logins.

### How It Should Be Fixed & Why
Enforcing an explicit `http://`/`https://` allowlist plus an `extr.category == "oauth"` guard in `android_bridge.py` closes the deadlock completely at the Python boundary regardless of how a URL enters the queue (UI input, Share Sheet, batch import, or persisted DB rows).

---

## After Fix

### What Was Fixed
- `app/src/main/python/android_bridge.py`: Added `_validate_http_url()` requiring `http://` or `https://` scheme, non-empty host, max 8,192 chars, and no control characters, plus an explicit `extr.category == "oauth"` guard in both `_probe_single_locked()` and `run_download_job()`.

Before (`android_bridge.py:450`):
```python
extr = extractor.find(url.strip())
if extr is None:
    return _result_payload("FAILED", f"No gallery-dl extractor found for URL: {url}")
```

After (`android_bridge.py`):
```python
cleaned_url, url_err = _validate_http_url(url)
if url_err is not None or cleaned_url is None:
    return _result_payload("FAILED", url_err or "Invalid URL")
...
if extr.category == "oauth":
    return _result_payload("FAILED", "Interactive desktop OAuth extractors are unsupported on Android; use Cookies Manager or Site Logins.")
```

### How It Was Fixed
Rejecting non-HTTP(S) schemes before `extractor.find()` and guarding `extr.category == "oauth"` ensures `OAuthBase.recv()` (which blocks indefinitely on `socket.accept()` without timeout) can never be invoked on Android.

### How It Relates to the Rest of the App
Protects `DownloadQueueService` and Python's `_job_run_lock` from permanent queue deadlocks and complements the Kotlin scheme filter in `Formatters.kt` and `MainActivity.kt` (`RT-12`).

### Test Result After Fix
Re-ran `python3.12 redteam/tests/test_python_bridge_redteam.py` (`P5_non_http_schemes` and `P7_oauth_permanent_deadlock`):
- `probe_url("oauth:reddit")` & `probe_url("oauth:flickr")`: `supported: false` (`Unsupported URL scheme 'oauth'`).
- `P7_oauth_permanent_deadlock`: `finished_before_cancel: true`, `lock_before: false`, `lock_after: false` (returns immediately in `FAILED` without ever blocking `_job_run_lock`).
