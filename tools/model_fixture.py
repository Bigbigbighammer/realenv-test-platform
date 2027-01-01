"""Loopback Chat Completions fixture for the synthetic file-service browser tests."""

import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread


def decision(item, evidence):
    code = item["criterion"]
    refs = {k: v for k, v in evidence.items() if v["code"] == code}
    routes = [key for ref in refs.values() for key in ref["routes"]]
    checks = {
        key: line
        for key, prefix in (("ui", "页面应"), ("log", "后端日志应"), ("db", "数据库应"))
        for line in item["lines"]
        if line.startswith(prefix)
    }
    steps = [
        {"routeId": route, "instruction": item["title"], "dependsOn": [i] if i else []}
        for i, route in enumerate(routes)
    ]
    if [path for ref in refs.values() for path in ref["routes"].values()] == [
        "POST /orders",
        "GET /orders/{id}",
    ]:
        steps[0]["jsonBody"] = {
            "items": [{"sku": "fixture", "quantity": 2}],
            "team": "${team}",
        }
        steps[0]["inputs"] = {"notify": False}
        steps[1]["inputs"] = {"order": "${response.id}"}
    signals = {
        source: text.split("「")[1].split("」")[0]
        for source, text in checks.items()
        if "「" in text and "」" in text
    }
    return {
        "signals": signals,
        "criterion": code,
        "links": [{"ref": key, "reason": "样例同一验收条件"} for key in refs],
        "checks": checks,
        "reviewSteps": [],
        "scenarios": []
        if code == "AC-09"
        else [{"kind": "NORMAL", "title": item["title"], "steps": steps}],
    }


class Fixture(BaseHTTPRequestHandler):
    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        data = json.loads(request["messages"][1]["content"])
        if "count" in data:
            result = {
                "observations": ["本机样例采样完成"],
                "hypotheses": ["可能存在预热影响"],
                "checks": ["核对采样窗口"],
                "targetRps": 2,
                "concurrency": 1,
                "durationSeconds": 3,
            }
        elif "documents" in data and "criteria" in data:
            result = {
                "decisions": [decision(c, data["evidence"]) for c in data["criteria"]]
            }
        else:
            self.send_error(400)
            return
        content = json.dumps(result, ensure_ascii=False)
        body = json.dumps({"choices": [{"message": {"content": content}}]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(body)


def start_fixture():
    server = ThreadingHTTPServer(("127.0.0.1", 0), Fixture)
    Thread(target=server.serve_forever, daemon=True).start()
    return {
        "REALENV_LLM_BASE_URL": f"http://127.0.0.1:{server.server_port}",
        "REALENV_LLM_MODEL": "local-fixture",
        "REALENV_LLM_API_KEY": "",
    }
