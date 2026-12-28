"""Integration check against a running local workbench using a new project."""

from pathlib import Path
from uuid import uuid4
import json
import time

import httpx

api = httpx.Client(
    base_url="http://127.0.0.1:15173/api/v1/",
    headers={"X-RealEnv": "workbench"},
    trust_env=False,
)


def post(url, code=200, **kwargs):
    result = api.post(url, **kwargs)
    assert result.status_code == code, (url, result.status_code, result.text[:300])
    return result.json()


def upload(project):
    docs = sorted((Path(__file__).resolve().parents[1] / "samples").glob("*.md"))
    manifest = [{"path": p.name, "kind": p.stem.upper()} for p in docs]
    files = [("files", (p.name, p.read_bytes(), "text/plain")) for p in docs]
    return post(
        f"projects/{project}/sources",
        201,
        data={"manifest": json.dumps(manifest)},
        files=files,
    )["versionId"]


def plan(project, version):
    key = {"Idempotency-Key": uuid4().hex}
    config = {"versionId": version, "strategy": "A", "useKnowledge": False}
    url = f"projects/{project}/plans"
    ack = post(url, 202, headers=key, json=config)
    assert ack == post(url, 202, headers=key, json=config)
    post(url, 409, headers=key, json={**config, "versionId": "different"})
    for _ in range(60):
        job = api.get("jobs/" + ack["jobId"]).json()
        if job["status"] in ("SUCCEEDED", "FAILED"):
            break
        time.sleep(0.25)
    assert job["status"] == "SUCCEEDED", job
    path = "plans/" + job["planId"]
    data = api.get(path).json()
    assert len(data["cases"]) == 3 and sum(m["covered"] for m in data["matrix"]) == 2
    post(path + "/publish", 409, json={"revision": 1})
    issue = data["issues"][0]["id"]
    post(
        f"{path}/issues/{issue}/resolve",
        json={"decision": "DEFER", "reason": "review", "revision": 1},
    )
    post(path + "/publish", 409, json={"revision": 1})
    assert post(path + "/publish", json={"revision": 2})["status"] == "ACTIVE"
    post(path + "/publish", 409, json={"revision": 3})
    return path


if __name__ == "__main__":
    assert (
        httpx.get("http://127.0.0.1:18080/api/v1/projects", trust_env=False).status_code
        == 401
    )
    name = "Smoke " + uuid4().hex[:8]
    project = post("projects", 201, json={"name": name})["id"]
    post("projects", 409, json={"name": name})
    version = upload(project)
    first = plan(project, version)
    second = plan(project, version)
    assert api.get(first).json()["status"] == "ARCHIVED"
    assert api.get(second).json()["status"] == "ACTIVE"
    print(
        "PASS: auth, import, queue, idempotency, coverage, issue, revision and archive"
    )
