"""Android Chaquopy bridge for the bundled gallery-dl engine.

Exposes clean, thread-safe entrypoints callable from Kotlin via Chaquopy:
- get_engine_info() -> JSON metadata (version, python version, supported sites)
- probe_url(url, config_json, cookies_path, credentials_json) -> JSON extractor match
- probe_urls(urls_json, config_json) -> JSON map of url -> extractor match
- validate_config_json(raw_json) -> JSON validation result
- run_download_job(...) -> executes a DownloadJob with live progress, logging, pause & cancel
- pause_job(job_id) / resume_job(job_id) / cancel_job(job_id)
"""

from __future__ import annotations

import json
import logging
import os
import re
import sys
import threading
import time
import traceback
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import urlsplit

from gallery_dl import config, exception, extractor, job, output, util, version


# Security and stability limits
_MAX_CONFIG_BYTES = 262_144  # 256 KB
_MAX_CONFIG_DEPTH = 32
_MAX_URL_LENGTH = 8_192
_MAX_LOG_ENTRY_CHARS = 2_048

_SITE_KEY_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{0,63}$")
_CONTROL_CHARS_RE = re.compile(r"[\x00-\x1f\x7f]")

_TOP_LEVEL_DICT_SECTIONS = frozenset({
    "extractor",
    "downloader",
    "output",
    "postprocessor",
    "cache",
    "netrc",
})

# App-managed filesystem/sandbox keys that user configs must not override
_FORBIDDEN_PATH_KEYS = frozenset({
    "base-directory",
    "archive",
    "archive-pragma",
    "cookies",
    "cookies-update",
    "part-directory",
    "path-subl",
    "path-restrict",
    "path-remove",
    "logfile",
    "unsupportedfile",
    "errorfile",
    "subconfigs",
    "config-map",
    "config-file",
})

# Keys that evaluate arbitrary Python expressions or execute actions
_FORBIDDEN_EXEC_KEYS = frozenset({
    "actions",
    "keywords-eval",
    "filter",
    "image-filter",
    "chapter-filter",
    "post-filter",
    "whitelist-filter",
    "blacklist-filter",
    "skip-filter",
})

_FORBIDDEN_POSTPROCESSORS = frozenset({
    "exec",
    "python",
    "actions",
})

# Scalar extractor options that must never be overwritten by a site credential entry
_RESERVED_EXTRACTOR_KEYS = frozenset({
    "archive",
    "archive-event",
    "archive-format",
    "archive-mode",
    "archive-pragma",
    "archive-prefix",
    "archive-reuse",
    "archive-table",
    "base-directory",
    "browser",
    "category-transfer",
    "children",
    "config-map",
    "cookies",
    "cookies-update",
    "directory",
    "download",
    "extension-map",
    "fallback",
    "filename",
    "headers",
    "http-metadata",
    "keywords",
    "keywords-default",
    "keywords-eval",
    "keywords-global",
    "metadata-extractor",
    "metadata-http",
    "metadata-parent",
    "metadata-path",
    "metadata-url",
    "metadata-version",
    "parent",
    "parent-directory",
    "parent-metadata",
    "parent-session",
    "parent-skip",
    "path-convert",
    "path-extended",
    "path-remove",
    "path-replace",
    "path-restrict",
    "path-strip",
    "path-sub",
    "path-subl",
    "postprocessors",
    "proxy",
    "retries",
    "retry-codes",
    "skip",
    "sleep",
    "sleep-429",
    "sleep-extractor",
    "sleep-request",
    "sleep-retries",
    "sleep-skip",
    "timeout",
    "user-agent",
    "verify",
})


class JobCancelledError(exception.TerminateExtraction):
    """Raised when the user cancels a running download job."""


class JobControl:
    """Cooperative pause/resume/cancel controller for a running job."""

    def __init__(self) -> None:
        self.cancel_event = threading.Event()
        self.pause_event = threading.Event()
        self.pause_event.set()  # set == running, cleared == paused

    def pause(self) -> None:
        self.pause_event.clear()

    def resume(self) -> None:
        self.pause_event.set()

    def cancel(self) -> None:
        self.cancel_event.set()
        self.pause_event.set()  # unblock if currently paused

    def check(self) -> None:
        if self.cancel_event.is_set():
            raise JobCancelledError("Cancelled by user")
        while not self.pause_event.is_set():
            if self.cancel_event.is_set():
                raise JobCancelledError("Cancelled by user")
            self.pause_event.wait(timeout=0.25)


