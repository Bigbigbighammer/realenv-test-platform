"""Launch the local single-user workspace with fresh process-local tokens."""

import os
import secrets
import socket
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

from postgres import database

ROOT = Path(__file__).resolve().parents[1]
flags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
children = []
user, service = secrets.token_hex(32), secrets.token_hex(32)
executor = secrets.token_hex(32)
review_file = ROOT / ".local" / "review.token"


def start(directory, args, **env):
    child_env = dict(os.environ)
    child_env.pop("REALENV_REVIEWER_TOKEN", None)
    if directory != "planner":
        for key in list(child_env):
            if key.startswith("REALENV_AUTH_"):
                del child_env[key]
    if directory != "control":
        for key in list(child_env):
            if key.startswith(
                (
                    "REALENV_DB_",
                    "PGPASSWORD",
                    "REALENV_MEMBER_",
                    "REALENV_EXECUTOR_TOKEN",
                    "REALENV_USER_TOKEN",
                    "REALENV_SERVICE_TOKEN",
                )
            ):
                del child_env[key]
    if directory != "planner" or "lab_worker.py" in args:
        for key in list(child_env):
            if key.startswith("REALENV_LLM_") or key.endswith("_API_KEY"):
                del child_env[key]
    children.append(
        subprocess.Popen(
            args, cwd=ROOT / directory, env={**child_env, **env}, creationflags=flags
        )
    )


def wait_for(url, headers=None):
    for _ in range(100):
        if any(p.poll() is not None for p in children):
            raise RuntimeError("A service exited during startup")
        try:
            with urllib.request.urlopen(
                urllib.request.Request(url, headers=headers or {}), timeout=1
            ):
                return
        except OSError:
            time.sleep(0.4)
    raise TimeoutError(url)


if __name__ == "__main__":
    stop = ROOT / ".local" / "stop"
    stop.parent.mkdir(exist_ok=True)
    if "--stop" in sys.argv:
        stop.touch()
        sys.exit(0)
    for port in (18080, 18081, 15173):
        with socket.socket() as sock:
            if sock.connect_ex(("127.0.0.1", port)) == 0:
                sys.exit(f"Local port {port} is busy")
    stop.unlink(missing_ok=True)
    marker = ROOT / ".local" / "model-fixture"
    marker.unlink(missing_ok=True)
    model_env = {}
    if "--fixture-model" in sys.argv:
        from model_fixture import start_fixture

        model_env = start_fixture()
        print("Using local synthetic model fixture only", flush=True)
    db = database()
    reviewer = secrets.token_hex(32)
    # Local role simulation only. Keep the review token outside Vite's served roots.
    review_file.unlink(missing_ok=True)
    with open(
        review_file, "x", opener=lambda path, flags: os.open(path, flags, 0o600)
    ) as token:
        token.write(reviewer)
    try:
        start(
            "planner",
            [
                sys.executable,
                "-m",
                "uvicorn",
                "main:app",
                "--host",
                "127.0.0.1",
                "--port",
                "18081",
            ],
            REALENV_SERVICE_TOKEN=service,
            LANGCHAIN_TRACING_V2="false",
            LANGSMITH_TRACING="false",
            **model_env,
        )
        home = ROOT / ".local" / "jmeter-home"
        if home.is_file():
            os.environ.setdefault(
                "JMETER_HOME", home.read_text(encoding="utf8").strip()
            )
        start(
            "control",
            [
                "java",
                "-Dfile.encoding=UTF-8",
                "-Duser.timezone=UTC",
                "-jar",
                "target/control-0.1.0.jar",
            ],
            **db,
            REALENV_SERVICE_TOKEN=service,
            REALENV_USER_TOKEN=user,
            REALENV_REVIEWER_TOKEN=reviewer,
            REALENV_LOCAL_STAGES="true" if os.environ.get("JMETER_HOME") else "false",
            REALENV_EXECUTOR_TOKEN=executor,
        )
        wait_for("http://127.0.0.1:18081/health")
        wait_for(
            "http://127.0.0.1:18080/api/v1/projects",
            {"Authorization": "Bearer " + user},
        )
        if os.environ.get("JMETER_HOME"):
            if not (
                Path(os.environ["JMETER_HOME"]) / "bin" / "ApacheJMeter.jar"
            ).is_file():
                raise RuntimeError("Check JMETER_HOME for Apache JMeter 5.6.3")
            monitor = ROOT / ".local" / "lab-monitor.json"
            if not monitor.exists():
                monitor.write_text(
                    '{"healthy":true,"isolated":true,"backgroundRps":0}',
                    encoding="utf8",
                )
            start(
                "planner",
                [sys.executable, "lab_worker.py"],
                REALENV_EXECUTOR_TOKEN=executor,
            )
        start("web", ["node", "node_modules/vite/bin/vite.js"], REALENV_USER_TOKEN=user)
        wait_for("http://127.0.0.1:15173/api/v1/projects", {"X-RealEnv": "workbench"})
        if model_env:
            marker.touch()
        print("Ready at http://127.0.0.1:15173  |  Ctrl+C to stop", flush=True)
        while all(p.poll() is None for p in children):
            if stop.exists():
                sys.exit(0)
            time.sleep(1)
        raise RuntimeError("A service stopped")
    except KeyboardInterrupt:
        pass
    finally:
        marker.unlink(missing_ok=True)
        review_file.unlink(missing_ok=True)
        for child in reversed(children):
            if child.poll() is None:
                child.terminate()
            child.wait()
