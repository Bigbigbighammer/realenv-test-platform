"""Offline planning and analysis tests. All model calls terminate at MockTransport."""

import json

import httpx
import pytest

from documents import index
from domain import PlanningError, Work
from generation import generate
from provider import Provider
from test_planner import client, headers


def project():
    files = [
        ("PRD", "## 验收表\n| 功能 | 预期 |\n| 查看 | 只能看自己的消息 |"),
        ("API", '## GET /messages/:id\n示例 {"password": "fixture-private"}'),
        ("API", "## GET /profiles\n用户资料"),
        ("MODEL", "## 消息\nowner_id"),
        ("CODE", "## 服务\ncheckOwner"),
    ]
    return Work.model_validate(
        {
            "jobId": "j",
            "versionId": "v",
            "config": {"strategy": "C"},
            "units": [
                {"id": str(i), "kind": kind, "path": f"{i}.md", "content": text}
                for i, (kind, text) in enumerate(files)
            ],
        }
    )


def plan(work, calls, quote="只能看自己的消息"):
    def reply(request):
        data = json.loads(request.content)
        payload = json.loads(data["messages"][1]["content"])
        calls.append(payload)
        if "sections" in payload:
            content = {
                "requirements": [
                    dict(section="P1", role="用户", action="查看消息", expected=quote)
                ]
            }
        else:
            content = {
                "decisions": [
                    dict(
                        criterion="AUTO-1",
                        links=[{"ref": "D1", "reason": "获取详情"}],
                        scenarios=[
                            dict(
                                kind="NORMAL",
                                title="本人消息",
                                steps=[dict(routeId="D1.1", instruction="查看消息")],
                            )
                        ],
                        checks={"ui": "仅显示本人消息"},
                        reviewSteps=["核对页面"],
                    )
                ]
            }
        return httpx.Response(
            200, json={"choices": [{"message": {"content": json.dumps(content)}}]}
        )

    with httpx.Client(transport=httpx.MockTransport(reply)) as session:
        return generate(index(work), Provider("http://localhost", "fixture", ""), session)


def test_table_and_all_documents_with_heading_routes():
    calls = []
    case = plan(project(), calls)[0]
    assert len(calls) == 2
    for payload in calls:
        assert len(payload["documents"]) == 5
        assert "fixture-private" not in json.dumps(payload)
    assert calls[1]["evidence"]["D2"]["routes"] == {"D2.1": "GET /profiles"}
    assert case["steps"][0]["path"] == "/messages/:id"
    assert case["checks"] == {"ui": "仅显示本人消息"}
    assert case["reviewSteps"] == ["核对页面"]
    assert case["refs"][0]["line"] == 1 and case["expected"] == "只能看自己的消息"
    assert "fixture-private" not in json.dumps(case)


def test_missing_quote_never_becomes_a_verified_requirement():
    calls = []
    with pytest.raises(PlanningError, match="INVALID_REFERENCE"):
        plan(project(), calls, "编造预期")
    assert len(calls) == 1


@pytest.mark.parametrize(
    ("text", "error"),
    [("password: fixture", "SENSITIVE_INPUT"), ("x" * 40500, "CONTEXT_LIMIT")],
)
def test_validate_all_files_before_first_call(text, error):
    work = project()
    work.units[-1].content += text
    calls = []
    with pytest.raises(PlanningError, match=error):
        plan(work, calls)
    assert not calls


def test_analysis_accepts_only_authorized_aggregate_metrics(monkeypatch):
    monkeypatch.setenv("REALENV_SERVICE_TOKEN", "local-test")
    calls = []
    monkeypatch.setattr(
        "main.suggest", lambda facts: calls.append(facts) or {"observations": ["ok"]}
    )
    url = "/internal/v1/report-analysis"
    facts = dict(
        count=2,
        errors=0,
        p95Ms=10,
        meanMs=8,
        errorRate=0.0,
        throughput=2,
        durationMs=1000,
        passed=1,
        failed=0,
        insufficient=0,
    )
    assert client.post(url, json=facts).status_code == 401
    assert (
        client.post(
            url, json={**facts, "headers": {"cookie": "x"}}, headers=headers
        ).status_code
        == 422
    )
    assert client.post(url, json=facts, headers=headers).status_code == 200
    assert calls == [facts]


def test_invalid_model_shape_is_isolated_without_using_its_steps():
    from test_intelligent import decision, fixture, run

    work = fixture()
    prd = next(unit for unit in work.units if unit.kind == "PRD")
    prd.content += "\n## AC-08 下载\n角色：访客\n操作：下载\n预期：禁止下载"
    invalid = decision()
    invalid["criterion"] = "AC-08"
    invalid["scenarios"][0]["steps"][0]["inputs"] = {"nested": ["unsafe"]}
    ready, pending = run(work, [decision(), invalid], [])
    assert ready["steps"] and not ready["issue"]
    assert pending["issue"] and not pending["steps"] and not pending["routes"]
    assert pending["expected"] == "禁止下载"
    assert "unsafe" not in json.dumps(pending)


@pytest.mark.parametrize("status", [200, 503])
def test_one_correction_only_targets_invalid_decision(status):
    from test_intelligent import decision, fixture

    work = fixture()
    prd = next(unit for unit in work.units if unit.kind == "PRD")
    prd.content += "\n## AC-08 下载\n角色：访客\n操作：下载\n预期：禁止下载"
    calls = []

    def reply(request):
        data = json.loads(json.loads(request.content)["messages"][1]["content"])
        calls.append(data)
        if len(calls) == 1:
            items = [decision(), {"criterion": "AC-08", "bad": "untrusted-raw"}]
        else:
            if status != 200:
                return httpx.Response(status)
            items = [
                {
                    "criterion": "AC-08",
                    "links": [],
                    "scenarios": [],
                    "reviewSteps": ["检查下载提示"],
                    "uncertainty": "请补充下载接口",
                }
            ]
        content = json.dumps({"decisions": items})
        return httpx.Response(200, json={"choices": [{"message": {"content": content}}]})

    with httpx.Client(transport=httpx.MockTransport(reply)) as client:
        ready, pending = generate(index(work), Provider("http://localhost", "mock", ""), client)
    assert len(calls) == 2 and calls[1]["correctFormat"]
    assert [c["criterion"] for c in calls[1]["criteria"]] == ["AC-08"]
    assert "untrusted-raw" not in json.dumps(calls[1])
    assert ready["steps"] and not pending["steps"]
    if status == 200:
        assert pending["issue"] == "请补充下载接口"
        assert pending["reviewSteps"] == ["检查下载提示"]
    else:
        assert "格式无效" in pending["issue"]
