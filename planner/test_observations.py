"""Correlate only the current case and fail closed on incomplete evidence."""

import json

import pytest

from observations import Observations, log_events, observe


@pytest.mark.parametrize("prefix", ["", "x" * 1048576 + "\n"])
def test_log_window_only_reads_current_trace(prefix, tmp_path):
    path = tmp_path / "events.jsonl"
    path.write_text(
        prefix + '{"traceId":"old","event":"created"}\n{"traceId":"new","event":"sent"}\n'
    )
    assert log_events(path, "new") == ["sent"]
    assert (
        observe("", {"log": str(path)}, "new", "log", "created", "created")["status"]
        == "INSUFFICIENT"
    )
    result = observe("", {"log": str(path)}, "new", "log", "sent", "sent")
    assert result["status"] == "PASS" and result["evidenceId"]


def test_trace_per_case_and_no_load_sampling(monkeypatch):
    monkeypatch.setattr("observations.profile", lambda base: {"db": {"schema": "fixture"}})
    steps = [
        {"caseId": i, "authorization": {}, "checks": {"db": "状态"}, "signals": {"db": "ok"}}
        for i in ["a", "b"]
    ]
    steps.append({**steps[0], "caseId": "load", "authorization": {"load": {"stages": [1]}}})
    session = Observations("local", steps)
    one = session.headers("a", {})["X-RealEnv-Trace"]
    two = session.headers("b", {})["X-RealEnv-Trace"]
    assert one != two and session.headers("load", {}) == {}
    monkeypatch.setattr(
        "observations.database_state",
        lambda config, trace: "ok" if trace == one else "sensitive-record",
    )
    results = [{"caseId": s["caseId"], "verdict": "PASS", "reason": "HTTP"} for s in steps]
    session.evaluate(results)
    assert [row["verdict"] for row in results] == ["PASS", "FAIL", "PASS"]
    assert "sensitive-record" not in json.dumps(results)
    assert "checks" not in results[-1]


@pytest.mark.parametrize(
    ("base", "expected"),
    [("FAIL", "FAIL"), ("PASS", "INSUFFICIENT"), ("INSUFFICIENT", "INSUFFICIENT")],
)
def test_unavailable_does_not_override_failure(base, expected, monkeypatch):
    monkeypatch.delenv("REALENV_EVIDENCE_CONFIG", raising=False)
    step = {"caseId": "x", "authorization": {}, "checks": {"ui": "visible"}}
    row = {"caseId": "x", "verdict": base, "reason": "HTTP"}
    Observations("", [step]).evaluate([row])
    assert row["verdict"] == expected and row["originalVerdict"] == base
    assert row["checks"][0]["status"] == "UNAVAILABLE"


def test_signal_requires_cited_source():
    from test_intelligent import decision, fixture, run

    proposal = decision()
    proposal.update(checks={"db": "订单创建后已写入"}, signals={"db": "UNSUPPORTED"})
    case = run(fixture(), [proposal], [])[0]
    assert case["checks"] == proposal["checks"] and case["signals"] == {}
