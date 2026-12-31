from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from documents import index
from domain import PlanningError, Work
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


@pytest.mark.parametrize("strategy", ["A", "B", "C"])
@pytest.mark.parametrize("extras", [set(), {"CODE"}, {"MODEL"}, {"MODEL", "CODE"}])
def test_optional_sources(strategy, extras):
    data = payload()
    data["config"]["strategy"] = strategy
    data["units"] = [unit for unit in data["units"] if unit["kind"] in {"PRD", "API"} | extras]
    doc = index(Work.model_validate(data))
    assert set(doc.requirements) == {"AC-07", "AC-08", "AC-09"}
    assert {ref.unit.kind for ref in doc.evidence.values()} == (
        {"API"} if strategy == "B" else {"API"} | extras
    )


@pytest.mark.parametrize("missing", ["PRD", "API"])
def test_required_source_cannot_be_replaced_by_optional_sources(missing):
    data = payload()
    data["units"] = [unit for unit in data["units"] if unit["kind"] != missing]
    with pytest.raises(PlanningError, match="MISSING_SOURCES"):
        index(Work.model_validate(data))
