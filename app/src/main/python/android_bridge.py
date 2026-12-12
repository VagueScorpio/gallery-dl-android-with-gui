"""Android Chaquopy bridge for the bundled gallery-dl engine.

Exposes clean, thread-safe entrypoints callable from Kotlin via Chaquopy:
- get_engine_info() -> JSON metadata (version, python version, supported sites)
- probe_url(url, config_json, cookies_path, credentials_json) -> JSON extractor match
- parse_batch_text(raw_text) -> JSON list of extracted URLs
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
from typing import Any, Dict, List, Optional

from gallery_dl import config, exception, extractor, job, output, util, version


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
_config_lock = threading.Lock()
_logging_initialized = False


def _ensure_logging() -> None:
    global _logging_initialized
    if not _logging_initialized:
        try:
            output.initialize_logging(logging.INFO)
        except Exception:
            pass
        _logging_initialized = True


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

    # 1. Merge user's raw gallery-dl.conf JSON first
    if config_json and config_json.strip():
        parsed = json.loads(config_json)
        if not isinstance(parsed, dict):
            raise ValueError("gallery-dl.conf root must be a JSON object")
        util.combine_dict(config._config, parsed)

    # 2. Enforce app-managed paths & Android-friendly defaults
    if staging_dir:
        os.makedirs(staging_dir, exist_ok=True)
        config.set(("extractor",), "base-directory", staging_dir)

    if archive_path:
        os.makedirs(os.path.dirname(archive_path), exist_ok=True)
        config.set(("extractor",), "archive", archive_path)

    if cookies_path and os.path.isfile(cookies_path):
        config.set(("extractor",), "cookies", cookies_path)

    if retries is not None and retries >= 0:
        if config.get(("extractor",), "retries") is None:
            config.set(("extractor",), "retries", int(retries))

    if user_agent and user_agent.strip():
        config.set(("extractor",), "user-agent", user_agent.strip())

    # 3. Merge per-site credentials (username / password / api keys)
    if credentials_json and credentials_json.strip():
        creds = json.loads(credentials_json)
        if isinstance(creds, dict):
            for site, entry in creds.items():
                if not site or not isinstance(entry, dict):
                    continue
                site_key = site.strip().lower()
                username = (entry.get("username") or "").strip()
                password = (entry.get("password") or "").strip()
                if username:
                    config.set(("extractor", site_key), "username", username)
                if password:
                    config.set(("extractor", site_key), "password", password)

    # 4. Downloader progress & rate limit
    config.set(("downloader",), "progress", 0.25)
    if rate_limit and rate_limit.strip():
        config.set(("downloader",), "rate", rate_limit.strip())

    # 5. Output mode null (we attach AndroidOutput directly)
    config.set(("output",), "mode", "null")
    config.set(("output",), "ansi", False)

    config.remap_categories()


class _BridgeLogHandler(logging.Handler):
    """Forwards gallery-dl log records to the Kotlin callback listener."""

    def __init__(self, listener: Any) -> None:
        super().__init__(level=logging.INFO)
        self._listener = listener

    def emit(self, record: logging.LogRecord) -> None:
        if self._listener is None:
            return
        try:
            msg = self.format(record)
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
    ) -> None:
        self._control = control
        self._listener = listener
        self._stats = stats
        self._last_progress_ts = 0.0

    def start(self, path: str) -> None:
        self._control.check()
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
        self._stats["downloaded"] += 1
        self._stats["files"].append(path)
        if self._listener is not None:
            try:
                self._listener.onFileSuccess(
                    path,
                    str(self._stats.get("category") or "general"),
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
    """DownloadJob subclass supporting cooperative pause/cancel & live Kotlin callbacks."""

    def __init__(
        self,
        url: Any,
        parent: Optional["_AndroidDownloadJob"] = None,
        control: Optional[JobControl] = None,
        listener: Any = None,
        stats: Optional[Dict[str, Any]] = None,
    ) -> None:
        super().__init__(url, parent)
        if parent is not None:
            self._control = parent._control
            self._listener = parent._listener
            self._stats = parent._stats
            self.out = parent.out
        else:
            self._control = control or JobControl()
            self._listener = listener
            self._stats = stats if stats is not None else {
                "downloaded": 0,
                "skipped": 0,
                "failed": 0,
                "files": [],
                "category": self.extractor.category,
                "subcategory": self.extractor.subcategory,
            }
            self.out = _AndroidOutput(self._control, self._listener, self._stats)

    def handle_directory(self, kwdict: Dict[str, Any]) -> None:
        self._control.check()
        if self.extractor and self.extractor.category:
            self._stats["category"] = self.extractor.category
        super().handle_directory(kwdict)

    def handle_url(self, url: str, kwdict: Dict[str, Any]) -> None:
        self._control.check()
        prev_status = self.status
        super().handle_url(url, kwdict)
        if (self.status & 4) and not (prev_status & 4):
            self._stats["failed"] += 1

    def handle_queue(self, url: str, kwdict: Dict[str, Any]) -> None:
        self._control.check()
        super().handle_queue(url, kwdict)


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


def probe_url(
    url: str,
    config_json: Optional[str] = None,
    cookies_path: Optional[str] = None,
    credentials_json: Optional[str] = None,
) -> str:
    """Match a URL against gallery-dl's extractors without making network requests."""
    cleaned = (url or "").strip()
    if not cleaned:
        return json.dumps({"supported": False, "error": "Empty URL"})

    acquired = _config_lock.acquire(blocking=False)
    try:
        if acquired:
            _apply_configuration(
                config_json=config_json,
                cookies_path=cookies_path,
                credentials_json=credentials_json,
            )
        extr = extractor.find(cleaned)
        if extr is None:
            return json.dumps({
                "supported": False,
                "category": "",
                "subcategory": "",
                "extractor": "",
            })
        return json.dumps({
            "supported": True,
            "category": str(extr.category or ""),
            "subcategory": str(extr.subcategory or ""),
            "extractor": extr.__class__.__name__,
        })
    except Exception as exc:
        return json.dumps({
            "supported": False,
            "error": f"{exc.__class__.__name__}: {exc}",
        })
    finally:
        if acquired:
            _config_lock.release()


