"""Run against tools/dev.py --fixture-model with only the loopback order service authorized."""

import argparse
import json
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from playwright.sync_api import expect, sync_playwright
from smoke import api, post
from workflow_smoke import require_fixture

PRD = """## AC-01 创建订单并查询
角色：买家
操作：创建订单后读取详情
预期：返回 200
## AC-02 订单列表
角色：买家
操作：查询订单列表
预期：返回 200
"""
API = """## AC-01
POST /orders
提取：id=$.data.id
GET /orders/{id}
## AC-02
GET /orders
只读：GET /orders
"""


class Orders(BaseHTTPRequestHandler):
    def serve(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        self.server.calls.append(
            (self.command, self.path, self.headers.get("X-Team"), body)
        )
        self.send_response(
            422 if self.server.reject else (201 if self.command == "POST" else 200)
        )
        self.end_headers()
        self.wfile.write(b'{"data":{"id":"order-17"}}')

    do_POST = do_GET = serve


def exercise(page, reject, evidence=None):
    require_fixture()
    project = post("projects", 201, json={"name": "订单隔离 " + uuid.uuid4().hex[:8]})[
        "id"
    ]
    root = "projects/" + project
    manifest = [
        {"path": key + "/" + key + ".md", "kind": key} for key in ("PRD", "API")
    ]
    prd = PRD
    if evidence:
        prd = prd.replace(
            "## AC-02",
            "页面应显示「订单已创建」\n后端日志应记录「order.created」\n数据库应保存「CREATED」\n## AC-02",
        )
    version = post(
        root + "/sources",
        201,
        data={"manifest": json.dumps(manifest)},
        files=[
            ("files", ("PRD.md", prd.encode())),
            ("files", ("API.md", API.encode())),
        ],
    )["versionId"]
    job = post(
        root + "/plans",
        202,
        headers={"Idempotency-Key": uuid.uuid4().hex},
        json={"versionId": version, "strategy": "C", "useKnowledge": False},
    )["jobId"]
    for _ in range(60):
        state = api.get("jobs/" + job).json()
        if state["status"] in ("SUCCEEDED", "FAILED"):
            break
        time.sleep(0.25)
    assert state["status"] == "SUCCEEDED", state
    print(project, flush=True)
    post(
        root + "/targets",
        json={
            "name": "订单测试",
            "protocol": "http",
            "address": "127.0.0.1",
            "port": 17946,
            "basePath": "/v1",
            "variables": {"team": "orders"},
            "headers": {"X-Team": "${team}"},
            "auth": "none",
            "credential": "",
            "revision": 0,
        },
    )
    page.set_default_timeout(9000)
    page.goto("http://127.0.0.1:15173/?project=" + project + "&view=documents")

    def button(label):
        return page.get_by_role("button", name=label, exact=True)

    expect(page.locator(".documents pre")).to_contain_text("创建订单")
    page.locator(".doclist button").filter(has_text="API.md").click()
    expect(page.locator(".documents pre")).to_contain_text("/orders")
    button("基于此版修改").click()
    expect(page.get_by_role("dialog")).to_contain_text("共 2 / 32")
    page.keyboard.press("Escape")
    button("返回工作台").click()
    page.locator(".grid.row").first.click()
    expect(page.locator(".steps").first).to_contain_text("JSON 请求体")
    expect(page.locator(".steps").first).to_contain_text("quantity")
    for index in (1, 2, 3):
        page.locator("nav").get_by_role("button", name="执行测试", exact=True).click()
        button(f"执行第 {index} 阶段").click()
        if reject:
            expect(page.locator(".report")).to_contain_text(
                "返回 HTTP 422", timeout=45000
            )
            return
        verdict = evidence if evidence and index == 1 else "PASS"
        expect(page.locator(".report ." + verdict)).to_have_count(1, timeout=45000)
        with page.expect_download() as saved:
            button("导出阶段报告").click()
        data = json.loads(saved.value.path().read_text(encoding="utf8"))
        assert len(data["progress"]["mapping"]) == [2, 1, 12][index - 1]
        if evidence and index == 1:
            row = next(r for r in data["report"]["results"] if r["verdict"] == verdict)
            assert row["originalVerdict"] == "PASS"
            checks = {c["source"]: c["status"] for c in row["checks"]}
            assert checks == {
                "base": "PASS",
                "ui": "PASS",
                "log": "INSUFFICIENT" if evidence == "INSUFFICIENT" else "PASS",
                "db": "FAIL" if evidence == "FAIL" else "PASS",
            }, row
            assert row["actual"]["httpStatus"] == ["201", "200"]
            if evidence != "PASS":
                return
        button("最终报告").click()
        expect(
            button("导出草稿 JSON" if index < 3 else "导出最终报告 JSON")
        ).to_be_visible()
    with page.expect_download() as saved:
        button("导出最终报告 JSON").click()
    parts = json.loads(saved.value.path().read_text(encoding="utf8"))["parts"]
    assert len(parts) == 3
    if evidence:
        assert any(
            c.get("evidenceId") for r in parts[0]["results"] for c in r["checks"]
        )
        assert all(len(r["checks"]) == 1 for r in parts[-1]["results"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--local", action="store_true", required=True)
    parser.add_argument("--reject", action="store_true")
    args = parser.parse_args()
    with (
        ThreadingHTTPServer(("127.0.0.1", 17946), Orders) as server,
        sync_playwright() as pw,
    ):
        server.calls = []
        server.reject = args.reject
        threading.Thread(target=server.serve_forever, daemon=True).start()
        browser = pw.chromium.launch(channel="chrome", headless=True)
        page = browser.new_page()
        try:
            exercise(page, args.reject)
        finally:
            browser.close()
            server.shutdown()
        if args.reject:
            assert len(server.calls) == 1 and server.calls[0][0] == "POST"
            print("Verified rejection stops dependent requests")
            raise SystemExit(0)
        assert (
            server.calls
            == [
                (
                    "POST",
                    "/v1/orders?notify=false",
                    "orders",
                    json.dumps(
                        {"items": [{"sku": "fixture", "quantity": 2}], "team": "orders"}
                    ).encode(),
                ),
                ("GET", "/v1/orders/order-17?order=order-17", "orders", b""),
            ]
            + [("GET", "/v1/orders", "orders", b"")] * 13
        )
        print("Verified order flow, documents, 15 samples and final report")
