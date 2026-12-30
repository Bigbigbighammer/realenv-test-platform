"""Opt-in integration tests for the local fixture only."""

import argparse
import csv
import io
import time
import uuid
from datetime import UTC, datetime, timedelta
from pathlib import Path

import httpx
from smoke import api, plan, post, upload


def prepare():
    project = post("projects", 201, json={"name": "隔离验证 " + uuid.uuid4().hex[:6]})[
        "id"
    ]
    version = upload(project)
    pid = plan(project, version).split("/")[1]
    return project, pid, register(project)


def register(project):
    return post(
        f"projects/{project}/environments",
        201,
        json={
            "name": "JMeter",
            "kind": "SIM",
            "policy": {"adapter": "jmeter-local-v1"},
            "secretRef": "none",
        },
    )["id"]


def review(path, body):
    token = Path(".local/review.token").read_text()
    r = httpx.post(
        "http://127.0.0.1:18080/api/v1/" + path,
        headers={"Authorization": "Bearer " + token},
        json=body,
        trust_env=False,
    )
    r.raise_for_status()


def launch(project, pid, env, sample, load=False):
    data = api.get("plans/" + pid).json()
    cases = [
        c
        for c in data["cases"]
        if c["status"] == "READY" and (not load or "POST /files" not in c["routes"])
    ]
    run_id, data, report = sample_batch(pid, env, sample, cases, load)
    return check_results(run_id, data, report, cases, sample, load)


def sample_batch(pid, env, sample, cases, load=False):
    now = datetime.now(UTC)
    scope = {
        "tenantId": "demo-tenant",
        "accounts": ["demo-user"],
        "samples": [sample],
        "routes": list(dict.fromkeys(r for c in cases for r in c["routes"])),
    }
    body = {
        "mode": "LOAD" if load else "VERIFY",
        "planId": pid,
        "envId": env,
        "scope": scope,
        "budget": {
            "maxRequests": max(32, sum(len(c["routes"]) for c in cases)),
            "maxBytes": 4096,
            "maxRps": 8,
            "concurrency": 2,
            "errorLimit": 5,
        },
        "startsAt": now.isoformat(),
        "expiresAt": (now + timedelta(minutes=10)).isoformat(),
    }
    if load:
        body["load"] = {
            "stages": [
                {"durationSeconds": 2, "targetRps": 2, "concurrency": 1},
                {"durationSeconds": 2, "targetRps": 4, "concurrency": 2},
            ],
            "weights": {cases[0]["id"]: 100},
            "isolationRef": "loopback",
            "stopRules": {"errors": 5},
        }
    aid = post("approvals", 201, json=body)["id"]
    review(
        "approvals/" + aid + "/review",
        {"decision": "APPROVE", "reason": "local synthetic test"},
    )
    run = post(
        "runs",
        202,
        json={"planId": pid, "approvalId": aid},
        headers={"Idempotency-Key": aid},
    )
    print(sample, run["runId"], flush=True)
    for i in range(90):
        time.sleep(1)
        data = api.get("runs/" + run["runId"]).raise_for_status().json()
        if data["status"] != "RUNNING":
            break
    assert data["status"] == "COMPLETED", data
    report = api.get("runs/" + run["runId"] + "/report").raise_for_status().json()
    return run["runId"], data, report


def check_results(run_id, data, report, cases, sample, load):
    results = {row["caseId"]: row for row in report["results"]}
    preview = "AC-07"
    expected = {"slow": "FAIL", "bad-state": "FAIL", "interrupted": "INSUFFICIENT"}
    for case in cases:
        result = results[case["id"]]
        verdict = (
            expected.get(sample, "PASS")
            if case["code"] == preview
            else ("FAIL" if sample == "denied-bypass" else "PASS")
        )
        assert result["verdict"] == verdict, result
        assert result["actual"]["cleaned"]
    files = result["actual"]["files"]
    raw = api.get("evidence/" + files["jtl"]).raise_for_status().text
    assert (
        len(list(csv.DictReader(io.StringIO(raw))))
        == data["usedCount"]
        == (12 if load else 3)
    )
    return run_id, files["jtl"]


def exercise_knowledge(project, run, evidence, retest):
    entry = post(
        "knowledge",
        201,
        json={
            "runId": run,
            "action": "preview",
            "evidenceIds": [evidence],
            "content": {"note": "核对预览可见时间"},
        },
    )
    key = entry["id"]

    def visible():
        return (
            api.get(f"projects/{project}/knowledge?q=preview")
            .raise_for_status()
            .json()["items"]
        )

    def decide(decision):
        review(
            f"knowledge/{key}/review",
            {
                "decision": decision,
                "scope": {"projectId": project},
                "reason": "synthetic local test",
            },
        )

    assert not visible()
    decide("APPROVE")
    assert visible()[0]["id"] == key and visible()[0]["revision"] == 2
    body = {
        "runId": retest,
        "adopted": True,
        "detected": True,
        "reason": "observed timeout",
    }
    post(f"knowledge/{key}/feedback", 201, json=body)
    post(f"knowledge/{key}/feedback", 409, json=body)
    decide("DISABLE")
    assert not visible()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(
        description="Creates a fresh synthetic project and simulates reviewer decisions on loopback only"
    )
    parser.add_argument("--local", required=True, action="store_true")
    parser.parse_args()
    ids = prepare()
    run, evidence = launch(*ids, "demo-file")
    slow, _ = launch(*ids, "slow")
    exercise_knowledge(ids[0], run, evidence, slow)
    for variant in ("interrupted", "bad-state", "denied-bypass"):
        launch(*ids, variant)
    launch(*ids, "demo-file", load=True)
    print("Isolated JMeter, preview, load and knowledge checks passed")
