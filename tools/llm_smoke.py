"""Explicit opt-in smoke check using only synthetic repository examples."""

import argparse
import json
import time
from pathlib import Path
from uuid import uuid4

from smoke import api, post


def upload_sample(project):
    directory = Path(__file__).resolve().parents[1] / "samples"
    manifest, files = [], []
    for kind in ["PRD", "API", "MODEL", "CODE"]:
        name = kind.lower() + ".md"
        content = (directory / name).read_text(encoding="utf-8")
        if kind != "PRD":
            # These links can only be recovered by meaning, not by the AC label.
            content = content.replace("AC-07", "文件预览").replace("AC-08", "下载权限")
        manifest.append({"kind": kind, "path": name})
        files.append(("files", (name, content.encode(), "text/plain")))
    return post(
        f"projects/{project}/sources",
        201,
        files=files,
        data={"manifest": json.dumps(manifest)},
    )["versionId"]


def run(project, version, strategy):
    config = {"strategy": strategy, "versionId": version, "useKnowledge": False}
    ack = post(
        f"projects/{project}/plans",
        202,
        headers={"Idempotency-Key": uuid4().hex},
        json=config,
    )
    for _ in range(300):
        job = api.get("jobs/" + ack["jobId"]).raise_for_status().json()
        if job["status"] in {"SUCCEEDED", "FAILED"}:
            break
        time.sleep(1)
    assert job["status"] == "SUCCEEDED", job
    data = api.get("plans/" + job["planId"]).raise_for_status().json()
    assert data["strategy"] == strategy and data["versionId"] == version
    coverage = {row["criterion"]: row["covered"] for row in data["matrix"]}
    assert coverage == {"AC-07": True, "AC-08": True, "AC-09": False}, coverage
    refs = [r for case in data["cases"] for r in case["refs"]]
    kinds = {r["kind"] for r in refs}
    assert any(r.get("method") == "SEMANTIC" and r["kind"] == "API" for r in refs)
    if strategy == "B":
        assert kinds == {"PRD", "API"}
    for case in data["cases"]:
        if case["status"] == "READY":
            assert case["steps"] and case["assertion"]["value"] in {403, 5000}
    print(
        strategy,
        data["id"],
        len(data["cases"]),
        "rows",
        sorted(kinds),
        coverage,
        flush=True,
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--live",
        required=True,
        action="store_true",
        help="Call the configured model twice. Usage may be billed.",
    )
    parser.parse_args()
    project = post("projects", 201, json={"name": "语义关联对照 " + uuid4().hex[:6]})[
        "id"
    ]
    version = upload_sample(project)
    for strategy in ("B", "C"):
        run(project, version, strategy)
