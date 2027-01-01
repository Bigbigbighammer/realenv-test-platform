"""Isolated order service, rendered confirmation, JSONL log and disposable PostgreSQL schema."""

import argparse
import json
import os
import re
import secrets
import tempfile
import threading
from contextlib import contextmanager
from http.server import ThreadingHTTPServer
from pathlib import Path

import postgres
from business_smoke import Orders, exercise
from playwright.sync_api import sync_playwright
from workflow_smoke import require_fixture

CONFIG = postgres.BASE.parent / "order-evidence.json"


@contextmanager
def sources():
    require_fixture()
    schema = "sample_" + secrets.token_hex(8)
    password = (postgres.BASE / "app.key").read_text().strip()

    def sql(query):
        postgres.run(
            "psql",
            "-X",
            "-w",
            "-h",
            "127.0.0.1",
            "-p",
            str(postgres.PORT),
            "-U",
            "realenv",
            "-d",
            "realenv",
            "-v",
            "ON_ERROR_STOP=1",
            "-c",
            query,
            env={**os.environ, "PGPASSWORD": password},
            capture_output=True,
        )

    with tempfile.TemporaryDirectory(dir=postgres.BASE.parent) as folder:
        secret = Path(folder) / "pgpass"
        secret.touch(mode=0o600)
        secret.write_text(
            f"127.0.0.1:{postgres.PORT}:realenv:realenv:{password}\n", encoding="ascii"
        )
        log = Path(folder) / "orders.jsonl"
        config = {
            "http://127.0.0.1:17946/v1": {
                "ui": "/confirmation",
                "log": str(log),
                "display": ["REJECTED"],
                "db": {
                    "database": "realenv",
                    "schema": schema,
                    "user": "realenv",
                    "port": postgres.PORT,
                    "passfile": str(secret),
                },
            }
        }
        with CONFIG.open("x", encoding="utf8") as stream:
            json.dump(config, stream)
        try:
            sql(
                f"create schema {schema}; create table {schema}.orders(trace_id text primary key,state text); create view {schema}.realenv_observations as select trace_id,state from {schema}.orders"
            )
            try:

                def create(trace, verdict):
                    assert re.fullmatch("[0-9a-f]{32}", trace)
                    state = "REJECTED" if verdict == "FAIL" else "CREATED"
                    sql(f"insert into {schema}.orders values ('{trace}','{state}')")
                    with log.open("a", encoding="utf8") as stream:
                        event = {
                            "traceId": trace if verdict != "INSUFFICIENT" else "other",
                            "event": "order.created",
                        }
                        print(json.dumps(event), file=stream)

                yield create
            finally:
                sql(
                    f"drop view {schema}.realenv_observations; drop table {schema}.orders; drop schema {schema}"
                )
        finally:
            CONFIG.unlink()


class ObservedOrders(Orders):
    def do_POST(self):
        self.server.trace = self.headers["X-RealEnv-Trace"]
        self.server.create(self.server.trace, self.server.verdict)
        self.serve()

    def do_GET(self):
        if self.path == "/v1/confirmation?trace=" + self.server.trace:
            self.send_response(200)
            self.end_headers()
            self.wfile.write(
                (
                    f'<main data-realenv-trace="{self.server.trace}" data-realenv-state></main>'
                    "<script>document.querySelector('main').textContent='订单已创建'</script>"
                ).encode()
            )
        else:
            self.serve()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--local", required=True, action="store_true")
    parser.parse_args()
    with (
        sources() as create,
        ThreadingHTTPServer(("127.0.0.1", 17946), ObservedOrders) as server,
        sync_playwright() as pw,
    ):
        server.calls = []
        server.reject = False
        server.create = create
        threading.Thread(target=server.serve_forever, daemon=True).start()
        browser = pw.chromium.launch(channel="chrome", headless=True)
        try:
            for verdict in ["PASS", "FAIL", "INSUFFICIENT"]:
                server.verdict = verdict
                page = browser.new_page()
                exercise(page, False, verdict)
                page.close()
                print("Verified", verdict, flush=True)
        finally:
            browser.close()
            server.shutdown()
