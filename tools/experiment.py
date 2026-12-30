"""Reproducible local A-group rehearsal. No cloud requests or user-supplied targets."""

import argparse
import csv
import hashlib
import io
import json
import time
import uuid
from datetime import UTC, datetime
from pathlib import Path

from lab_smoke import register, sample_batch
from smoke import api, post

ROOT = Path(__file__).resolve().parents[1]
FORMATS = (
    "PNG",
    "JPEG",
    "WebP",
    "GIF",
    "SVG",
    "BMP",
    "TIFF",
    "AVIF",
    "ICO",
    "HEIC",
    "PDF",
    "TXT",
)
ROLES = (
    "访客",
    "外部协作者",
    "已退出成员",
    "匿名用户",
    "其他租户成员",
    "已停用成员",
    "未授权读者",
    "未加入分组用户",
    "链接过期用户",
    "受限账号",
    "只读访客",
    "待审核成员",
)


def materialize(folder):
    # The corrupted copy and reference answers are never mixed into the clean input.
    files = {name: [] for name in ("prd", "api", "model", "code")}
    answer = {}
    damaged = {key: [] for key in files}
    for i in range(1, 25):
        key = f"AC-{i:02}"
        kind = FORMATS[(i - 1) // 2]
        if i % 2:
            title = f"{kind} 上传后读取预览"
            role = "上传者"
            route = "POST /files\n提取：id=$.data.id\nGET /files/{id}/preview"
            expected = "返回 200"
            state = "预览状态必须为 READY"
            code = "上传响应 ID 作为预览查询参数"
        else:
            role = ROLES[i // 2 - 1]
            title = f"{role} 下载受限 {kind} 文件"
            route = "GET /files/{id}/download"
            expected = "返回 403"
            state = "下载权限为拒绝"
            code = "请求受限文件时检查身份"
        prd = f"## {key} {title}\n角色：{role}\n操作：{title}\n预期：{expected}"
        entries = {
            "prd": prd,
            "api": f"## {key}\n{route}",
            "model": f"## {key}\n{state}",
            "code": f"## {key}\n{code}",
        }
        for k, v in entries.items():
            files[k].append(v)
        issue = None
        if i <= 4:
            entries["prd"] = prd.replace(expected, "待确认")
            issue = "缺少预期"
        elif i <= 8:
            entries["prd"] = prd + "\n预期：返回 409"
            issue = "预期冲突"
        elif i <= 12:
            entries["api"] = f"## {key}\n接口待补充"
            issue = "接口遗漏"
        for k, v in entries.items():
            damaged[k].append(v)
        answer[key] = {
            "role": role,
            "expected": expected,
            "routes": route.splitlines()[::2],
            "damaged": issue,
            "fault": f"defect-{i:02}" if i <= 12 else None,
        }
    for name, content in (("inputs", files), ("damaged", damaged)):
        directory = folder / name
        directory.mkdir()
        for k, parts in content.items():
            (directory / (k + ".md")).write_text(
                "\n".join(parts) + "\n", encoding="utf8"
            )
    save(folder / "reference.json", answer)
    return answer


def save(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf8")


def draft(project, folder):
    docs = sorted(folder.glob("*.md"))
    manifest = [{"path": p.name, "kind": p.stem.upper()} for p in docs]
    files = [("files", (p.name, p.read_bytes(), "text/plain")) for p in docs]
    version = post(
        f"projects/{project}/sources",
        201,
        data={"manifest": json.dumps(manifest)},
        files=files,
    )["versionId"]
    ack = post(
        f"projects/{project}/plans",
        202,
        json={"versionId": version, "strategy": "A", "useKnowledge": False},
        headers={"Idempotency-Key": uuid.uuid4().hex},
    )
    for _ in range(120):
        job = api.get("jobs/" + ack["jobId"]).raise_for_status().json()
        if job["status"] == "SUCCEEDED":
            return api.get("plans/" + job["planId"]).raise_for_status().json()
        if job["status"] == "FAILED":
            raise RuntimeError(job["errorCode"])
        time.sleep(0.25)
    raise TimeoutError("draft timeout")


def verify_batch(folder, plan, env, sample, target):
    start = datetime.now(UTC)
    run, state, report = sample_batch(plan["id"], env, sample, plan["cases"])
    out = folder / sample
    out.mkdir()
    save(out / "report.json", report)
    progress = api.get(f"runs/{run}/progress").raise_for_status().json()
    save(out / "progress.json", progress)
    files = report["results"][0]["actual"]["files"]
    for kind, eid in files.items():
        raw = api.get("evidence/" + eid).raise_for_status().content
        (out / ("batch." + kind)).write_bytes(raw)
    rows = list(
        csv.DictReader(io.StringIO((out / "batch.jtl").read_text(encoding="utf8")))
    )
    codes = {c["id"]: c["code"] for c in plan["cases"]}
    verdicts = {codes[r["caseId"]]: r["verdict"] for r in report["results"]}
    ok = (
        len(rows) == state["usedCount"] == 36
        and len(verdicts) == 24
        and progress["cleaned"]
        and progress["cleanup"]["remaining"] == 0
        and all(v == ("FAIL" if k == target else "PASS") for k, v in verdicts.items())
    )
    save(
        out / "round.json",
        {
            "started": start.isoformat(),
            "finished": datetime.now(UTC).isoformat(),
            "run": run,
            "sample": sample,
            "expectedFailure": target,
            "verdicts": verdicts,
            "matched": ok,
        },
    )
    if not ok:
        raise RuntimeError(f"Unexpected result for {sample}, see {out}")


def rehearse(folder):
    reference = materialize(folder)
    project = post("projects", 201, json={"name": "隔离验收 " + uuid.uuid4().hex[:8]})[
        "id"
    ]
    damaged = draft(project, folder / "damaged")
    save(folder / "review.json", damaged)
    pending = {c["code"] for c in damaged["cases"] if c["status"] == "PENDING"}
    if pending != {k for k, v in reference.items() if v["damaged"]}:
        raise RuntimeError("Unexpected issue set")
    plan = draft(project, folder / "inputs")
    if len(plan["cases"]) != 24 or any(
        c["routes"] != reference[c["code"]]["routes"] or c["status"] != "READY"
        for c in plan["cases"]
    ):
        raise RuntimeError("Review generated routes")
    plan = post("plans/" + plan["id"] + "/publish", json={"revision": plan["revision"]})
    save(folder / "plan.json", plan)
    env = register(project)
    verify_batch(folder, plan, env, "demo-file", None)
    for k, v in reference.items():
        if v["fault"]:
            verify_batch(folder, plan, env, v["fault"], k)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--local", action="store_true", required=True)
    parser.parse_args()
    destination = ROOT / ".local" / "experiments" / uuid.uuid4().hex[:10]
    destination.mkdir(parents=True)
    print(destination, flush=True)
    try:
        rehearse(destination)
    finally:
        save(
            destination / "hashes.json",
            {
                p.relative_to(destination).as_posix(): hashlib.sha256(
                    p.read_bytes()
                ).hexdigest()
                for p in sorted(destination.rglob("*"))
                if p.is_file()
            },
        )
    print("Verified 24 controls, 12 document issues and 12 isolated fault injections")
