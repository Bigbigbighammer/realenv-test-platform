"""Isolated execution, evidence and reviewed-knowledge regression tests."""

import json
from xml.etree import ElementTree as ET

import pytest
from pydantic import ValidationError

import lab_worker
from documents import index
from domain import Hint, PlanningError, Work
from generation import baseline, make_batch
from jmeter_plan import (
    DOWNLOAD,
    PREVIEW,
    UPLOAD,
    compile_jmx,
    measurements,
    rate,
    schedule,
    verdicts,
)
from lab_report import Advice, reconcile
from test_planner import payload


def scenario(case="a", routes=None):
    return {
        "caseId": case,
        "authorization": {},
        "routes": routes or [UPLOAD, PREVIEW],
        "assertion": {"metric": "visibleDelayMs", "value": 5000},
    }


def test_xml_closed_catalogue_and_single_pass():
    xml = ET.fromstring(compile_jmx(schedule([scenario()])))
    assert [node.text for node in xml.findall(".//*[@name='HTTPSampler.domain']")] == [
        "127.0.0.1"
    ] * 2
    assert xml.find(".//*[@name='LoopController.loops']").text == "1"
    assert xml.find(".//*[@name='LoopController.continue_forever']").text == "false"
    assert xml.find(".//*[@name='JSONPostProcessor.jsonPathExprs']").text == "$.data.id"
    assert "${fileId}" in xml.findall(".//*[@name='HTTPSampler.path']")[1].text
    with pytest.raises(ValueError):
        schedule([scenario(routes=["GET https://example.invalid"])])


def test_weighted_load_and_isolation(tmp_path, monkeypatch):
    steps = [scenario(key, [DOWNLOAD]) for key in ("a", "b")]
    steps[0]["authorization"]["load"] = {
        "weights": {"a": 75, "b": 25},
        "stages": [{"targetRps": 4, "durationSeconds": 2, "concurrency": 2}],
    }
    samples = schedule(steps)
    assert [s.offset for s in samples] == list(range(0, 2000, 250))
    assert {s.lane for s in samples} == {0, 1}
    assert sum(s.case == "a" for s in samples) == 6
    assert rate(100, 20, 40, 30) == 30
    monitor = tmp_path / "monitor"
    monkeypatch.setattr(lab_worker, "MONITOR", monitor)
    assert lab_worker.allowance(30) == 0
    for load, expected in [(65, 15), (80, 0), (None, 0), (-1, 0), ("bad", 0), (False, 0)]:
        monitor.write_text(
            json.dumps({"isolated": True, "healthy": True, "backgroundRps": load})
        )
        assert lab_worker.allowance(30) == expected
    monitor.write_text("{")
    assert lab_worker.allowance(30) == 0
    monitor.write_text("null")
    assert lab_worker.allowance(30) == 0


@pytest.mark.parametrize(
    "observation,expected",
    [
        ({"visibleDelayMs": 5000}, "PASS"),
        ({"visibleDelayMs": 5001}, "FAIL"),
        ({"browser": "interrupted"}, "INSUFFICIENT"),
        ({"browser": "timeout"}, "FAIL"),
    ],
)
def test_preview_is_independent_of_http(observation, expected):
    steps = [scenario()]
    samples = schedule(steps)
    rows = [{"label": "step-" + str(i), "success": "true"} for i in range(2)]
    assert verdicts(steps, samples, rows, {"a": observation})[0]["verdict"] == expected
    assert verdicts(steps, samples, rows[:1], {})[0]["verdict"] == "INSUFFICIENT"
    rows[-1]["success"] = "false"
    assert verdicts(steps, samples, rows, {"a": observation})[0]["verdict"] == "FAIL"


def test_raw_evidence_and_advice_bounds():
    raw = "timeStamp,elapsed,label,success\n100,10,step-0,true\n200,20,step-1,false\n"
    summary, _ = measurements(raw)
    assert summary == dict(
        count=2, errors=1, meanMs=15, p95Ms=20, errorRate=0.5, durationMs=120, throughput=16.67
    )
    report = {
        "final": True,
        "results": [
            {"verdict": "FAIL", "actual": {"summary": summary, "labels": ["step-1", "step-0"]}}
        ],
    }
    assert reconcile(report, raw)["maxGapMs"] == 100
    with pytest.raises(ValueError):
        reconcile(report, raw.replace("false", "true"))
    with pytest.raises(ValidationError):
        Advice(
            observations=["o"],
            hypotheses=["h"],
            checks=["c"],
            targetRps=31,
            concurrency=1,
            durationSeconds=5,
        )


def test_only_explicit_c_reuse_adds_reviewed_suggestions():
    work = Work.model_validate(payload())
    work.knowledge = [Hint(id="h1", revision=2, action="preview", note="check boundary")]
    for strategy in ("A", "B", "C"):
        work.config.strategy = strategy
        work.config.useKnowledge = False
        assert not index(work).hints
        work.config.useKnowledge = True
        if strategy != "C":
            with pytest.raises(PlanningError):
                index(work)
    doc = index(work)
    batch = make_batch(doc, list(doc.requirements.values())[:1])
    assert batch.payload["reviewedSuggestions"] == [
        {"action": "preview", "note": "check boundary"}
    ]


def test_conflicts_are_local_to_the_affected_criterion():
    work = Work.model_validate(payload())
    prd = next(u for u in work.units if u.kind == "PRD")
    prd.content = prd.content.replace("## AC-08", "预期：上传确认后 8 秒内显示预览\n## AC-08")
    cases = baseline(index(work))
    assert [c["assertion"]["value"] for c in cases[0]["alternatives"]] == [5000, 8000]
    api = next(u for u in work.units if u.kind == "API")
    extra = api.model_copy(
        update={
            "id": "another",
            "path": "extra.md",
            "content": "## AC-07\nPOST /files\n提取：id=$.other",
        }
    )
    work.units.append(extra)
    cases = baseline(index(work))
    assert "提取路径冲突" in cases[0]["issue"] and "alternatives" not in cases[0]
    assert not cases[1]["issue"]


def test_preview_matches_execution_and_groups_out_of_order_rows(monkeypatch):
    from jmeter_plan import phase_results
    from test_planner import client, headers

    monkeypatch.setenv("REALENV_SERVICE_TOKEN", "local-test")
    path = "/internal/v1/jmeter-preview"
    steps = [scenario("a", [DOWNLOAD])]
    stage = {"targetRps": 2, "durationSeconds": 1, "concurrency": 2}
    steps[0]["authorization"]["load"] = {"weights": {"a": 100}, "stages": [stage, stage]}
    assert client.post(path, json=steps).status_code == 401
    response = client.post(path, json=steps, headers=headers)
    assert response.status_code == 200
    samples = schedule(steps)
    assert response.json()["jmx"] == compile_jmx(samples)
    assert [s["phase"] for s in response.json()["mapping"]] == [1, 1, 2, 2]
    rows = [
        dict(
            label=f"step-{i}",
            timeStamp=i * 500,
            elapsed=10 + i,
            success="false" if i == 3 else "true",
        )
        for i in reversed(range(4))
    ]
    phases = phase_results(samples, rows)
    assert [(p["p95Ms"], p["errors"]) for p in phases] == [(11, 0), (13, 1)]
    with pytest.raises(ValueError):
        phase_results(samples, rows[:-1] + rows[:1])
    stage["targetRps"] = 121
    assert client.post(path, json=steps, headers=headers).status_code == 422
