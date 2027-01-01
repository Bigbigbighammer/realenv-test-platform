"""Single-machine worker with a per-run admission gateway."""

import json
import os
import secrets
import subprocess
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import httpx

import business_http
from jmeter_plan import (
    DOWNLOAD,
    PREVIEW,
    UPLOAD,
    compile_jmx,
    mapping,
    measurements,
    phase_results,
    rate,
    schedule,
    verdicts,
)
from lab_target import ConfigurationError, forward, header_properties, resolve
from observations import Observations

ROOT = Path(__file__).resolve().parents[1]
MONITOR = ROOT / ".local" / "lab-monitor.json"


def allowance(max_rps):
    try:
        data = json.loads(MONITOR.read_text(encoding="utf8"))
    except (ValueError, OSError) as exc:
        print("Isolation telemetry unavailable:", type(exc).__name__, flush=True)
        return 0
    if (
        not isinstance(data, dict)
        or data.get("isolated") is not True
        or data.get("healthy") is not True
    ):
        return 0
    return rate(100, 20, data.get("backgroundRps"), max_rps)


class Browser:
    def __init__(self, steps, variant):
        self.observed = {}
        self.pages = {}
        self.variant = variant
        self.steps = steps
        self.ready = threading.Event()
        self.done = threading.Event()
        self.uploads = {}
        self.thread = threading.Thread(target=self.watch, daemon=True)

    def start(self):
        if any(
            (s.get("assertion") or {}).get("metric") == "visibleDelayMs" for s in self.steps
        ):
            self.thread.start()
            self.ready.wait(10)

    def watch(self):
        try:
            from playwright.sync_api import sync_playwright

            with sync_playwright() as p:
                browser = p.chromium.launch(
                    channel=os.getenv("REALENV_BROWSER", "chrome"), headless=True
                )
                for step in self.steps:
                    check = step.get("assertion") or {}
                    if check.get("metric") != "visibleDelayMs":
                        continue
                    page = browser.new_page()
                    page.set_content(
                        "<main><img hidden alt=\"preview\" src=\"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='20' height='20'%3E%3Crect width='20' height='20' fill='teal'/%3E%3C/svg%3E\"></main>"
                    )
                    self.pages[step["caseId"]] = (page, check["value"])
                self.ready.set()
                activated = set()
                while (
                    not self.done.is_set()
                    or (set(self.uploads) & self.pages.keys()) - self.observed.keys()
                ):
                    for case, (started, file_id) in list(self.uploads.items()):
                        if case not in self.pages or case in self.observed:
                            continue
                        if self.variant == "interrupted":
                            self.observed[case] = {"browser": "interrupted"}
                            continue
                        page, limit = self.pages[case]
                        elapsed = round((time.monotonic() - started) * 1000)
                        if case not in activated:
                            delay = limit + 500 if self.variant == "slow" else 120
                            page.evaluate(
                                """([id,delay])=>setTimeout(()=>{
                              const image=document.querySelector('img');
                              image.dataset.file=id; image.hidden=false;
                            },delay)""",
                                [file_id, delay],
                            )
                            activated.add(case)
                        if page.locator('img[data-file="' + file_id + '"]').is_visible():
                            self.observed[case] = {
                                "browser": "visible",
                                "visibleDelayMs": round((time.monotonic() - started) * 1000),
                            }
                        elif elapsed >= min(limit, 15000):
                            self.observed[case] = {
                                "browser": "timeout" if limit <= 15000 else "interrupted"
                            }
                    time.sleep(0.015)
                browser.close()
        except Exception as exc:
            print("Browser observation unavailable:", type(exc).__name__, flush=True)
        finally:
            self.ready.set()


