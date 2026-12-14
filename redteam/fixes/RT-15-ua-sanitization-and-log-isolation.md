# Fix Log: RT-15 — Sanitize CRLF in User-Agent & Scope Python Log Handler to Worker Thread

## Before Fix

### The Finding
1. `SettingsScreen.kt:447-468` and `android_bridge.py:154-155` trim `userAgent` without stripping embedded `\r`, `\n`, or control characters; a multi-line User-Agent causes `urllib3`/`requests` to fail every HTTP download with `InvalidHeader` (exit code 4).
2. `android_bridge.py:412-415` attaches `_BridgeLogHandler` to Python's global root logger without filtering by thread, so warnings emitted by concurrent `probe_url()` calls leak into the running job's log stream.

### What Needs to Be Fixed
1. Strip `\r`, `\n`, and ASCII control characters (`\x00-\x1f`, `\x7f`) from `user_agent` (and `rate_limit`) in both `android_bridge.py:_apply_configuration()` and `SettingsScreen.kt` / `SettingsStore.kt`.
2. Record the worker thread ID (`threading.get_ident()`) in `_BridgeLogHandler` and ignore log records emitted by other threads.

### How It Should Be Fixed & Why
Filtering `_BridgeLogHandler` by `record.thread == self._thread_id` isolates job logs cleanly without altering upstream `gallery_dl`'s logger hierarchy, and stripping control chars from HTTP header values prevents header injection / `InvalidHeader` failures.

---

## After Fix

### What Was Fixed
- `app/src/main/python/android_bridge.py`: Added `_sanitize_header_value()` stripping `[\x00-\x1f\x7f]` (including `\r` and `\n`) from `user_agent` and `rate_limit` in `_apply_configuration()`, and added `thread_id=threading.get_ident()` filtering to `_BridgeLogHandler.emit()`.
- `app/src/main/kotlin/com/gallerydl/android/data/SettingsStore.kt`: Added `sanitizeHeader()` stripping ASCII control characters from `userAgent` and `rateLimit` on both load and `update()`.

Before (`android_bridge.py:154-155, 187-195`):
```python
if user_agent and user_agent.strip():
    config.set(("extractor",), "user-agent", user_agent.strip())
...
def emit(self, record: logging.LogRecord) -> None:
    if self._listener is None:
        return
```

After (`android_bridge.py`):
```python
clean_ua = _sanitize_header_value(user_agent)
if clean_ua:
    config.set(("extractor",), "user-agent", clean_ua)
...
def emit(self, record: logging.LogRecord) -> None:
    if self._listener is None:
        return
    if self._thread_id is not None and record.thread != self._thread_id:
        return
```

### How It Was Fixed
Stripping CR/LF and control characters at both Kotlin persistence and Python bridge layers prevents `urllib3`/`requests` `InvalidHeader` failures, while filtering `_BridgeLogHandler` by worker thread ID isolates job logs from concurrent `probe_url()` calls.

### How It Relates to the Rest of the App
Protects `SettingsScreen` network settings (`User-Agent` / `Rate Limit`) and `QueueScreen` per-job console logs.

### Test Result After Fix
Re-ran `python3.12 redteam/tests/test_python_bridge_redteam.py` (`P6_settings_edge_cases`, `crlf_user_agent`):
- Before: `status: "FAILED"`, `failed: 1`, `InvalidHeader` warning.
- After: `status: "COMPLETED"`, `downloaded: 1`, `failed: 0`.
- `./gradlew assembleDebug testDebugUnitTest --offline --no-daemon`: `BUILD SUCCESSFUL`.