_controls_lock = threading.Lock()
_job_controls: Dict[str, JobControl] = {}
_job_run_lock = threading.Lock()
_config_mutation_lock = threading.Lock()
_logging_lock = threading.Lock()
_logging_initialized = False


def _ensure_logging() -> None:
    global _logging_initialized
    with _logging_lock:
        if not _logging_initialized:
            try:
                output.initialize_logging(logging.INFO)
            except Exception:
                pass
            _logging_initialized = True


def _truncate_log(msg: str, limit: int = _MAX_LOG_ENTRY_CHARS) -> str:
    if len(msg) <= limit:
        return msg
    return msg[: limit - 16] + "... [truncated]"


def _sanitize_header_value(raw: Optional[str]) -> str:
    if not raw:
        return ""
    return _CONTROL_CHARS_RE.sub("", raw).strip()


def _validate_http_url(raw_url: Any) -> Tuple[Optional[str], Optional[str]]:
    """Validate that a URL is a clean http:// or https:// URL without control characters."""
    if not isinstance(raw_url, str):
        return None, "URL must be a string"
    cleaned = raw_url.strip()
    if not cleaned:
        return None, "Empty URL"
    if len(cleaned) > _MAX_URL_LENGTH:
        return None, f"URL exceeds maximum length ({_MAX_URL_LENGTH} chars)"
    if _CONTROL_CHARS_RE.search(cleaned):
        return None, "URL contains illegal control characters"
    parsed = urlsplit(cleaned)
    scheme = parsed.scheme.lower()
    if scheme not in ("http", "https"):
        return None, f"Unsupported URL scheme '{scheme or 'none'}' (only http:// and https:// are allowed)"
    if not parsed.netloc:
        return None, "URL is missing a host name"
    return cleaned, None


def _is_path_within_dir(target_path: str, base_dir: str) -> bool:
    if not target_path or not base_dir:
        return False
    real_base = os.path.realpath(base_dir)
    real_target = os.path.realpath(target_path)
    return real_target == real_base or real_target.startswith(real_base + os.sep)


def _check_depth(obj: Any, depth: int = 0) -> None:
    if depth > _MAX_CONFIG_DEPTH:
        raise ValueError(f"Configuration JSON nesting exceeds maximum depth ({_MAX_CONFIG_DEPTH})")
    if isinstance(obj, dict):
        for v in obj.values():
            _check_depth(v, depth + 1)
    elif isinstance(obj, list):
        for item in obj:
            _check_depth(item, depth + 1)


def _contains_eval_format(val: Any) -> bool:
    """Detect gallery-dl special form-feed formatters (\\fE, \\fM, \\fF, etc.)."""
    if isinstance(val, str):
        return "\x0c" in val
    if isinstance(val, list):
        return any(_contains_eval_format(item) for item in val)
    if isinstance(val, dict):
        return any(_contains_eval_format(v) for v in val.values())
    return False


