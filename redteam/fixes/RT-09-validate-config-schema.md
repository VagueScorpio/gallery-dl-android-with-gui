# Fix Log: RT-09 — Validate `gallery-dl.conf` Schema Types, Nesting Depth & Size

## Before Fix

### The Finding
In `app/src/main/python/android_bridge.py:128-181, 382-393`, `validate_config_json()` only checks `isinstance(parsed, dict)`. Malformed section types like `{"extractor": "oops"}`, `{"downloader": 42}`, `{"output": []}`, or `{"downloader": {"retries": "bad"}}` pass validation with `valid: true`, then crash every subsequent `probe_url()` and `run_download_job()` with `TypeError`.

### What Needs to Be Fixed
1. Enforce a max raw JSON size (256 KB) and max nesting depth (32) before/during config validation and loading.
2. Verify that known top-level sections (`extractor`, `downloader`, `output`, `postprocessor`, `cache`, `netrc`) are JSON objects (`dict`) when present.
3. Verify that `retries` (under `extractor` or `downloader` or per-site sub-dicts) is a non-boolean integer (or valid numeric value) and coerce/drop invalid types safely inside `_apply_configuration()` so a legacy saved config cannot break all probes and downloads.

### How It Should Be Fixed & Why
Running the same schema validator in `validate_config_json()` (strict rejection with clear error message) and `_apply_configuration()` (defensive enforcement + safe defaults) guarantees Settings never saves a broken config and runtime never crashes with `TypeError`.

---

## After Fix

### What Was Fixed
- `app/src/main/python/android_bridge.py`: Added `_MAX_CONFIG_BYTES` (256 KB), `_MAX_CONFIG_DEPTH` (32), `_check_depth()`, `_TOP_LEVEL_DICT_SECTIONS` type checking, non-boolean integer `retries` validation, and runtime section dict enforcement in `_parse_and_sanitize_config()` and `_apply_configuration()`.

Before (`android_bridge.py:388-391`):
```python
parsed = json.loads(text)
if not isinstance(parsed, dict):
    return json.dumps({"valid": False, "error": "Root JSON value must be an object { ... }"})
```

After (`android_bridge.py`):
```python
sanitized = _parse_and_sanitize_config(text, strict=True)
# Enforces size <= 256 KB, nesting depth <= 32, top-level sections are dicts, retries is int >= 0
```

### How It Was Fixed
Strict validation in `validate_config_json()` catches malformed section types (`"extractor": "oops"`, `"downloader": 42`, `"output": []`, `"retries": "bad"`) before Settings can save them, while non-strict runtime sanitization in `_apply_configuration()` drops invalid sections/types defensively so legacy saved configs never crash with `TypeError`.

### How It Relates to the Rest of the App
Protects `SettingsScreen`'s config editor (`GalleryDlViewModel.validateAndFormatConfig`, `saveRawConfig`), `probe_url`, `probe_urls`, and `run_download_job`.

### Test Result After Fix
Re-ran `python3.12 redteam/tests/test_python_bridge_redteam.py` (`P3_config_type_confusion` and `P6_settings_edge_cases`):
- `extractor_is_str`, `downloader_is_int`, `output_is_list`, `retries_is_str_in_downloader`: ALL rejected by `validate_config_json` (`validate_valid: false`) with clear messages, AND zero `TypeError` crashes in `probe_url` or `run_download_job` (`downloader_retries_string` downloaded cleanly with `COMPLETED`, `errors: []`).
