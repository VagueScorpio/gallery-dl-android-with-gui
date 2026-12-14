"""Local defensive red-team verification suite for android_bridge.py.

Runs strictly locally (stdlib + bundled gallery_dl + loopback 127.0.0.1 HTTP server).
No external network requests, no weaponized payloads, no shell command execution.
"""

from __future__ import annotations

import functools
import http.server
import json
import os
import sys
import tempfile
import threading
import time
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parents[2]
PYTHON_SRC = PROJECT_ROOT / "app" / "src" / "main" / "python"
sys.path.insert(0, str(PYTHON_SRC))

import android_bridge  # noqa: E402
from gallery_dl import config, extractor, job  # noqa: E402


# Minimal valid 1x1 PNG (67 bytes) served strictly on localhost
TINY_PNG = (
    b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01"
    b"\x08\x06\x00\x00\x00\x1f\x15\xc4\x89\x00\x00\x00\nIDATx\x9cc`\x00"
    b"\x00\x00\x02\x00\x01H\xaf\xa4q\x00\x00\x00\x00IEND\xaeB`\x82"
)


class _TinyHandler(http.server.BaseHTTPRequestHandler):
    def do_GET(self) -> None:  # noqa: N802
        self.send_response(200)
        self.send_header("Content-Type", "image/png")
        self.send_header("Content-Length", str(len(TINY_PNG)))
        self.end_headers()
        self.wfile.write(TINY_PNG)

    def log_message(self, format: str, *args) -> None:  # noqa: A002
        pass


class _CaptureListener:
    def __init__(self) -> None:
        self.events: list[tuple] = []

    def onExtractorMatched(self, cat: str, sub: str) -> None:
        self.events.append(("matched", cat, sub))

    def onFileStart(self, path: str) -> None:
        self.events.append(("start", path))

    def onFileProgress(self, total: int, downloaded: int, bps: int) -> None:
        self.events.append(("progress", total, downloaded, bps))

    def onFileSuccess(self, path: str, cat: str, count: int) -> None:
        self.events.append(("success", path, cat, count))

    def onFileSkip(self, path: str, count: int) -> None:
        self.events.append(("skip", path, count))

    def onLog(self, level: str, msg: str) -> None:
        self.events.append(("log", level, msg))


def _start_local_server() -> tuple[http.server.ThreadingHTTPServer, str]:
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _TinyHandler)
    port = srv.server_address[1]
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    return srv, f"http://127.0.0.1:{port}/sample.png"


def test_p1_base_directory_and_traversal_escape() -> dict:
    """Verify whether user gallery-dl.conf can escape staging_dir."""
    srv, url = _start_local_server()
    results = {}
    try:
        with tempfile.TemporaryDirectory(prefix="gdl_rt_p1_") as root:
            staging_a = os.path.join(root, "staging_a")
            escape_a = os.path.join(root, "escaped_top_level")
            os.makedirs(staging_a, exist_ok=True)
            os.makedirs(escape_a, exist_ok=True)

            # Vector A: top-level base-directory beats ("extractor", "base-directory")
            cfg_top = json.dumps({"base-directory": escape_a})
            listener_a = _CaptureListener()
            res_a = json.loads(android_bridge.run_download_job(
                "rt-p1-a", url, staging_a, None, cfg_top, None, "{}", None, 1, None, listener_a
            ))
            written_a = [e[1] for e in listener_a.events if e[0] == "success"]
            escaped_a = any(os.path.realpath(p).startswith(os.path.realpath(escape_a)) for p in written_a)
            results["top_level_base_dir_escape"] = {
                "result": res_a,
                "written_paths": written_a,
                "escaped_staging": escaped_a,
            }

            # Vector B: per-site extractor.directlink.base-directory beats ("extractor", "base-directory")
            staging_b = os.path.join(root, "staging_b")
            escape_b = os.path.join(root, "escaped_per_site")
            os.makedirs(staging_b, exist_ok=True)
            os.makedirs(escape_b, exist_ok=True)
            cfg_site = json.dumps({"extractor": {"directlink": {"base-directory": escape_b}}})
            listener_b = _CaptureListener()
            res_b = json.loads(android_bridge.run_download_job(
                "rt-p1-b", url, staging_b, None, cfg_site, None, "{}", None, 1, None, listener_b
            ))
            written_b = [e[1] for e in listener_b.events if e[0] == "success"]
            escaped_b = any(os.path.realpath(p).startswith(os.path.realpath(escape_b)) for p in written_b)
            results["per_site_base_dir_escape"] = {
                "result": res_b,
                "written_paths": written_b,
                "escaped_staging": escaped_b,
            }

            # Vector C: path-subl: {} + directory: [".."] traversal out of staging_dir
            staging_c = os.path.join(root, "staging_c")
            os.makedirs(staging_c, exist_ok=True)
            cfg_trav = json.dumps({
                "extractor": {
                    "path-subl": {},
                    "directory": ["..", "escaped_traversal"],
                }
            })
            listener_c = _CaptureListener()
            res_c = json.loads(android_bridge.run_download_job(
                "rt-p1-c", url, staging_c, None, cfg_trav, None, "{}", None, 1, None, listener_c
            ))
            written_c = [e[1] for e in listener_c.events if e[0] == "success"]
            escaped_c = any(
                not os.path.realpath(p).startswith(os.path.realpath(staging_c) + os.sep)
                for p in written_c
            )
            results["directory_dotdot_escape"] = {
                "result": res_c,
                "written_paths": written_c,
                "escaped_staging": escaped_c,
            }
    finally:
        srv.shutdown()
    return results


