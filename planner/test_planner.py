from pathlib import Path

from fastapi.testclient import TestClient

from main import app

client = TestClient(app)
headers = {"Authorization": "Bearer local-test"}


def payload():
    root = Path(__file__).resolve().parents[1] / "samples"
    units = [
        {
            "id": f.stem,
            "kind": f.stem.upper(),
            "path": f.name,
            "content": f.read_text(encoding="utf-8"),
        }
        for f in sorted(root.glob("*.md"))
    ]
    return {
        "jobId": "J1",
        "versionId": "V1",
        "config": {"strategy": "A", "useKnowledge": False},
        "units": units,
    }


def test_preview(monkeypatch):
    monkeypatch.setenv("REALENV_SERVICE_TOKEN", "local-test")
    path = "/internal/v1/plan-drafts"
    assert client.post(path, json=payload()).status_code == 401
    response = client.post(path, json=payload(), headers=headers)
    assert response.status_code == 200
    a, b, c = response.json()["cases"]
    assert len(a["refs"]) == 4 and len(a["routes"]) == 2
    assert a["risk"] == "WRITE" and b["risk"] == "UNKNOWN"
    assert a["expected"] == "上传确认后 5 秒内显示预览"
    assert c["issue"] and not a["issue"] and not b["issue"]


def test_duplicates_and_unsupported(monkeypatch):
    monkeypatch.setenv("REALENV_SERVICE_TOKEN", "local-test")
    data = payload()
    data["units"].append(next(u for u in data["units"] if u["kind"] == "PRD"))
    path = "/internal/v1/plan-drafts"
    assert (
        client.post(path, json=data, headers=headers).json()["detail"] == "DUPLICATE_CRITERION"
    )
    data = payload()
    data["config"]["strategy"] = "unsupported"
    assert client.post(path, json=data, headers=headers).status_code == 422
