"""Opt-in local four-stage browser rehearsal using only the repository's synthetic files."""

import argparse
import csv
import os
import uuid
from pathlib import Path

from lab_smoke import api, review
from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parents[1]


def exercise(page):
    def button(name):
        return page.get_by_role("button", name=name, exact=True)

    def stage(name):
        return page.locator("nav").get_by_role("button", name=name, exact=True)

    name = "四步隔离 " + uuid.uuid4().hex[:10]
    page.goto("http://127.0.0.1:15173/")
    button("新建项目").first.click()
    dialog = page.get_by_role("dialog")
    expect(dialog.locator("input[type=file]")).to_have_count(4)
    dialog.locator("input[maxlength='160']").fill(name)
    for label, kind in [
        ("产品需求", "prd"),
        ("接口契约", "api"),
        ("数据模型", "model"),
        ("参考代码", "code"),
    ]:
        dialog.get_by_label(label, exact=True).set_input_files(
            ROOT / "samples" / (kind + ".md")
        )
    dialog.locator(".primary").click()
    expect(dialog.get_by_text("规划策略", exact=True)).to_be_visible()
    dialog.locator(".primary").click()
    expect(page.locator(".grid.row")).to_have_count(3, timeout=15000)
    expect(stage("生成测试计划")).to_have_attribute("aria-pressed", "true")
    stage("解析需求").click()
    button("查看用例").first.click()
    expect(page.locator("article .detail")).to_contain_text("5 秒")
    page.locator(".stat").filter(has_text="待确认").click()
    expect(page.locator(".grid.row")).to_have_count(1)
    page.locator(".grid.row").click()
    page.get_by_placeholder("填写复核理由").fill("合成样例暂缺处置依据")
    button("暂缓此项").click()
    button("发布计划").click()
    page.get_by_label("执行引擎").select_option("jmeter-local-v1")
    button("登记当前环境").click()
    expect(page.locator(".choice input")).to_have_count(3)
    for item in page.locator(".choice input").all():
        item.check()
    button("提交申请").click()
    approval = page.locator(".command").inner_text().split()[-1]
    project = next(
        p
        for p in api.get("projects").raise_for_status().json()["items"]
        if p["name"] == name
    )
    items = (
        api.get(f"projects/{project['id']}/resources?kind=APPROVAL")
        .raise_for_status()
        .json()["items"]
    )
    if (
        len(items) != 1
        or items[0]["id"] != approval
        or items[0]["snapshot"]["scope"]["samples"] != ["demo-file"]
    ):
        raise RuntimeError("Unexpected approval in synthetic project")
    review(
        f"approvals/{approval}/review",
        {"decision": "APPROVE", "reason": "Local browser rehearsal"},
    )
    button("刷新").click()
    button("启动批次").click()
    button("查看本批次报告").click(timeout=60000)
    expect(stage("测试报告")).to_have_attribute("aria-pressed", "true")
    expect(page.locator(".report .PASS")).to_have_count(2)
    with page.expect_download() as download:
        button("下载 jtl").click()
    with download.value.path().open(encoding="utf-8-sig", newline="") as f:
        rows = list(csv.DictReader(f))
    assert [r["responseCode"] for r in rows] == ["200", "200", "403"]
    assert all(r["success"] == "true" for r in rows)
    button("查看计划用例 AC-07").click()
    expect(stage("生成测试计划")).to_have_attribute("aria-pressed", "true")
    expect(page.locator("article .detail")).to_contain_text("5 秒")
    for width in (390, 1280):
        page.set_viewport_size({"width": width, "height": 850})
        for label in ("解析需求", "生成测试计划", "执行测试", "测试报告"):
            stage(label).click()
            expect(stage(label)).to_have_attribute("aria-pressed", "true")
            assert page.evaluate("document.documentElement.scrollWidth<=innerWidth"), (
                label,
                width,
            )
    print("Verified four stages and JTL", project["id"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--local", action="store_true", required=True)
    parser.parse_args()
    with sync_playwright() as pw:
        browser = pw.chromium.launch(
            channel=os.getenv("REALENV_BROWSER", "chrome"), headless=True
        )
        try:
            page = browser.new_page()
            errors = []
            page.on("pageerror", lambda err: errors.append(str(err)))
            exercise(page)
            assert not errors, errors
        finally:
            browser.close()
