"""Collect case-scoped evidence. Only operator configuration can select data sources."""

import hashlib
import json
import logging
import os
import re
import secrets
import shutil
import subprocess
from datetime import UTC, datetime
from pathlib import Path
from urllib.parse import urlsplit

import httpx
from playwright.sync_api import Error as BrowserError
from playwright.sync_api import sync_playwright

TRACE = "X-RealEnv-Trace"
LABEL = {"ui": "前端显示", "log": "后端日志", "db": "数据库状态"}


def profile(base):
    path = os.getenv("REALENV_EVIDENCE_CONFIG")
    if not path or not base or urlsplit(base).hostname != "127.0.0.1":
        return {}
    try:
        source = json.loads(Path(path).read_text(encoding="utf8")).get(base)
        return source if isinstance(source, dict) else {}
    except (OSError, ValueError, AttributeError):
        logging.getLogger(__name__).warning("Cannot read local evidence configuration")
        return {}


def page_state(base, page_path, trace):
    if not re.fullmatch(r"/[A-Za-z0-9_/-]+", page_path) or "//" in page_path:
        raise ValueError("Invalid observation page")
    url = base + page_path + "?trace=" + trace
    # No sessions, service workers, redirects or external assets in the evidence view.
    with httpx.stream("GET", url, timeout=3, trust_env=False, follow_redirects=False) as reply:
        reply.raise_for_status()
        html = bytearray()
        for chunk in reply.iter_bytes(8192):
            html.extend(chunk)
            if len(html) > 524288:
                raise ValueError("Page too large")
    with sync_playwright() as pw:
        browser = pw.chromium.launch(
            channel=os.getenv("REALENV_BROWSER", "chrome"), timeout=6000
        )
        try:
            page = browser.new_page(service_workers="block")
            page.set_default_timeout(2500)
            page.route("**/*", lambda route: route.abort())
            page.set_content(
                """<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'">"""
                + html.decode("utf8"),
                wait_until="domcontentloaded",
            )
            node = page.locator(f'[data-realenv-trace="{trace}"][data-realenv-state]')
            node.wait_for(state="visible")
            return node.inner_text().strip()
        finally:
            browser.close()


def log_events(path, trace):
    # The caller issues a fresh random trace per case. Never return raw log lines.
    with Path(path).open("rb") as stream:
        stream.seek(0, 2)
        if stream.tell() > 1048576:
            stream.seek(-1048576, 2)
            stream.readline(1048576)
        else:
            stream.seek(0)
        lines = stream.read(1048576).splitlines()
    events = []
    for line in lines:
        if trace.encode() not in line:
            continue
        row = json.loads(line)
        if (
            isinstance(row, dict)
            and row.get("traceId") == trace
            and isinstance(row.get("event"), str)
        ):
            events.append(row["event"])
    return events


def database_state(config, trace):
    executable = shutil.which("psql", path=os.getenv("PG_BIN"))
    if not executable or not isinstance(config, dict):
        raise ValueError("PostgreSQL client not configured")
    if any(
        not re.fullmatch(r"[a-zA-Z_][a-zA-Z0-9_]{0,62}", config[k])
        for k in ("user", "database", "schema")
    ):
        raise ValueError("Invalid PostgreSQL source")
    env = {
        k: v
        for k, v in os.environ.items()
        if k.upper() in {"PATH", "SYSTEMROOT", "TEMP", "TMP", "LANG"}
    }
    env.update(
        PGPASSFILE=config["passfile"],
        PGCLIENTENCODING="UTF8",
        PGCONNECT_TIMEOUT="2",
        PGOPTIONS="-c default_transaction_read_only=on -c statement_timeout=1500",
    )
    query = """select to_json(left(state, 301)) from :"schema".realenv_observations
               where trace_id = :'trace' limit 2;"""
    result = subprocess.run(
        [
            executable,
            "-X",
            "-w",
            "-qAt",
            "-h",
            "127.0.0.1",
            "-p",
            str(int(config["port"])),
            "-d",
            config["database"],
            "-U",
            config["user"],
            "-v",
            "ON_ERROR_STOP=1",
            "-v",
            "trace=" + trace,
            "-v",
            "schema=" + config["schema"],
            "-f",
            "-",
        ],
        env=env,
        input=query.encode(),
        capture_output=True,
        timeout=4,
        check=True,
    )
    rows = result.stdout.splitlines()
    return json.loads(rows[0]) if len(rows) == 1 else None


def observe(base, config, trace, source, expected, target):
    result = {"source": source, "expected": expected, "status": "INSUFFICIENT"}
    if not config.get(source):
        return dict(result, status="UNAVAILABLE", actual="该环境未接入采集源")
    if not target:
        return dict(result, actual="文档中缺少可比对的目标值")
    result["target"] = target
    try:
        if source == "ui":
            value = page_state(base, config[source], trace)
        elif source == "db":
            value = database_state(config[source], trace)
        else:
            events = log_events(config[source], trace)
            # Unrelated events do not prove a required event failed.
            value = target if target in events else None
    except (
        OSError,
        ValueError,
        KeyError,
        TypeError,
        subprocess.SubprocessError,
        httpx.HTTPError,
        BrowserError,
    ) as exc:
        logging.getLogger(__name__).warning(
            "Unavailable %s observation (%s)", source, type(exc).__name__
        )
        return dict(result, actual="采集失败，请检查数据源、页面或关联字段")
    if not isinstance(value, str) or not value.strip() or len(value) > 300:
        return dict(result, actual="未找到可唯一核对的关联证据")
    match = value == target
    visible = (
        value
        if match or (isinstance(config.get("display"), list) and value in config["display"])
        else "与预期不符（内容已隐藏）"
    )
    digest = hashlib.sha256(json.dumps([trace, source, value]).encode()).hexdigest()
    return dict(
        result,
        status="PASS" if match else "FAIL",
        actual=visible,
        evidenceId=digest[:20],
        observedAt=datetime.now(UTC).isoformat(),
    )


class Observations:
    def __init__(self, base, steps):
        self.base = base
        self.config = profile(base)
        self.steps = {
            s["caseId"]: s
            for s in steps
            if s.get("checks") and not s["authorization"].get("load")
        }
        self.traces = {key: secrets.token_hex(16) for key in self.steps}

    def headers(self, case, headers):
        if not self.config or case not in self.steps:
            return headers
        return {
            **{k: v for k, v in headers.items() if k.lower() != TRACE.lower()},
            TRACE: self.traces[case],
        }

    def evaluate(self, results):
        for row in results:
            key = row["caseId"]
            step = self.steps.get(key)
            if not step:
                continue
            checks = [
                observe(
                    self.base,
                    self.config,
                    self.traces[key],
                    source,
                    text,
                    (step.get("signals") or {}).get(source),
                )
                for source, text in step["checks"].items()
            ]
            row.update(
                originalVerdict=row["verdict"],
                originalReason=row["reason"],
                checks=checks,
                traceId=self.traces[key],
            )
            if row["verdict"] == "FAIL":
                continue
            failed = next((c for c in checks if c["status"] == "FAIL"), None)
            missing = next((c for c in checks if c["status"] != "PASS"), None)
            if failed:
                row.update(verdict="FAIL", reason=LABEL[failed["source"]] + "与预期不符")
            elif missing:
                row.update(verdict="INSUFFICIENT", reason=LABEL[missing["source"]] + "证据不足")