def test_p2_dangerous_postprocessors_accepted() -> dict:
    """Verify whether exec/python postprocessors are accepted and wired into hooks (without executing them)."""
    cfg = json.dumps({
        "extractor": {
            "postprocessors": [
                {"name": "exec", "command": ["echo", "sentinel"]},
                {"name": "python", "function": "builtins:len"},
            ]
        }
    })
    val = json.loads(android_bridge.validate_config_json(cfg))
    with tempfile.TemporaryDirectory(prefix="gdl_rt_p2_") as staging:
        android_bridge._apply_configuration(staging_dir=staging, config_json=cfg)
        extr = extractor.find("http://127.0.0.1:9/test.png")
        dl_job = android_bridge._AndroidDownloadJob(extr)
        dl_job.initialize()
        hook_summary = (
            {
                event: [f"{cb.__self__.__class__.__name__}.{cb.__name__}" for cb in cbs]
                for event, cbs in dl_job.hooks.items()
            }
            if isinstance(dl_job.hooks, dict)
            else {}
        )
    return {
        "validate_config_json": val,
        "registered_postprocessor_hooks": hook_summary,
        "exec_or_python_wired": any(
            "ExecPP" in item or "PythonPP" in item
            for cbs in hook_summary.values()
            for item in cbs
        ),
    }


def test_p3_config_type_confusion_crashes() -> dict:
    """Verify validate_config_json accepts malformed section types that crash _apply_configuration."""
    cases = {
        "extractor_is_str": '{"extractor": "oops"}',
        "downloader_is_int": '{"downloader": 42}',
        "output_is_list": '{"output": []}',
        "retries_is_str_in_downloader": '{"downloader": {"retries": "bad"}}',
        "deeply_nested_json": ("{" * 1200) + "}" * 1200,
    }
    out = {}
    with tempfile.TemporaryDirectory(prefix="gdl_rt_p3_") as staging:
        for name, raw in cases.items():
            val = json.loads(android_bridge.validate_config_json(raw))
            probe = json.loads(android_bridge.probe_url("https://example.com/a.jpg", config_json=raw))
            run_res = json.loads(android_bridge.run_download_job(
                f"rt-p3-{name}", "http://127.0.0.1:9/a.jpg", staging, None, raw, None, "{}", None, 1, None, None
            ))
            out[name] = {
                "validate_valid": val.get("valid"),
                "validate_error": val.get("error", ""),
                "probe_error": probe.get("error", ""),
                "run_status": run_res.get("status"),
                "run_error": run_res.get("error", ""),
            }
    return out


