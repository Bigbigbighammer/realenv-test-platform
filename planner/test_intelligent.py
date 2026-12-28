"""Model isolation and validation tests. No credentials or network required."""

import json

import httpx
import pytest

from documents import index
from domain import PlanningError, Work
from generation import generate
from provider import Provider
from test_planner import payload


def fixture(strategy="C"):
    data = payload()
    data["config"]["strategy"] = strategy
    for unit in data["units"]:
        if unit["kind"] == "PRD":
            unit["content"] = unit["content"].split("## AC-08")[0]
        elif unit["kind"] == "API":
            unit["content"] = "## 异步缩略图\nPOST /files\nGET /files/{id}/preview"
        else:
            unit["content"] += "\nother-only-" + unit["kind"]
    return Work.model_validate(data)


def decision():
    return {
        "criterion": "AC-07",
        "links": [{"ref": "D1", "reason": "预览与缩略图是同一资源"}],
        "scenarios": [
            {
                "kind": "NORMAL",
                "title": "验证预览",
                "steps": [
                    {
                        "routeId": "D1.1",
                        "instruction": "上传",
                        "inputs": {"filename": "demo.png"},
                    },
                    {"routeId": "D1.2", "instruction": "读取预览", "dependsOn": [1]},
                ],
            }
        ],
    }


def run(work, responses, calls):
    def respond(request):
        body = json.loads(request.content)
        calls.append(body["messages"][1]["content"])
        content = json.dumps({"decisions": responses})
        return httpx.Response(200, json={"choices": [{"message": {"content": content}}]})

    with httpx.Client(transport=httpx.MockTransport(respond)) as client:
        return generate(index(work), Provider("http://localhost", "stub", ""), client)


@pytest.mark.parametrize("strategy", ["B", "C"])
def test_selective_disclosure_and_semantic_link(strategy):
    calls = []
    cases = run(fixture(strategy), [decision()], calls)
    for marker in ("other-only-MODEL", "other-only-CODE"):
        assert (marker in calls[0]) == (strategy == "C")
    case = cases[0]
    assert case["refs"][1]["method"] == "SEMANTIC"
    assert case["refs"][1]["line"] == 1
    assert case["steps"][1]["path"] == "/files/{id}/preview"
    assert case["assertion"] == {"metric": "visibleDelayMs", "operator": "lte", "value": 5000}


def test_missing_expected_is_never_inferred():
    work = fixture()
    prd = next(u for u in work.units if u.kind == "PRD")
    prd.content = prd.content.replace("上传确认后 5 秒内显示预览", "待确认")
    case = run(work, [decision()], [])[0]
    assert case["issue"] and not case["steps"] and "assertion" not in case


def test_unnumbered_prd_and_explicit_response_binding():
    work = fixture()
    for unit in work.units:
        if unit.kind == "PRD":
            unit.content = unit.content.replace("AC-07 ", "")
        if unit.kind == "API":
            unit.content = unit.content.replace(
                "POST /files", "POST /files\n提取：id=$.data.id"
            )
    proposal = decision()
    proposal["criterion"] = "AUTO-1"
    proposal["scenarios"][0]["steps"][1]["inputs"] = {"id": "fixture"}
    case = run(work, [proposal], [])[0]
    step = case["steps"][1]
    assert case["criterionCode"] == "AUTO-1"
    assert step["bindings"] == {"id": {"stepNo": 1, "responsePath": "$.data.id"}}
    assert "id" not in step["inputs"]


def test_repeated_endpoint_shares_only_unambiguous_cited_extractions():
    work = fixture()
    api = next(u for u in work.units if u.kind == "API")
    api.content += "\n## 另一处上传说明\nPOST /files\n提取：id=$.data.id"
    proposal = decision()
    assert not run(work, [proposal], [])[0]["steps"][1]["bindings"]
    proposal["links"].append({"ref": "D2", "reason": "上传响应说明"})
    step = run(work, [proposal], [])[0]["steps"][1]
    assert step["bindings"]["id"]["responsePath"] == "$.data.id"
    api.content = api.content.replace("POST /files\nGET", "POST /files\n提取：id=$.id\nGET")
    with pytest.raises(PlanningError, match="INVALID_DEPENDENCY"):
        run(work, [proposal], [])


def test_rejects_credentials_before_transport():
    work = fixture()
    work.units[0].content += "\npassword: invalid"
    calls = []
    with pytest.raises(PlanningError, match="SENSITIVE_INPUT"):
        run(work, [decision()], calls)
    assert not calls


@pytest.mark.parametrize(
    ("change", "code"),
    [
        ({"routeId": "D7.1"}, "INVALID_REFERENCE"),
        ({"routeId": "D1.8"}, "INVALID_REFERENCE"),
        ({"dependsOn": [2]}, "INVALID_DEPENDENCY"),
        ({"dependsOn": [0]}, "INVALID_DEPENDENCY"),
        ({"command": "x"}, "MODEL_OUTPUT"),
        ({"inputs": {"key": []}}, "MODEL_OUTPUT"),
    ],
)
def test_rejects_unsafe_or_invalid_steps(change, code):
    item = decision()
    item["scenarios"][0]["steps"][1].update(change)
    with pytest.raises(PlanningError, match=code):
        run(fixture(), [item], [])


def test_complete_coverage_and_deduplication():
    with pytest.raises(PlanningError, match="INCOMPLETE_PLAN"):
        run(fixture(), [decision(), decision()], [])
    item = decision()
    item["scenarios"] *= 2
    assert len(run(fixture(), [item], [])) == 1


def test_bad_reference_is_isolated_from_valid_criteria():
    work = fixture()
    prd = next(u for u in work.units if u.kind == "PRD")
    prd.content += "\n" + prd.content.replace("AC-07", "AC-08")
    invalid = decision()
    invalid["criterion"] = "AC-08"
    invalid["links"][0]["ref"] = "D999"
    ready, pending = run(work, [decision(), invalid], [])
    assert ready["steps"] and not ready["issue"]
    assert pending["issue"] and not pending["steps"] and not pending["routes"]
    assert [r["kind"] for r in pending["refs"]] == ["PRD"]
    assert "assertion" not in pending


def test_secret_does_not_follow_provider_change(monkeypatch):
    monkeypatch.setenv("REALENV_LLM_BASE_URL", "https://example.invalid/v1")
    monkeypatch.setenv("DEEPSEEK_API_KEY", "local-test")
    monkeypatch.delenv("REALENV_LLM_API_KEY", raising=False)
    with pytest.raises(PlanningError, match="MODEL_CONFIG"):
        Provider.configured()


def test_provider_error_is_sanitized():
    def reject(request):
        return httpx.Response(429, text="private diagnostics")

    with httpx.Client(transport=httpx.MockTransport(reject)) as client:
        with pytest.raises(PlanningError, match="^MODEL_LIMIT$"):
            Provider("http://localhost", "stub", "").complete({}, client)
