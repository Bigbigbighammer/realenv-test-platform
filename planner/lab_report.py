"""Offline metric reconciliation and optional model-assisted review of a local run."""

import argparse
import json
from pathlib import Path
from uuid import UUID, uuid4

import httpx
from pydantic import Field

from domain import PlanningError, StrictOutput, Text
from jmeter_plan import measurements
from provider import Provider

ROOT = Path(__file__).resolve().parents[1]
PROMPT = """你是隔离样例的复核助手。输入为本轮和可选的基线聚合指标、原始判定。最大采样间隔未提供时不得推断。不推测页面、日志、数据库是否通过。
用中文返回 JSON 对象，格式 {"observations":["观察"],"hypotheses":["待核查原因"],"checks":["复测建议"],"targetRps":2,"concurrency":1,"durationSeconds":5}。
三组数组各一到五条，每条少于一百字。禁止判定因果或生产容量，不给出命令，不编造数据。
只建议下一轮只读复测，速率 1-30、并发 1-4、时长 1-60 均为整数，总请求不超过120。"""


class StageMetrics(StrictOutput):
    count: int = Field(gt=0)
    errors: int = Field(ge=0)
    p95Ms: int = Field(ge=0)
    meanMs: float = Field(ge=0)
    errorRate: float = Field(ge=0, le=1)
    throughput: float = Field(ge=0)
    durationMs: int = Field(ge=0)
    passed: int = Field(ge=0)
    failed: int = Field(ge=0)
    insufficient: int = Field(ge=0)


class Advice(StrictOutput):
    observations: list[Text] = Field(min_length=1, max_length=5)
    hypotheses: list[Text] = Field(min_length=1, max_length=5)
    checks: list[Text] = Field(min_length=1, max_length=5)
    targetRps: int = Field(ge=1, le=30)
    concurrency: int = Field(ge=1, le=4)
    durationSeconds: int = Field(ge=1, le=60)


def reconcile(report, raw):
    actual = next(
        (r["actual"] for r in report["results"] if "summary" in r.get("actual", {})), None
    )
    if not report["final"] or not actual:
        raise ValueError("未取得完整批次证据")
    summary, rows = measurements(raw)
    labels = sorted(
        label for r in report["results"] for label in r.get("actual", {}).get("labels", [])
    )
    if summary != actual["summary"] or sorted(r["label"] for r in rows) != labels:
        raise ValueError("原始采样与报告不一致")
    stamps = sorted(int(r["timeStamp"]) for r in rows)
    return {
        "metrics": summary,
        "maxGapMs": max((b - a for a, b in zip(stamps, stamps[1:], strict=False)), default=0),
        "verdicts": [r["verdict"] for r in report["results"]],
    }


def collect(client, run):
    report = client.get(f"runs/{run}/report").raise_for_status().json()
    files = next(
        (r["actual"]["files"] for r in report["results"] if "files" in r.get("actual", {})),
        None,
    )
    if not files or not files.get("jtl"):
        raise ValueError("缺少 JTL 证据")
    raw = client.get("evidence/" + files["jtl"]).raise_for_status().text
    jmx = client.get("evidence/" + files["jmx"]).raise_for_status().content
    return report, jmx, reconcile(report, raw)


def suggest(facts):
    provider = Provider.configured()
    with httpx.Client(timeout=45, trust_env=False) as client:
        advice = provider.generate_json(PROMPT, facts, client, Advice)
    if advice.targetRps * advice.durationSeconds > 120:
        raise PlanningError("MODEL_OUTPUT")
    return advice


def export(run, baseline, ai):
    with httpx.Client(
        base_url="http://127.0.0.1:15173/api/v1/",
        headers={"X-RealEnv": "workbench"},
        trust_env=False,
        timeout=10,
    ) as client:
        report, plan, current = collect(client, run)
        facts = {"current": current}
        if baseline:
            _, other, previous = collect(client, baseline)
            scopes = [
                client.get(f"runs/{key}/progress").raise_for_status().json()
                for key in (run, baseline)
            ]
            if (
                run == baseline
                or plan != other
                or scopes[0]["projectId"] != scopes[1]["projectId"]
                or scopes[0]["profile"] != scopes[1]["profile"]
            ):
                raise ValueError("请选择同项目、相同用例与负载方案的另一批次")
            facts["baseline"] = previous
    folder = ROOT / ".local" / "reports" / f"{run}-{uuid4().hex[:8]}"
    folder.mkdir(parents=True, exist_ok=False)
    lines = [
        "# 隔离样例复核草稿",
        "",
        f"批次 {run}",
        f"基线 {baseline or '未指定'}",
        "",
        "只反映本机采样，包含准入等待。样本量较小时不能推断生产容量。",
        "",
        "| 指标 | 当前 | 基线 |",
        "|---|---:|---:|",
    ]
    for k, v in {**current["metrics"], "maxGapMs": current["maxGapMs"]}.items():
        other_value = previous["metrics"].get(k, previous["maxGapMs"]) if baseline else "—"
        lines.append(f"| {k} | {v} | {other_value} |")
    if any(f["maxGapMs"] > 2000 for f in facts.values()):
        lines += ["", "采样间隔超过两秒，请先核查调度和准入等待，再比较吞吐量。"]
    lines += ["", "## 判定与证据", ""]
    for row in report["results"]:
        lines.append(f"- {row['caseId']} · {row['verdict']} · {row['reason']}")
        if row.get("evidenceIds"):
            lines.append("  - 证据 " + "、".join(row["evidenceIds"]))
    lines += ["", "## 人工复核", "", "复核人、依据、结论和修改记录待填写。", ""]
    path = folder / "report.md"
    path.write_text("\n".join(lines), encoding="utf8")
    (folder / "facts.json").write_text(
        json.dumps({"facts": facts, "report": report}, ensure_ascii=False, indent=2),
        encoding="utf8",
    )
    print(path, flush=True)
    if ai:
        advice = suggest(facts)
        (folder / "advice.json").write_text(advice.model_dump_json(indent=2), encoding="utf8")
        with path.open("a", encoding="utf8") as output:
            output.write("\n## 模型建议（待审核）\n")
            for title, items in [
                ("现象", advice.observations),
                ("假设", advice.hypotheses),
                ("复核步骤", advice.checks),
            ]:
                output.write(f"\n### {title}\n\n")
                for item in items:
                    output.write(f"- {item}\n")
            output.write(
                f"\n只读复测建议为每秒 {advice.targetRps} 次，并发 {advice.concurrency}，持续 {advice.durationSeconds} 秒。须单独审批。\n"
            )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=UUID)
    parser.add_argument("--baseline", type=UUID)
    parser.add_argument("--ai", action="store_true")
    args = parser.parse_args()
    try:
        export(args.run, args.baseline, args.ai)
    except (ValueError, PlanningError, httpx.HTTPError) as exc:
        raise SystemExit(str(exc)) from None