class Fixture:
    def __init__(self, client, run, worker, steps, stop):
        self.client = client
        self.prefix = f"lab/{run}/"
        self.worker = worker
        self.steps = steps
        self.samples = schedule(steps)
        self.auth = steps[0]["authorization"]
        self.target = self.auth["scope"].get("target") or {}
        self.base, self.headers = resolve(self.target)
        self.evidence = Observations(self.base, steps)
        self.variant = self.auth["scope"]["samples"][0]
        self.session = secrets.token_hex(16)
        self.stop = stop
        self.fault_cases = {
            s["caseId"]
            for s in steps
            if self.variant.startswith("defect-")
            and s.get("criterion") == "AC-" + self.variant.removeprefix("defect-")
        }
        self.requests = {s["caseId"]: s.get("requests") or [] for s in steps}
        self.outputs = {key: {} for key in self.requests}
        # Resolve every static parameter before the first potential write.
        for sample in self.samples:
            if sample.business:
                step = self.requests[sample.case][sample.number - 1]
                placeholders = {
                    (binding["stepNo"], binding["responsePath"]): "pending"
                    for binding in step.get("bindings", {}).values()
                }
                try:
                    business_http.prepare(step, self.target.get("variables", {}), placeholders)
                except (KeyError, ValueError) as exc:
                    raise ConfigurationError(
                        "请检查路径参数、输入类型及环境变量，未发送业务请求"
                    ) from exc
        self.files = {}
        self.browser = Browser(steps, self.variant)
        self.lock = threading.Lock()
        self.next_at = 0
        self.halted = False
        self.failure = ""
        self.arrivals = set()

    def handler(self):
        fixture = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def serve(self):
                try:
                    status, body = fixture.handle(self)
                except (ValueError, KeyError, IndexError, httpx.HTTPError, OSError):
                    fixture.halted = True
                    status, body = 503, {}
                content = json.dumps(body).encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(content)))
                self.end_headers()
                self.wfile.write(content)

            do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = serve

        return Handler

    def handle(self, handler):
        _, session, number, path = handler.path.split("/", 3)
        if not secrets.compare_digest(self.session, session) or not number.isdigit():
            return 404, {}
        if any(handler.headers.get(name) != value for name, value in self.headers.items()):
            self.halted = True
            return 400, {}
        index = int(number)
        sample = self.samples[index]
        target = sample.route.replace("{id}", self.files.get(sample.case, "demo-file"))
        if sample.business:
            target = sample.route.split()[0] + " " + business_http.gateway_path(sample.route)
        size = int(handler.headers.get("Content-Length", 0))
        if handler.command + " /" + path != target or not 0 <= size <= 64:
            self.halted = True
            return 400, {}
        if sample.route == UPLOAD and handler.rfile.read(size) != b"fixture-image":
            return 400, {}
        if sample.business:
            steps = self.requests[sample.case]
            request = business_http.prepare(
                steps[sample.number - 1],
                self.target.get("variables", {}),
                self.outputs[sample.case],
            )
            size = len(request.body) + len(request.path.encode())
        else:
            size += len(path.encode()) + 1
        with self.lock:
            if index in self.arrivals:
                self.halted = True
                return 409, {}
            self.arrivals.add(index)
            for _ in range(100):
                capacity = allowance(self.auth["budget"]["maxRps"])
                if self.stop.is_set() or self.halted or capacity <= 0:
                    self.halted = True
                    return 503, {}
                if time.monotonic() < self.next_at:
                    time.sleep(0.02)
                    continue
                permit = {
                    "workerId": self.worker,
                    "caseId": sample.case,
                    "ordinal": index,
                    "route": sample.route,
                    "bytes": size,
                }
                decision = (
                    self.client.post(self.prefix + "admit", json=permit)
                    .raise_for_status()
                    .json()["decision"]
                )
                if decision == "ALLOW":
                    self.next_at = time.monotonic() + 1 / capacity
                    break
                if decision != "WAIT":
                    self.halted = True
                    return 429, {}
                time.sleep(0.02)
            else:
                self.halted = True
                return 503, {}
        error = True
        try:
            if not allowance(self.auth["budget"]["maxRps"]) or self.stop.is_set():
                self.halted = True
                return 503, {}
            if sample.business:
                required = {
                    binding["responsePath"]
                    for step in steps
                    for binding in step.get("bindings", {}).values()
                    if binding["stepNo"] == sample.number
                }
                label = f"采样器 step-{index}（用例第 {sample.number} 步）"
                try:
                    code, values = business_http.send(
                        self.base,
                        self.evidence.headers(sample.case, self.headers),
                        request,
                        required,
                    )
                except (httpx.HTTPError, OSError):
                    self.failure = label + "连接失败或超时，请检查环境配置"
                    raise
                except (ValueError, KeyError):
                    self.failure = label + "响应超限或无法提取依赖字段，请核对接口契约"
                    raise
                for key, value in values.items():
                    self.outputs[sample.case][sample.number, key] = value
                error = code != sample.expected if sample.expected else not 200 <= code < 300
                if error and sample.number < len(steps):
                    self.failure = label + f"返回 HTTP {code}，已停止后续步骤"
                    self.halted = True
                return code, {}
            if self.base:
                code, body = forward(
                    self.base,
                    self.evidence.headers(sample.case, self.headers),
                    handler.command,
                    path,
                )
                if sample.route == UPLOAD and code == 200:
                    self.files[sample.case] = body["data"]["id"]
            elif sample.route == UPLOAD:
                file_id = secrets.token_hex(8)
                self.files[sample.case] = file_id
                self.browser.uploads[sample.case] = (time.monotonic(), file_id)
                code, body = 200, {"data": {"id": file_id}}
            elif sample.route == PREVIEW:
                code, body = (
                    200,
                    {
                        "status": "FAILED"
                        if self.variant == "bad-state" or sample.case in self.fault_cases
                        else "READY"
                    },
                )
            elif sample.route == DOWNLOAD:
                time.sleep(0.12 if self.variant == "slow" else 0.01)
                code, body = (
                    (
                        200
                        if self.variant == "denied-bypass" or sample.case in self.fault_cases
                        else 403
                    ),
                    {},
                )
            else:
                raise ValueError("not in fixture")
            error = code != sample.expected or body.get("status") == "FAILED"
            return code, body
        finally:
            self.client.post(
                self.prefix + "release",
                json={"ordinal": index, "workerId": self.worker, "error": error},
            ).raise_for_status()

    def execute(self):
        if not self.base:
            self.browser.start()
        with (
            tempfile.TemporaryDirectory() as location,
            ThreadingHTTPServer(("127.0.0.1", 0), self.handler()) as server,
        ):
            server.daemon_threads = False
            folder = Path(location)
            xml = compile_jmx(self.samples, self.target)
            (folder / "run.jmx").write_text(xml, encoding="utf8")
            (folder / "run.properties").write_text(
                f"session={self.session}\nport={server.server_port}\n"
                + header_properties(self.target, self.headers),
                encoding="ascii",
            )
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            interrupted = False
            try:
                self.run_jmeter(folder)
            except (TimeoutError, RuntimeError, OSError) as exc:
                print("Sampler stopped:", type(exc).__name__, flush=True)
                interrupted = True
            finally:
                server.shutdown()
                server.server_close()
                self.browser.done.set()
                created = len(self.files)
                self.files.clear()
                self.outputs.clear()
                cleanup = {
                    "gatewayOnly": bool(self.base),
                    "created": created,
                    "removed": created - len(self.files),
                    "remaining": len(self.files),
                }
            if self.browser.thread.is_alive():
                self.browser.thread.join(17)
            if interrupted:
                return {
                    "complete": False,
                    "reason": self.failure or "采样中止，核对授权与监控状态",
                    "cleaned": not self.files,
                    "cleanup": cleanup,
                }
            raw = (folder / "run.jtl").read_text(encoding="utf-8-sig")
            if self.session in raw or any(
                self.headers.get(k) and self.headers[k] in raw
                for k in ("Authorization", "X-API-Key")
            ):
                raise ValueError("Unexpected session in raw evidence")
            summary, rows = measurements(raw)
            results = verdicts(self.steps, self.samples, rows, self.browser.observed)
            self.evidence.evaluate(results)
            return {
                "summary": summary,
                "mapping": mapping(self.samples),
                "phases": phase_results(self.samples, rows),
                "cleanup": cleanup,
                "jtl": raw,
                "jmx": xml,
                "results": results,
                "cleaned": not self.files,
                "complete": len(rows) == len(self.samples) and not self.halted,
                "reason": self.failure or "隔离检查、授权、预算或采样完整性未通过",
            }

    def run_jmeter(self, folder):
        jar = Path(os.environ["JMETER_HOME"]) / "bin" / "ApacheJMeter.jar"
        args = [
            "java",
            "-Dfile.encoding=UTF-8",
            "-jar",
            str(jar),
            "-n",
            "-t",
            "run.jmx",
            "-q",
            "run.properties",
            "-l",
            "run.jtl",
            "-j",
            "run.log",
            "-Jjmeter.save.saveservice.url=false",
            "-Jjmeter.save.saveservice.output_format=csv",
            "-Jhttpclient4.retrycount=0",
            "-Jjmeterengine.nongui.port=0",
        ]
        clean = {
            k: v
            for k, v in os.environ.items()
            if k.upper()
            in {"PATH", "JAVA_HOME", "SYSTEMROOT", "TEMP", "TMP", "HOME", "USERPROFILE", "LANG"}
        }
        with subprocess.Popen(
            args, cwd=folder, env=clean, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
        ) as proc:
            deadline = time.monotonic() + 150
            while proc.poll() is None:
                if self.stop.wait(0.1) or self.halted or time.monotonic() > deadline:
                    proc.kill()
                    raise TimeoutError("JMeter interrupted")
            if proc.returncode:
                raise RuntimeError("JMeter failed")


