"""Opt-in local four-stage browser rehearsal using only the repository's synthetic files."""

import argparse
import csv
import json
import os
import uuid
from pathlib import Path

from lab_smoke import api, review
from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parents[1]


def require_fixture():
    if not (ROOT / ".local" / "model-fixture").is_file():
        raise RuntimeError(
            "Start tools/dev.py --fixture-model for offline browser tests"
        )


def exercise(page, automatic=False):
    def button(name):
        return page.get_by_role("button", name=name, exact=True)

    def stage(name):
        return page.locator("nav").get_by_role("button", name=name, exact=True)

    name = "四步隔离 " + uuid.uuid4().hex[:10]
    require_fixture()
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
        picker = dialog.get_by_label(label, exact=True)
        expect(picker).to_have_js_property("required", kind in {"prd", "api"})
        picker.set_input_files(ROOT / "samples" / (kind + ".md"))
    with page.expect_request("**/plans") as planning:
        button("创建项目并生成测试计划").click()
    assert planning.value.post_data_json["strategy"] == "C"
    assert planning.value.post_data_json["useKnowledge"] is False
    expect(dialog).not_to_be_visible()
    expect(page.locator(".grid.row")).to_have_count(3, timeout=15000)
    expect(stage("生成测试计划")).to_have_attribute("aria-pressed", "true")
    expect(page.locator("body")).not_to_contain_text("规划策略")
    expect(page.locator("body")).not_to_contain_text("A 组")
    expect(page.locator(".board").get_by_role("button", name="执行第")).to_have_count(0)
    if automatic:
        button("环境配置").click()
        button("新增环境").click()
        page.get_by_placeholder("例如：回归测试环境").fill("流程验证环境")
        button("保存环境").click()
        button("连接测试").click()
        expect(page.get_by_role("status").filter(has_text="连接成功")).to_be_visible()
        button("设为默认").click()
        expect(page.get_by_text("默认执行环境", exact=True)).to_be_visible()
        button("返回工作台").click()
        for index in (1, 2, 3):
            stage("执行测试").click()
            button(f"执行第 {index} 阶段").click()
            expect(page.locator(".activity")).to_be_visible(timeout=10000)
            expect(page.locator(".report h3")).to_contain_text(
                f"第 {index} 阶段", timeout=60000
            )
            expect(page.locator(".report .insights")).to_contain_text(
                "本机样例采样完成", timeout=15000
            )
            expect(page.locator(".report .PASS")).to_have_count(1)
            expect(page.locator(".report .charts .bar-row")).to_have_count(
                2 if index == 3 else 1
            )
            page.get_by_label("图表指标").select_option("throughput")
            with page.expect_download() as file:
                button("导出阶段报告").click()
            evidence = json.loads(file.value.path().read_text(encoding="utf-8"))
            assert evidence["approval"]["scope"]["localStage"]["index"] == index - 1
            assert len(evidence["progress"]["mapping"]) == [2, 1, 12][index - 1]
            print(name, index, evidence["progress"]["phases"], flush=True)
            button("最终报告").click()
            expect(
                button("导出草稿 JSON" if index < 3 else "导出最终报告 JSON")
            ).to_be_visible()
        with page.expect_download() as file:
            button("导出最终报告 JSON").click()
        assert (
            len(json.loads(file.value.path().read_text(encoding="utf-8"))["parts"]) == 3
        )
        page.reload()
        expect(page.locator(".board")).to_contain_text("阶段安排")
        stage("执行测试").click()
        expect(page.locator(".board")).to_contain_text("3 / 3")
        return
    stage("解析需求").click()
    button("查看用例").first.click()
    expect(page.locator("article .detail")).to_contain_text("5 秒")
    page.locator(".stat").filter(has_text="待确认").click()
    expect(page.locator(".grid.row")).to_have_count(1)
    page.locator(".grid.row").click()
    page.get_by_placeholder("填写复核理由").fill("合成样例暂缺处置依据")
    button("暂缓此项").click()
    button("环境配置").click()
    button("新增环境").click()
    page.get_by_placeholder("例如：回归测试环境").fill("手动演练环境")
    button("保存环境").click()
    expect(button("设为默认")).to_be_visible()
    button("返回工作台").click()
    button("发布计划").click()
    expect(page.locator(".heading .ACTIVE")).to_be_visible()
    stage("执行测试").click()
    page.get_by_role("button", name="手动申请与历史批次").click()
    page.get_by_label("执行引擎").select_option("jmeter-local-v1")
    expect(page.locator(".choice input")).to_have_count(3)
    for item in page.locator(".choice input").all():
        item.check()
    project = next(
        p
        for p in api.get("projects").raise_for_status().json()["items"]
        if p["name"] == name
    )

    def execute(index, mode):
        form = page.locator("#apply-budget")
        form.get_by_role("button", name="预览 JMeter 脚本").click()
        with page.expect_download() as script:
            form.get_by_role("button", name="下载 JMX").click()
        button("提交申请").click()
        approval = page.locator(".command").inner_text().split()[-1]
        items = (
            api.get(f"projects/{project['id']}/resources?kind=APPROVAL")
            .raise_for_status()
            .json()["items"]
        )
        if (
            len(items) != index
            or items[0]["snapshot"]["mode"] != mode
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
        expect(page.locator(".report .PASS")).to_have_count(2 if index == 1 else 1)
        with page.expect_download() as actual:
            button("下载 jmx").click()
        assert actual.value.path().read_bytes() == script.value.path().read_bytes()

    execute(1, "VERIFY")
    with page.expect_download() as download:
        button("下载 jtl").click()
    with download.value.path().open(encoding="utf-8-sig", newline="") as f:
        rows = list(csv.DictReader(f))
    assert [r["responseCode"] for r in rows] == ["200", "200", "403"]
    assert all(r["success"] == "true" for r in rows)
    button("最终报告").click()
    expect(button("导出草稿 JSON")).to_be_visible()
    button("阶段报告").click()
    button("查看计划用例 AC-07-01").click()
    expect(stage("生成测试计划")).to_have_attribute("aria-pressed", "true")
    expect(page.locator("article .detail")).to_contain_text("5 秒")
    page.locator(".load-plan summary").first.click()
    button("＋ 添加阶段").click()
    page.reload()
    expect(page.locator(".load-plan summary").first).to_contain_text("3 段负载")
    with page.expect_download() as plan:
        button("导出计划").click()
    phases = json.loads(plan.value.path().read_text(encoding="utf-8"))["phases"]
    assert len(phases["loadDraft"]["stages"]) == 3
    assert sum(item["functional"] for item in phases["cases"]) == 2
    stage("执行测试").click()
    page.get_by_role("button", name="手动申请与历史批次").click()
    button("性能测试").click()
    execute(2, "LOAD")
    with page.expect_download() as stage_report:
        button("导出阶段报告").click()
    evidence = json.loads(stage_report.value.path().read_text(encoding="utf-8"))
    assert len(evidence["progress"]["mapping"]) == 20
    with page.expect_download() as samples:
        button("下载 jtl").click()
    with samples.value.path().open(encoding="utf-8-sig", newline="") as f:
        assert len(list(csv.DictReader(f))) == 20
    button("最终报告").click()
    with page.expect_download() as summary:
        button("导出最终报告 JSON").click()
    data = json.loads(summary.value.path().read_text(encoding="utf-8"))
    assert data["final"] and len(data["parts"]) == 2
    assert [p["count"] for p in data["parts"][1]["phases"]] == [4, 8, 8]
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
    parser.add_argument("--automatic", action="store_true")
    args = parser.parse_args()
    with sync_playwright() as pw:
        browser = pw.chromium.launch(
            channel=os.getenv("REALENV_BROWSER", "chrome"), headless=True
        )
        try:
            page = browser.new_page()
            errors = []
            page.on("pageerror", lambda err: errors.append(str(err)))
            exercise(page, args.automatic)
            assert not errors, errors
        finally:
            browser.close()
