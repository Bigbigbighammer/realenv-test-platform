"""Opt-in check for the loopback HTTP adapter, with disposable authentication only."""

import argparse
import json
import os
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from lab_smoke import prepare
from playwright.sync_api import expect, sync_playwright


def exercise(page, project, observations):
    def button(name):
        return page.get_by_role("button", name=name, exact=True)

    page.goto("http://127.0.0.1:15173/?project=" + project + "&view=environments")
    button("新增环境").click()
    page.get_by_label("环境名称").fill("隔离 HTTP")
    page.get_by_label("连接方式").select_option("http")
    page.get_by_label("端口", exact=True).fill("19091")
    page.get_by_label("基础路径").fill("/${TEAM}")
    page.get_by_label("认证方式").select_option("bearer")
    page.get_by_label("密钥引用").fill("REALENV_AUTH_SMOKE")
    button("添加环境变量").click()
    page.get_by_label("环境变量名称1").fill("TEAM")
    page.get_by_label("环境变量值1").fill("test")
    button("添加请求头").click()
    page.get_by_label("请求头名称1").fill("X-Team")
    page.get_by_label("请求头值1").fill("${TEAM}")
    button("保存环境").click()
    card = page.locator("article").filter(has_text="隔离 HTTP")
    card.get_by_text("编辑").click()
    page.get_by_label("环境变量值1").fill("smoke")
    button("保存环境").click()
    card.get_by_text("连接测试").click()
    expect(card).to_contain_text("连接成功")
    button("返回工作台").click()
    button("执行测试").click()
    page.get_by_label("执行环境").select_option(label="隔离 HTTP")
    row = page.locator(".board .row").nth(1)
    row.get_by_text("脚本").click()
    page.locator(".board").get_by_text("预览 JMeter 脚本").click()
    with page.expect_download() as preview:
        button("下载 JMX").click()
    xml = preview.value.path().read_text(encoding="utf8")
    assert "X-Team" in xml and "Authorization" in xml and "127.0.0.1:19091/smoke" in xml
    button("执行第 2 阶段").click()
    expect(page.locator(".report .PASS")).to_have_count(1, timeout=45000)
    with page.expect_download() as saved:
        button("下载 jmx").click()
    assert xml == saved.value.path().read_text(encoding="utf8")
    with page.expect_download() as report:
        button("导出阶段报告").click()
    assert (
        json.loads(report.value.path().read_text(encoding="utf8"))["approval"]["scope"][
            "target"
        ]["revision"]
        == 2
    )
    assert observations == [
        ("HEAD", "/smoke", True),
        ("GET", "/smoke/files/demo-file/download", True),
    ], observations
    button("环境配置").click()
    page.once("dialog", lambda dialog: dialog.accept())
    card.get_by_text("删除").click()
    expect(card).to_have_count(0)
    button("返回工作台").click()
    expect(page.locator(".report .PASS")).to_have_count(1)
    print("Verified HTTP settings, stage, script, deletion and history", project)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--local", action="store_true", required=True)
    parser.parse_args()
    observations = []

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def serve(self):
            ok = self.headers.get("X-Team") == "smoke" and self.headers.get(
                "Authorization", ""
            ).startswith("Bearer ")
            observations.append((self.command, self.path, ok))
            self.send_response((204 if self.command == "HEAD" else 403) if ok else 401)
            self.end_headers()

        do_HEAD = do_GET = serve

    with (
        ThreadingHTTPServer(("127.0.0.1", 19091), Handler) as server,
        sync_playwright() as pw,
    ):
        threading.Thread(target=server.serve_forever, daemon=True).start()
        browser = pw.chromium.launch(
            channel=os.getenv("REALENV_BROWSER", "chrome"), headless=True
        )
        try:
            project, _, _ = prepare()
            page = browser.new_page()
            page.set_default_timeout(7500)
            exercise(page, project, observations)
        finally:
            browser.close()
            server.shutdown()