def process(client, run):
    worker = secrets.token_hex(16)
    stop = threading.Event()

    def lease():
        return (
            client.post(f"runs/{run}/lease", json={"workerId": worker, "epoch": 1})
            .raise_for_status()
            .json()
        )

    work = lease()
    if work["stop"] or "steps" not in work:
        return

    def heartbeat():
        while not stop.wait(2):
            try:
                if not lease()["stop"] and allowance(30) > 0:
                    continue
            except (httpx.HTTPError, ValueError, OSError):
                print("Lost execution heartbeat", flush=True)
            stop.set()

    thread = threading.Thread(target=heartbeat, daemon=True)
    thread.start()
    try:
        data = Fixture(client, run, worker, work["steps"], stop).execute()
    except ConfigurationError as exc:
        data = {"complete": False, "reason": str(exc)}
    except Exception as exc:
        print("JMeter worker failed:", type(exc).__name__, flush=True)
        data = {"complete": False, "reason": "执行器中断，请检查 JMeter、隔离监控与采样文件"}
    finally:
        stop.set()
        thread.join(5)
    event = {
        "eventId": run,
        "opId": worker,
        "epoch": 1,
        "attemptNo": 1,
        "status": "SUCCEEDED" if data.pop("complete") else "FAILED",
        "observations": data,
    }
    client.post(f"runs/{run}/events", json=event).raise_for_status()


if __name__ == "__main__":
    with httpx.Client(
        base_url="http://127.0.0.1:18080/internal/v1/",
        timeout=4,
        trust_env=False,
        headers={"Authorization": "Bearer " + os.environ["REALENV_EXECUTOR_TOKEN"]},
    ) as api:
        while True:
            try:
                for run_id in api.get("lab/queue").raise_for_status().json():
                    process(api, run_id)
            except httpx.HTTPError as exc:
                print("Control API unavailable:", type(exc).__name__, flush=True)
            time.sleep(1)