def _sanitize_postprocessors_value(
    value: Any,
    strict: bool,
    path_label: str,
) -> Any:
    """Validate or strip forbidden postprocessors (exec, python, actions)."""
    if isinstance(value, str):
        if value.strip().lower() in _FORBIDDEN_POSTPROCESSORS:
            if strict:
                raise ValueError(f"Unsafe postprocessor '{value}' is blocked on Android ({path_label})")
            return None
        return value

    if isinstance(value, list):
        cleaned_list = []
        for idx, item in enumerate(value):
            sanitized = _sanitize_postprocessors_value(item, strict, f"{path_label}[{idx}]")
            if sanitized is not None:
                cleaned_list.append(sanitized)
        return cleaned_list

    if isinstance(value, dict):
        pp_name = value.get("name")
        if isinstance(pp_name, str) and pp_name.strip().lower() in _FORBIDDEN_POSTPROCESSORS:
            if strict:
                raise ValueError(f"Unsafe postprocessor '{pp_name}' is blocked on Android ({path_label})")
            return None
        # Named postprocessor map (top-level "postprocessor": {"myname": {"name": "exec", ...}})
        cleaned_dict: Dict[str, Any] = {}
        for k, v in value.items():
            k_lower = str(k).strip().lower()
            if k_lower in _FORBIDDEN_POSTPROCESSORS:
                if strict:
                    raise ValueError(f"Unsafe postprocessor '{k}' is blocked on Android ({path_label}.{k})")
                continue
            if isinstance(v, dict):
                sub_name = v.get("name")
                if isinstance(sub_name, str) and sub_name.strip().lower() in _FORBIDDEN_POSTPROCESSORS:
                    if strict:
                        raise ValueError(
                            f"Unsafe postprocessor '{sub_name}' is blocked on Android ({path_label}.{k})"
                        )
                    continue
                cleaned_dict[k] = _sanitize_config_node(v, strict, f"{path_label}.{k}")
            else:
                if _contains_eval_format(v):
                    if strict:
                        raise ValueError(
                            f"Dynamic format expressions (\\f...) are blocked on Android ({path_label}.{k})"
                        )
                    continue
                cleaned_dict[k] = v
        return cleaned_dict

    return value


def _sanitize_config_node(node: Dict[str, Any], strict: bool, path_label: str) -> Dict[str, Any]:
    """Recursively validate/strip unsafe path, exec, and malformed keys from a config dict."""
    cleaned: Dict[str, Any] = {}
    for raw_key, value in node.items():
        key = str(raw_key)
        key_lower = key.strip().lower()

        if key_lower in _FORBIDDEN_PATH_KEYS:
            if strict:
                raise ValueError(
                    f"Option '{key}' is managed by the Android app and cannot be overridden ({path_label})"
                )
            continue

        if key_lower in _FORBIDDEN_EXEC_KEYS:
            if strict:
                raise ValueError(
                    f"Unsafe option '{key}' is disabled on Android ({path_label})"
                )
            continue

        if key_lower in ("postprocessor", "postprocessors"):
            sanitized_pp = _sanitize_postprocessors_value(value, strict, f"{path_label}.{key}")
            if sanitized_pp is not None:
                cleaned[key] = sanitized_pp
            continue

        if key_lower == "retries":
            if isinstance(value, bool) or not isinstance(value, int) or value < 0:
                if strict:
                    raise ValueError(f"Option '{path_label}.{key}' must be a non-negative integer")
                continue
            cleaned[key] = min(value, 50)
            continue

        if isinstance(value, dict):
            cleaned[key] = _sanitize_config_node(value, strict, f"{path_label}.{key}")
        elif isinstance(value, list):
            if _contains_eval_format(value):
                if strict:
                    raise ValueError(
                        f"Dynamic format expressions (\\f...) are blocked on Android ({path_label}.{key})"
                    )
                continue
            cleaned_items: List[Any] = []
            for idx, item in enumerate(value):
                if isinstance(item, dict):
                    cleaned_items.append(_sanitize_config_node(item, strict, f"{path_label}.{key}[{idx}]"))
                else:
                    cleaned_items.append(item)
            cleaned[key] = cleaned_items
        else:
            if _contains_eval_format(value):
                if strict:
                    raise ValueError(
                        f"Dynamic format expressions (\\f...) are blocked on Android ({path_label}.{key})"
                    )
                continue
            cleaned[key] = value
    return cleaned


def _parse_and_sanitize_config(raw_json: str, strict: bool) -> Dict[str, Any]:
    """Parse raw JSON config and enforce schema, depth, size, and security constraints."""
    if len(raw_json.encode("utf-8", errors="replace")) > _MAX_CONFIG_BYTES:
        raise ValueError(f"gallery-dl.conf exceeds maximum size ({_MAX_CONFIG_BYTES // 1024} KB)")

    try:
        parsed = json.loads(raw_json)
    except RecursionError as exc:
        raise ValueError("Configuration JSON nesting is too deep") from exc

    if not isinstance(parsed, dict):
        raise ValueError("Root JSON value must be an object { ... }")

    _check_depth(parsed)

    # Validate top-level section types before recursive sanitization
    normalized_root: Dict[str, Any] = {}
    for k, v in parsed.items():
        if k in _TOP_LEVEL_DICT_SECTIONS:
            if v is None:
                continue
            if not isinstance(v, dict):
                if strict:
                    raise ValueError(f"Top-level '{k}' must be a JSON object {{ ... }}")
                continue
        normalized_root[k] = v

    return _sanitize_config_node(normalized_root, strict=strict, path_label="root")