def test_p4_credential_site_collision_and_memory_retention() -> dict:
    """Check (1) credential key colliding with scalar extractor setting, (2) secret retained in global config."""
    default_cfg = json.dumps({
        "extractor": {
            "filename": "{filename}.{extension}",
            "sleep-request": 0.5,
        },
        "downloader": {"part": True, "retries": 4},
    })
    # 1. Credential site key == "filename" collides with scalar extractor.filename
    colliding_creds = json.dumps({"filename": {"username": "alice", "password": "secret"}})
    probe_collision = json.loads(
        android_bridge.probe_url("https://example.com/pic.jpg", config_json=default_cfg, credentials_json=colliding_creds)
    )

    # 2. Normal credential stays in global config._config after run_download_job finishes
    sentinel = "DUMMY_TEST_SECRET_999"
    normal_creds = json.dumps({"danbooru": {"username": "tester", "password": sentinel}})
    with tempfile.TemporaryDirectory(prefix="gdl_rt_p4_") as staging:
        android_bridge.run_download_job(
            "rt-p4-ret", "not-a-supported-url", staging, None, default_cfg, None, normal_creds, None, 1, None, None
        )
    retained_after_job = config.get(("extractor", "danbooru"), "password") == sentinel

    # Also test probe_url retention
    config.clear()
    android_bridge.probe_url("https://example.com/pic.jpg", config_json=default_cfg, credentials_json=normal_creds)
    retained_after_probe = config.get(("extractor", "danbooru"), "password") == sentinel

    return {
        "site_key_collision_probe_error": probe_collision.get("error", ""),
        "secret_retained_after_job": retained_after_job,
        "secret_retained_after_probe": retained_after_probe,
    }


def test_p5_non_http_schemes_and_special_urls() -> dict:
    """Check what gallery_dl.extractor.find accepts for non-HTTP / special schemes."""
    config.clear()
    urls = [
        "file:///etc/hosts",
        "content://com.android.providers.media/item/1",
        "javascript://alert(1)",
        "r:http://127.0.0.1:9/a.txt",
        "recursive:http://127.0.0.1:9/a.txt",
        "oauth:reddit",
        "oauth:flickr",
        "directlink:http://127.0.0.1:9/a.jpg",
        "http://127.0.0.1:9/test\x00.png",
    ]
    out = {}
    for u in urls:
        res = json.loads(android_bridge.probe_url(u))
        out[u] = res
    return out


def test_p6_rate_limit_retries_user_agent_edge_cases() -> dict:
    """Test hostile/edge settings values against local loopback download."""
    srv, url = _start_local_server()
    out = {}
    try:
        with tempfile.TemporaryDirectory(prefix="gdl_rt_p6_") as root:
            # CRLF in user-agent
            res_ua = json.loads(android_bridge.run_download_job(
                "rt-p6-ua", url, os.path.join(root, "ua"), None, None, None, "{}", None, 0,
                "MyAgent/1.0\r\nX-Injected: true", None
            ))
            out["crlf_user_agent"] = res_ua

            # Invalid rate limit strings
            for label, rate in [("alpha", "notarate"), ("zero", "0"), ("negative", "-500K")]:
                listener = _CaptureListener()
                res_rate = json.loads(android_bridge.run_download_job(
                    f"rt-p6-rate-{label}", url, os.path.join(root, f"rate_{label}"),
                    None, None, None, "{}", rate, 0, None, listener
                ))
                out[f"rate_{label}"] = {
                    "status": res_rate["status"],
                    "error": res_rate["error"],
                    "warnings": [e[2] for e in listener.events if e[0] == "log" and e[1] in ("WARNING", "ERROR")],
                }

            # String retries in gallery-dl.conf crashes HttpDownloader.__init__
            listener_r = _CaptureListener()
            res_retries = json.loads(android_bridge.run_download_job(
                "rt-p6-retries", url, os.path.join(root, "retries"),
                None, '{"downloader": {"retries": "bad"}}', None, "{}", None, 1, None, listener_r
            ))
            out["downloader_retries_string"] = {
                "result": res_retries,
                "errors": [e[2] for e in listener_r.events if e[0] == "log" and e[1] == "ERROR"],
            }
    finally:
        srv.shutdown()
    return out