_URL_PATTERN = re.compile(r"https?://[^\s<>'\"\]\)]+", re.IGNORECASE)


def parse_batch_text(raw_text: str) -> str:
    """Parse single or batch URLs from pasted text or a gallery-dl input file."""
    urls: List[str] = []
    seen = set()
    for raw_line in (raw_text or "").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or line.startswith("-"):
            continue
        matches = _URL_PATTERN.findall(line)
        if matches:
            for m in matches:
                cleaned = m.rstrip(".,;:")
                if cleaned and cleaned not in seen:
                    seen.add(cleaned)
                    urls.append(cleaned)
        elif "://" in line and line not in seen:
            seen.add(line)
            urls.append(line)
    return json.dumps(urls)


def validate_config_json(raw_json: str) -> str:
    """Validate raw gallery-dl.conf JSON text."""
    text = (raw_json or "").strip()
    if not text:
        return json.dumps({"valid": True, "formatted": "{\n  \"extractor\": {},\n  \"downloader\": {}\n}"})
    try:
        parsed = json.loads(text)
        if not isinstance(parsed, dict):
            return json.dumps({"valid": False, "error": "Root JSON value must be an object { ... }"})
        return json.dumps({"valid": True, "formatted": json.dumps(parsed, indent=2)})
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
    log_handler = _BridgeLogHandler(listener)
    log_handler.setFormatter(logging.Formatter("[%(name)s] %(message)s"))
    root_logger = logging.getLogger()
    root_logger.addHandler(log_handler)

    stats: Dict[str, Any] = {
        "downloaded": 0,
        "skipped": 0,
        "failed": 0,
        "files": [],
        "category": "",
        "subcategory": "",
    }

    try:
        with _config_lock:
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
            extr = extractor.find(url.strip())
            if extr is None:
                return json.dumps({
                    "status": "FAILED",
                    "error": f"No gallery-dl extractor found for URL: {url}",
                    "category": "",
                    "downloaded": 0,
                    "skipped": 0,
                    "failed": 0,
                    "files": [],
                })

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
            )
            exit_code = dl_job.run()

        if control.cancel_event.is_set():
            return json.dumps({
                "status": "CANCELLED",
                "error": "",
                "category": stats["category"],
                "downloaded": stats["downloaded"],
                "skipped": stats["skipped"],
                "failed": stats["failed"],
                "files": stats["files"],
            })

        if exit_code != 0 and stats["downloaded"] == 0 and stats["skipped"] == 0:
            return json.dumps({
                "status": "FAILED",
                "error": f"gallery-dl exited with status code {exit_code}",
                "category": stats["category"],
                "downloaded": stats["downloaded"],
                "skipped": stats["skipped"],
                "failed": stats["failed"],
                "files": stats["files"],
            })

        return json.dumps({
            "status": "COMPLETED",
            "error": "" if exit_code == 0 else f"Completed with warnings (exit code {exit_code})",
            "category": stats["category"],
            "downloaded": stats["downloaded"],
            "skipped": stats["skipped"],
            "failed": stats["failed"],
            "files": stats["files"],
        })

    except JobCancelledError:
        return json.dumps({
            "status": "CANCELLED",
            "error": "",
            "category": stats["category"],
            "downloaded": stats["downloaded"],
            "skipped": stats["skipped"],
            "failed": stats["failed"],
            "files": stats["files"],
        })
    except Exception as exc:
        err_msg = f"{exc.__class__.__name__}: {exc}"
        if listener is not None:
            try:
                listener.onLog("ERROR", f"{err_msg}\n{traceback.format_exc()}")
            except Exception:
                pass
        return json.dumps({
            "status": "FAILED",
            "error": err_msg,
            "category": stats["category"],
            "downloaded": stats["downloaded"],
            "skipped": stats["skipped"],
            "failed": stats["failed"],
            "files": stats["files"],
        })
    finally:
        root_logger.removeHandler(log_handler)
        _unregister_control(job_id)