def _register_control(job_id: str) -> JobControl:
    ctrl = JobControl()
    with _controls_lock:
        _job_controls[job_id] = ctrl
    return ctrl


def _unregister_control(job_id: str) -> None:
    with _controls_lock:
        _job_controls.pop(job_id, None)


def pause_job(job_id: str) -> bool:
    with _controls_lock:
        ctrl = _job_controls.get(job_id)
    if ctrl is None:
        return False
    ctrl.pause()
    return True


def resume_job(job_id: str) -> bool:
    with _controls_lock:
        ctrl = _job_controls.get(job_id)
    if ctrl is None:
        return False
    ctrl.resume()
    return True


def cancel_job(job_id: str) -> bool:
    with _controls_lock:
        ctrl = _job_controls.get(job_id)
    if ctrl is None:
        return False
    ctrl.cancel()
    return True


def _apply_configuration(
    staging_dir: Optional[str] = None,
    archive_path: Optional[str] = None,
    config_json: Optional[str] = None,
    cookies_path: Optional[str] = None,
    credentials_json: Optional[str] = None,
    rate_limit: Optional[str] = None,
    retries: int = 4,
    user_agent: Optional[str] = None,
) -> None:
    """Reset and populate gallery_dl global config for a single execution."""
    config.clear()

    # 1. Parse and sanitize user's raw gallery-dl.conf JSON first (non-strict at runtime
    #    so legacy saved configs with stripped keys do not brick downloads)
    if config_json and config_json.strip():
        sanitized = _parse_and_sanitize_config(config_json, strict=False)
        util.combine_dict(config._config, sanitized)

    # Guarantee top-level section dicts exist and are dicts
    for section in ("extractor", "downloader", "output"):
        if not isinstance(config._config.get(section), dict):
            config._config[section] = {}

    # 2. Enforce app-managed paths & Android-friendly defaults
    if staging_dir:
        os.makedirs(staging_dir, exist_ok=True)
        config.set(("extractor",), "base-directory", staging_dir)

    if archive_path:
        archive_parent = os.path.dirname(archive_path)
        if archive_parent:
            os.makedirs(archive_parent, exist_ok=True)
        config.set(("extractor",), "archive", archive_path)

    if cookies_path and os.path.isfile(cookies_path):
        config.set(("extractor",), "cookies", cookies_path)

    if retries is not None and not isinstance(retries, bool) and retries >= 0:
        safe_retries = min(int(retries), 50)
        if config.get(("extractor",), "retries") is None:
            config.set(("extractor",), "retries", safe_retries)
        if config.get(("downloader",), "retries") is None:
            config.set(("downloader",), "retries", safe_retries)

    clean_ua = _sanitize_header_value(user_agent)
    if clean_ua:
        config.set(("extractor",), "user-agent", clean_ua)

    # 3. Merge per-site credentials (username / password / api keys) safely
    if credentials_json and credentials_json.strip():
        creds = json.loads(credentials_json)
        if isinstance(creds, dict):
            extractor_section = config._config["extractor"]
            for site, entry in creds.items():
                if not site or not isinstance(entry, dict):
                    continue
                site_key = str(site).strip().lower()
                if not _SITE_KEY_RE.match(site_key) or site_key in _RESERVED_EXTRACTOR_KEYS:
                    continue
                existing = extractor_section.get(site_key)
                if existing is not None and not isinstance(existing, dict):
                    continue
                username = (entry.get("username") or "").strip()
                password = entry.get("password") or ""
                if username:
                    config.set(("extractor", site_key), "username", username)
                if password:
                    config.set(("extractor", site_key), "password", password)

    # 4. Downloader progress & rate limit
    config.set(("downloader",), "progress", 0.25)
    clean_rate = _sanitize_header_value(rate_limit)
    if clean_rate:
        config.set(("downloader",), "rate", clean_rate)

    # 5. Output mode null (we attach AndroidOutput directly)
    config.set(("output",), "mode", "null")
    config.set(("output",), "ansi", False)

    config.remap_categories()


