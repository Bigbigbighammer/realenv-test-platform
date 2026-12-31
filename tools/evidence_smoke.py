"""Exercise multi-document planning and local evidence snapshots with synthetic inputs."""

import argparse
import json
import os
import uuid

from playwright.sync_api import expect, sync_playwright
from workflow_smoke import ROOT, require_fixture


def exercise(page):
    def button(name):
        return page.get_by_role("button", name=name, exact=True)

    def stage(name):
        return page.locator("nav").get_by_role("button", name=name, exact=True)

    require_fixture()
    page.goto("http://127.0.0.1:15173/")
    button("新建项目").first.click()
    dialog = page.get_by_role("dialog")
    dialog.locator("input[maxlength='160']").fill("多文档核验 " + uuid.uuid4().hex[:10])
    for label, kind in [
        ("数据模型", "model"),
        ("参考代码", "code"),
    ]:
        dialog.get_by_label(label, exact=True).set_input_files(
            ROOT / "samples" / (kind + ".md")
        )
    prd = (
        (ROOT / "samples/prd.md")
        .read_text(encoding="utf-8")
        .replace(
            "## AC-08",
            "页面应显示缩略图\n后端日志应记录上传成功\n数据库应保存文件编号\n## AC-08",
        )
    )
    # A large data URL should never reach multipart storage or the planner.
    image = "![预览示意图](data:image/png;base64," + "A" * (16 * 1024 * 1024) + ")"
    prd = prd.replace("## AC-08", image + "\n## AC-08")
    dialog.get_by_label("产品需求", exact=True).set_input_files(
        {"name": "prd.md", "mimeType": "text/markdown", "buffer": prd.encode()}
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
    prd_input = dialog.get_by_label("产品需求", exact=True)
    prd_input.set_input_files(
        {"name": "overflow.md", "mimeType": "text/markdown", "buffer": b"A" * 60001}
    )
    dialog.locator(".primary").click()
    expect(dialog).to_contain_text("去除内嵌图片后正文仍有 60001 字节")
    button("移除 overflow.md").click()
    expect(dialog).not_to_contain_text("60001 字节")
    expect(dialog).to_contain_text("16.0 MB")
    with page.expect_request("**/sources") as upload:
        dialog.locator(".primary").click()
    expect(page.locator("main")).to_contain_text("移除 1 处内嵌图片数据", timeout=15000)
    length = int(upload.value.header_value("content-length") or 0)
    print("Multipart bytes", length)
    assert 0 < length < 60000
    expect(dialog).not_to_be_visible()
    expect(page.locator(".grid.row")).to_have_count(3, timeout=15000)
    for label in ["解析需求", "生成测试计划"]:
        stage(label).click()
        sources = page.locator("details.sources")
        expect(sources).to_contain_text("接口文档 · 2 份")
        expect(sources).to_contain_text("跨文档")
        sources.locator("details summary").first.click()
        expect(sources.get_by_text("POST /files", exact=True).first).to_be_visible()
    expect(button("保存核验条件")).to_have_count(0)
    board = page.locator(".board")
    expect(board).to_contain_text("页面应显示缩略图")
    expect(board).to_contain_text("数据库应保存文件编号")
    expect(board.locator(".row").nth(1)).to_contain_text("返回 403")
    expect(board.locator(".row").last).to_contain_text("吞吐量")
    expect(board.locator(".row").last).not_to_contain_text("未接入")
    board.screenshot(path=ROOT / ".local/auto-plan.png")
    page.reload()
    expect(board).to_contain_text("后端日志应记录上传成功")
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
    expect(panel).to_contain_text("后端日志应记录上传成功")
    stage("生成测试计划").click()
    with page.expect_download() as plan:
        button("导出计划").click()
    data = json.loads(plan.value.path().read_text(encoding="utf-8"))
    lines = [
        line
        for case in data["cases"]
        for ref in case["refs"]
        if ref["kind"] == "PRD"
        for line in ref["lines"]
    ]
    assert "![预览示意图](about:blank)" in lines
    assert not any("data:image" in line for line in lines)
    checks = data["supplementalChecks"]
    assert list(checks) == [row["caseId"]]
    assert checks[row["caseId"]]["log"] == "后端日志应记录上传成功"
    page.reload()
    expect(board).to_contain_text("后端日志应记录上传成功")
    stage("测试报告").click()
    expect(panel).to_contain_text("后端日志应记录上传成功")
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
