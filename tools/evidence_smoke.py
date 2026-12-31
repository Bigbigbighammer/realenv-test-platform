"""Exercise multi-document planning and local evidence snapshots with synthetic inputs."""

import argparse
import json
import os
import uuid

from playwright.sync_api import expect, sync_playwright
from workflow_smoke import ROOT


def exercise(page):
    def button(name):
        return page.get_by_role("button", name=name, exact=True)

    def stage(name):
        return page.locator("nav").get_by_role("button", name=name, exact=True)

    page.goto("http://127.0.0.1:15173/")
    button("新建项目").first.click()
    dialog = page.get_by_role("dialog")
    dialog.locator("input[maxlength='160']").fill("多文档核验 " + uuid.uuid4().hex[:10])
    for label, kind in [
        ("产品需求", "prd"),
        ("数据模型", "model"),
        ("参考代码", "code"),
    ]:
        dialog.get_by_label(label, exact=True).set_input_files(
            ROOT / "samples" / (kind + ".md")
        )
    picker = dialog.get_by_label("接口契约", exact=True)
    first, route, rest = (
        (ROOT / "samples/api.md")
        .read_text(encoding="utf-8")
        .partition("GET /files/{id}/preview")
    )

    def add(name, content):
        picker.set_input_files(
            {"name": name, "mimeType": "text/markdown", "buffer": content.encode()}
        )

    add("01-upload.md", first)
    add("01-upload.md", first)
    expect(dialog.get_by_role("alert")).to_contain_text("同名")
    add("02-preview.md", "## AC-07\n" + route + rest)
    button("移除 02-preview.md").click()
    expect(dialog).to_contain_text("已选 1 份")
    add("02-preview.md", "## AC-07\n" + route + rest)
    dialog.locator(".primary").click()
    expect(dialog.get_by_text("规划策略", exact=True)).to_be_visible()
    dialog.locator(".primary").click()
    expect(page.locator(".grid.row")).to_have_count(3, timeout=15000)
    for label in ["解析需求", "生成测试计划"]:
        stage(label).click()
        sources = page.locator("details.sources")
        expect(sources).to_contain_text("接口文档 · 2 份")
        expect(sources).to_contain_text("跨文档")
        sources.locator("details summary").first.click()
        expect(sources.get_by_text("POST /files", exact=True).first).to_be_visible()
    for channel in ["前端显示", "后端日志", "数据库状态"]:
        page.get_by_role("checkbox", name=channel).check()
        expect(button("保存核验条件")).to_be_disabled()
        page.get_by_label(channel + "预期").fill(channel + "样例预期")
    button("保存核验条件").click()
    expect(page.get_by_text("已保存，用于后续批次。")).to_be_visible()
    page.reload()
    expect(page.locator(".board")).to_contain_text("阶段安排")
    expect(page.get_by_label("后端日志预期")).to_have_value("后端日志样例预期")
    stage("执行测试").click()
    button("执行第 1 阶段").click()
    expect(page.locator(".activity")).to_be_visible(timeout=10000)
    expect(page.locator(".report .INSUFFICIENT")).to_have_count(1, timeout=60000)
    panel = page.locator(".evidence")
    expect(panel).to_contain_text("未接入")
    expect(panel).to_contain_text("ms")
    panel.screenshot(path=ROOT / ".local/evidence.png")
    with page.expect_download() as file:
        button("导出阶段报告").click()
    report = json.loads(file.value.path().read_text(encoding="utf-8"))["report"]
    row = next(r for r in report["results"] if r["verdict"] == "INSUFFICIENT")
    assert row["originalVerdict"] == "PASS"
    assert {c["source"] for c in row["checks"] if c["status"] == "UNAVAILABLE"} == {
        "ui",
        "log",
        "db",
    }
    button("最终报告").click()
    expect(button("导出草稿 JSON")).to_be_visible()
    expect(panel).to_contain_text("后端日志样例预期")
    stage("生成测试计划").click()
    page.get_by_label("后端日志预期").fill("新批次预期")
    button("保存核验条件").click()
    expect(page.get_by_text("已保存，用于后续批次。")).to_be_visible()
    page.reload()
    expect(page.get_by_label("后端日志预期")).to_have_value("新批次预期")
    stage("测试报告").click()
    expect(panel).to_contain_text("后端日志样例预期")
    page.set_viewport_size({"width": 390, "height": 844})
    for label in ["测试报告", "解析需求", "生成测试计划", "执行测试"]:
        stage(label).click()
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth"), label


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--local", action="store_true", required=True)
    parser.parse_args()
    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel=os.getenv("REALENV_BROWSER", "chrome"))
        try:
            page = browser.new_page()
            errors = []
            page.on("pageerror", lambda err: errors.append(str(err)))
            exercise(page)
            assert not errors, errors
            print("Verified local multi-document evidence workflow")
        finally:
            browser.close()