class _BridgeLogHandler(logging.Handler):
    """Forwards gallery-dl log records from the job worker thread to Kotlin with size bounds."""

    def __init__(self, listener: Any, thread_id: Optional[int] = None) -> None:
        super().__init__(level=logging.INFO)
        self._listener = listener
        self._thread_id = thread_id

    def emit(self, record: logging.LogRecord) -> None:
        if self._listener is None:
            return
        if self._thread_id is not None and record.thread != self._thread_id:
            return
        try:
            msg = _truncate_log(self.format(record))
            level = record.levelname.upper()
            self._listener.onLog(level, msg)
        except Exception:
            pass


class _AndroidOutput(output.NullOutput):
    """Receives start / progress / skip / success callbacks from DownloadJob."""

    def __init__(
        self,
        control: JobControl,
        listener: Any,
        stats: Dict[str, Any],
        staging_dir: Optional[str] = None,
    ) -> None:
        self._control = control
        self._listener = listener
        self._stats = stats
        self._staging_dir = staging_dir
        self._last_progress_ts = 0.0

    def _assert_in_staging(self, path: str) -> None:
        if self._staging_dir and not _is_path_within_dir(path, self._staging_dir):
            raise exception.AbortExtraction(f"Blocked file path outside staging directory: {path}")

    def start(self, path: str) -> None:
        self._control.check()
        self._assert_in_staging(path)
        self._stats["current_file"] = os.path.basename(path)
        if self._listener is not None:
            try:
                self._listener.onFileStart(path)
            except Exception:
                pass

    def skip(self, path: str) -> None:
        self._control.check()
        self._stats["skipped"] += 1
        if self._listener is not None:
            try:
                self._listener.onFileSkip(path, int(self._stats["skipped"]))
            except Exception:
                pass

    def success(self, path: str) -> None:
        self._assert_in_staging(path)
        self._stats["downloaded"] += 1
        if self._listener is not None:
            try:
                cat = self._stats.get("current_category") or self._stats.get("category") or "general"
                self._listener.onFileSuccess(
                    path,
                    str(cat),
                    int(self._stats["downloaded"]),
                )
            except Exception:
                pass

    def progress(
        self,
        bytes_total: Optional[int],
        bytes_downloaded: int,
        bytes_per_second: int,
    ) -> None:
        self._control.check()
        now = time.monotonic()
        if now - self._last_progress_ts < 0.2:
            return
        self._last_progress_ts = now
        if self._listener is not None:
            try:
                total = int(bytes_total) if bytes_total is not None else -1
                self._listener.onFileProgress(
                    total,
                    int(bytes_downloaded),
                    int(bytes_per_second),
                )
            except Exception:
                pass


class _AndroidDownloadJob(job.DownloadJob):
    """DownloadJob subclass supporting cooperative pause/cancel, path confinement & live callbacks."""

    def __init__(
        self,
        url: Any,
        parent: Optional["_AndroidDownloadJob"] = None,
        control: Optional[JobControl] = None,
        listener: Any = None,
        stats: Optional[Dict[str, Any]] = None,
        staging_dir: Optional[str] = None,
    ) -> None:
        super().__init__(url, parent)
        if parent is not None:
            self._control = parent._control
            self._listener = parent._listener
            self._stats = parent._stats
            self._staging_dir = parent._staging_dir
            self.out = parent.out
        else:
            self._control = control or JobControl()
            self._listener = listener
            self._staging_dir = staging_dir
            self._stats = stats if stats is not None else {
                "downloaded": 0,
                "skipped": 0,
                "failed": 0,
                "category": self.extractor.category,
                "subcategory": self.extractor.subcategory,
            }
            self.out = _AndroidOutput(
                self._control,
                self._listener,
                self._stats,
                staging_dir=self._staging_dir,
            )

    def handle_directory(self, kwdict: Dict[str, Any]) -> None:
        self._control.check()
        if self.extractor and self.extractor.category:
            self._stats["current_category"] = self.extractor.category
            if not self._stats.get("category"):
                self._stats["category"] = self.extractor.category
        super().handle_directory(kwdict)
        if self._staging_dir and self.pathfmt is not None:
            target_dir = self.pathfmt.realdirectory or self.pathfmt.directory
            if target_dir and not _is_path_within_dir(target_dir, self._staging_dir):
                raise exception.AbortExtraction(
                    f"Blocked directory outside staging root: {target_dir}"
                )

    def handle_url(self, url: str, kwdict: Dict[str, Any]) -> None:
        self._control.check()
        prev_status = self.status
        self.status &= ~4
        try:
            super().handle_url(url, kwdict)
            if self.status & 4:
                self._stats["failed"] += 1
        finally:
            self.status |= prev_status

    def handle_queue(self, url: str, kwdict: Dict[str, Any]) -> None:
        self._control.check()
        prev_cat = self._stats.get("current_category")
        try:
            super().handle_queue(url, kwdict)
        finally:
            if prev_cat is not None:
                self._stats["current_category"] = prev_cat