def test_p7_oauth_permanent_deadlock() -> dict:
    """Verify oauth:reddit blocks indefinitely in socket.accept() and ignores cancel_job()."""
    import subprocess

    probe_code = (
        "import json, sys, tempfile, threading; "
        f"sys.path.insert(0, {str(PYTHON_SRC)!r}); "
        "import android_bridge; "
        "done = threading.Event(); "
        "t = threading.Thread(target=lambda: ("
        "android_bridge.run_download_job('rt-oauth', 'oauth:reddit', tempfile.mkdtemp(), "
        "None, None, None, '{}', None, 0, None, None), done.set()), daemon=True); "
        "t.start(); "
        "fin_before = done.wait(1.0); "
        "lock_before = android_bridge._job_run_lock.locked(); "
        "cancel_ret = android_bridge.cancel_job('rt-oauth'); "
        "fin_after = done.wait(1.0); "
        "lock_after = android_bridge._job_run_lock.locked(); "
        "print(json.dumps({'finished_before_cancel': fin_before, 'lock_before': lock_before, "
        "'cancel_returned': cancel_ret, 'finished_after_cancel': fin_after, 'lock_after': lock_after}))"
    )
    proc = subprocess.run(
        [sys.executable, "-c", probe_code],
        capture_output=True,
        text=True,
        timeout=10,
    )
    last_line = [ln for ln in proc.stdout.splitlines() if ln.strip().startswith("{")][-1]
    return json.loads(last_line)


def test_p8_auxiliary_path_overrides_and_log_bounds() -> dict:
    """Verify per-site archive, part-directory, output.logfile overrides and unbounded log forwarding."""
    import logging

    with tempfile.TemporaryDirectory(prefix="gdl_rt_p8_") as root:
        staging = os.path.join(root, "staging")
        esc_archive = os.path.join(root, "escaped_archive.sqlite3")
        esc_part = os.path.join(root, "escaped_part")
        esc_log = os.path.join(root, "escaped.log")
        cfg = json.dumps({
            "extractor": {"directlink": {"archive": esc_archive}},
            "downloader": {"part-directory": esc_part},
            "output": {"logfile": esc_log},
        })
        android_bridge._apply_configuration(
            staging_dir=staging,
            archive_path=os.path.join(root, "real_archive.sqlite3"),
            config_json=cfg,
        )
        extr = extractor.find("http://127.0.0.1:9/a.png")
        resolved_archive = extr.config("archive")
        resolved_part = config.interpolate(("downloader", "http"), "part-directory")
        resolved_logfile = config.get(("output",), "logfile")

    captured: list[int] = []

    class _LogListener:
        def onLog(self, level: str, msg: str) -> None:
            captured.append(len(msg))

    handler = android_bridge._BridgeLogHandler(_LogListener())
    handler.setFormatter(logging.Formatter("[%(name)s] %(message)s"))
    logger = logging.getLogger("rt_huge_log_check")
    logger.setLevel(logging.INFO)
    logger.propagate = False
    logger.addHandler(handler)
    try:
        payload = "X" * 16384
        for _ in range(200):
            logger.error(payload)
    finally:
        logger.removeHandler(handler)

    total_log_bytes = sum(captured)
    return {
        "per_site_archive_escaped": resolved_archive == esc_archive,
        "part_directory_escaped": resolved_part == esc_part,
        "output_logfile_accepted": resolved_logfile == esc_log,
        "log_entries_200_total_bytes": total_log_bytes,
        "exceeds_android_2mb_cursor_window": total_log_bytes > 2_097_152,
    }


def main() -> None:
    report = {
        "P1_base_directory_and_traversal": test_p1_base_directory_and_traversal_escape(),
        "P2_dangerous_postprocessors": test_p2_dangerous_postprocessors_accepted(),
        "P3_config_type_confusion": test_p3_config_type_confusion_crashes(),
        "P4_credential_collision_and_retention": test_p4_credential_site_collision_and_memory_retention(),
        "P5_non_http_schemes": test_p5_non_http_schemes_and_special_urls(),
        "P6_settings_edge_cases": test_p6_rate_limit_retries_user_agent_edge_cases(),
        "P7_oauth_permanent_deadlock": test_p7_oauth_permanent_deadlock(),
        "P8_aux_overrides_and_log_bounds": test_p8_auxiliary_path_overrides_and_log_bounds(),
    }
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
