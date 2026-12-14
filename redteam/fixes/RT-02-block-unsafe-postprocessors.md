# Fix Log: RT-02 — Block Unsafe Postprocessors & Dynamic Eval Keys in `gallery-dl.conf`

## Before Fix

### The Finding
In `app/src/main/python/android_bridge.py:128-133, 382-393`, `validate_config_json()` and `_apply_configuration()` accept arbitrary `gallery-dl.conf` objects without blocking `exec` (subprocess execution) or `python` (arbitrary Python callable execution) postprocessors, `actions`, `keywords-eval`, or Python-eval format specifiers (`\fE`, `\fM`, `\fF`).

### What Needs to Be Fixed
1. Reject `exec`, `python`, and `actions` postprocessor definitions wherever `postprocessor` / `postprocessors` appear (top-level, `extractor`, or per-site), whether configured as dicts, lists of dicts, or named references.
2. Reject `actions`, `keywords-eval`, and filter keys that compile arbitrary Python expressions (`filter`, `image-filter`, `chapter-filter`, `post-filter`, `whitelist-filter`) or unsafe `\fE` / `\fM` / `\fF` format strings in user configs.
3. Return clear, actionable validation errors in `validate_config_json()` and strip/reject any unsafe keys defensively inside `_apply_configuration()` in case an already-saved legacy config contains them.

### How It Should Be Fixed & Why
Sharing a single recursive validator/sanitizer between `validate_config_json()` and `_apply_configuration()` ensures users get immediate feedback in Settings when pasting unsafe configs while guaranteeing that even previously saved configs cannot wire up `ExecPP`, `PythonPP`, or `eval`-based hooks at runtime. Benign postprocessors (such as `metadata`, `mtime`, `zip`, `classify`, `rename`, `hash`, `compare`, `directory`) continue to work normally.

---

## After Fix

### What Was Fixed
- `app/src/main/python/android_bridge.py`: Added `_FORBIDDEN_POSTPROCESSORS` (`exec`, `python`, `actions`), `_FORBIDDEN_EXEC_KEYS` (`actions`, `keywords-eval`, `filter`, `image-filter`, `chapter-filter`, `post-filter`, `whitelist-filter`, `blacklist-filter`, `skip-filter`), `_contains_eval_format()` (blocks `\f` / `\x0c` dynamic Python-eval formatters), and `_sanitize_postprocessors_value()`.

Before (`android_bridge.py:388-391`):
```python
parsed = json.loads(text)
if not isinstance(parsed, dict):
    return json.dumps({"valid": False, "error": "Root JSON value must be an object { ... }"})
return json.dumps({"valid": True, "formatted": json.dumps(parsed, indent=2)})
```

After (`android_bridge.py`):
```python
sanitized = _parse_and_sanitize_config(text, strict=True)
return json.dumps({"valid": True, "formatted": json.dumps(sanitized, indent=2)})
```

### How It Was Fixed
Both `validate_config_json()` (strict error reporting for the Settings editor) and `_apply_configuration()` (non-strict runtime stripping for backward compatibility) pass the parsed JSON through `_parse_and_sanitize_config()`, preventing `ExecPP`, `PythonPP`, `actions`, `eval`-based filters, and `\fE`/`\fM`/`\fF` format strings from ever reaching `gallery_dl.config._config`.

### How It Relates to the Rest of the App
Safeguards `SettingsScreen`'s `gallery-dl.conf` editor (`GalleryDlViewModel.validateAndFormatConfig` / `saveRawConfig`) and `DownloadQueueService` execution against community config snippets containing shell or Python execution hooks, while preserving safe postprocessors (`metadata`, `mtime`, `zip`, `rename`, etc.).

### Test Result After Fix
Re-ran `python3.12 redteam/tests/test_python_bridge_redteam.py` (`P2_dangerous_postprocessors`):
- `validate_config_json`: `{"valid": false, "error": "Unsafe postprocessor 'exec' is blocked on Android (root.extractor.postprocessors[0])"}`
- `registered_postprocessor_hooks`: `{}`
- `exec_or_python_wired`: `false`