def get_engine_info() -> str:
    """Return engine version info and list of bundled extractor module names."""
    mods = sorted(set(extractor.modules))
    info = {
        "gallery_dl_version": version.__version__,
        "python_version": f"{sys.version_info.major}.{sys.version_info.minor}.{sys.version_info.micro}",
        "extractor_count": len(mods),
        "extractors": mods,
    }
    return json.dumps(info)


def _probe_single_locked(raw_url: str) -> Dict[str, Any]:
    cleaned, err = _validate_http_url(raw_url)
    if err is not None or cleaned is None:
        return {"supported": False, "category": "", "subcategory": "", "extractor": "", "error": err or "Invalid URL"}

    extr = extractor.find(cleaned)
    if extr is None:
        return {
            "supported": False,
            "category": "",
            "subcategory": "",
            "extractor": "",
        }
    if extr.category == "oauth":
        return {
            "supported": False,
            "category": "",
            "subcategory": "",
            "extractor": "",
            "error": "Interactive desktop OAuth extractors are unsupported on Android; use Cookies Manager or Site Logins.",
        }
    return {
        "supported": True,
        "category": str(extr.category or ""),
        "subcategory": str(extr.subcategory or ""),
        "extractor": extr.__class__.__name__,
    }


def probe_url(
    url: str,
    config_json: Optional[str] = None,
    cookies_path: Optional[str] = None,
    credentials_json: Optional[str] = None,
) -> str:
    """Match a URL against gallery-dl's extractors without making network requests.

    Credentials are intentionally not loaded into global config during URL probing.
    """
    cleaned, err = _validate_http_url(url)
    if err is not None or cleaned is None:
        return json.dumps({"supported": False, "error": err or "Invalid URL"})

    # Never read gallery_dl.config._config while another thread is mutating it,
    # and never mutate global config while a download job owns _job_run_lock.
    with _config_mutation_lock:
        mutated = False
        try:
            if not _job_run_lock.locked():
                _apply_configuration(
                    config_json=config_json,
                    cookies_path=cookies_path,
                    credentials_json=None,
                )
                mutated = True
            return json.dumps(_probe_single_locked(cleaned))
        except Exception as exc:
            return json.dumps({
                "supported": False,
                "error": f"{exc.__class__.__name__}: {exc}",
            })
        finally:
            if mutated:
                config.clear()


def probe_urls(
    urls_json: str,
    config_json: Optional[str] = None,
) -> str:
    """Batch-probe a JSON list of URLs using a single config initialization."""
    try:
        urls = json.loads(urls_json) if urls_json else []
        if not isinstance(urls, list):
            return json.dumps({})
    except Exception:
        return json.dumps({})

    results: Dict[str, Any] = {}
    with _config_mutation_lock:
        mutated = False
        try:
            if not _job_run_lock.locked():
                _apply_configuration(config_json=config_json, credentials_json=None)
                mutated = True
            for raw_url in urls:
                if not isinstance(raw_url, str):
                    continue
                try:
                    results[raw_url] = _probe_single_locked(raw_url)
                except Exception as exc:
                    results[raw_url] = {
                        "supported": False,
                        "error": f"{exc.__class__.__name__}: {exc}",
                    }
        except Exception as exc:
            err_text = f"{exc.__class__.__name__}: {exc}"
            for raw_url in urls:
                if isinstance(raw_url, str) and raw_url not in results:
                    results[raw_url] = {"supported": False, "error": err_text}
        finally:
            if mutated:
                config.clear()
    return json.dumps(results)


def validate_config_json(raw_json: str) -> str:
    """Validate raw gallery-dl.conf JSON text against schema and security constraints."""
    text = (raw_json or "").strip()
    if not text:
        return json.dumps({"valid": True, "formatted": "{\n  \"extractor\": {},\n  \"downloader\": {}\n}"})
    try:
        sanitized = _parse_and_sanitize_config(text, strict=True)
        return json.dumps({"valid": True, "formatted": json.dumps(sanitized, indent=2)})
    except Exception as exc:
        return json.dumps({"valid": False, "error": str(exc)})


def run_download_job(
    job_id: str,
    url: str,
    staging_dir: str,
    archive_path: Optional[str],
    config_json: Optional[str],
    cookies_path: Optional[str],
    credentials_json: Optional[str],
    rate_limit: Optional[str],
    retries: int,
    user_agent: Optional[str],
    listener: Any,
) -> str:
    """Execute a gallery-dl download job synchronously on the calling worker thread."""
    _ensure_logging()
    control = _register_control(job_id)
    log_handler = _BridgeLogHandler(listener, thread_id=threading.get_ident())
    log_handler.setFormatter(logging.Formatter("[%(name)s] %(message)s"))
    root_logger = logging.getLogger()
    root_logger.addHandler(log_handler)

    stats: Dict[str, Any] = {
        "downloaded": 0,
        "skipped": 0,
        "failed": 0,
        "category": "",
        "subcategory": "",
    }

    def _result_payload(status_name: str, error_text: str = "") -> str:
        return json.dumps({
            "status": status_name,
            "error": _truncate_log(error_text, 1024),
            "category": stats["category"],
            "downloaded": stats["downloaded"],
            "skipped": stats["skipped"],
            "failed": stats["failed"],
        })

    try:
        cleaned_url, url_err = _validate_http_url(url)
        if url_err is not None or cleaned_url is None:
            return _result_payload("FAILED", url_err or "Invalid URL")

        with _job_run_lock:
            try:
                with _config_mutation_lock:
                    _apply_configuration(
                        staging_dir=staging_dir,
                        archive_path=archive_path,
                        config_json=config_json,
                        cookies_path=cookies_path,
                        credentials_json=credentials_json,
                        rate_limit=rate_limit,
                        retries=retries,
                        user_agent=user_agent,
                    )

                control.check()
                extr = extractor.find(cleaned_url)
                if extr is None:
                    return _result_payload("FAILED", f"No gallery-dl extractor found for URL: {cleaned_url}")

                if extr.category == "oauth":
                    return _result_payload(
                        "FAILED",
                        "Interactive desktop OAuth extractors are unsupported on Android; use Cookies Manager or Site Logins.",
                    )

                stats["category"] = str(extr.category or "general")
                stats["subcategory"] = str(extr.subcategory or "")
                if listener is not None:
                    try:
                        listener.onExtractorMatched(stats["category"], stats["subcategory"])
                    except Exception:
                        pass

                dl_job = _AndroidDownloadJob(
                    extr,
                    control=control,
                    listener=listener,
                    stats=stats,
                    staging_dir=staging_dir,
                )
                exit_code = dl_job.run()
            finally:
                with _config_mutation_lock:
                    config.clear()

        if control.cancel_event.is_set():
            return _result_payload("CANCELLED")

        if exit_code != 0 and stats["downloaded"] == 0 and stats["skipped"] == 0:
            return _result_payload("FAILED", f"gallery-dl exited with status code {exit_code}")

        warning = "" if exit_code == 0 else f"Completed with warnings (exit code {exit_code})"
        return _result_payload("COMPLETED", warning)

    except JobCancelledError:
        return _result_payload("CANCELLED")
    except Exception as exc:
        err_msg = f"{exc.__class__.__name__}: {exc}"
        if listener is not None:
            try:
                listener.onLog("ERROR", _truncate_log(f"{err_msg}\n{traceback.format_exc()}"))
            except Exception:
                pass
        return _result_payload("FAILED", err_msg)
    finally:
        root_logger.removeHandler(log_handler)
        _unregister_control(job_id)
