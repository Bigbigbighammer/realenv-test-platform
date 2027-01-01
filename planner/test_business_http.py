"""Exercise the gateway contract without external access."""

import json

import pytest

from business_http import gateway_path, prepare
from jmeter_plan import compile_jmx, schedule


@pytest.mark.parametrize(
    "route",
    [
        "GET //host/items",
        "DELETE /a/../b",
        "POST /%2e%2e",
        "PATCH /a?x=1",
        "GET /$" + "{bad()}",
        "CONNECT /orders",
    ],
)
def test_only_relative_contract_paths(route):
    with pytest.raises(ValueError):
        gateway_path(route)


@pytest.mark.parametrize("method", ["POST", "PUT", "PATCH"])
def test_typed_json_and_path(method):
    step = {
        "method": method,
        "path": "/accounts/:id",
        "inputs": {"id": 23, "enabled": True, "count": 7, "label": "${team}"},
    }
    prepared = prepare(step, {"team": "工单"}, {})
    assert prepared.path == "/accounts/23"
    assert json.loads(prepared.body) == {"enabled": True, "count": 7, "label": "工单"}
    with pytest.raises(KeyError):
        prepare(step, {}, {})


def test_missing_variable_and_unsafe_response_cannot_be_used_as_path():
    step = {"method": "GET", "path": "/items/{id}", "inputs": {"q": "A & B"}}
    with pytest.raises(ValueError):
        prepare(step, {}, {})
    req = prepare(step, {"id": "item-1"}, {})
    assert req.path == "/items/item-1?q=A+%26+B" and not req.body
    step["bindings"] = {"id": {"stepNo": 1, "responsePath": "$.data.id"}}
    with pytest.raises(ValueError):
        prepare(step, {}, {(1, "$.data.id"): "../other"})


def test_compiler_uses_order_and_omits_private_values():
    step = {"method": "DELETE", "path": "/items/{id}", "inputs": {"id": "private-id"}}
    case = {
        "authorization": {},
        "caseId": "a",
        "requests": [step, step],
        "routes": ["DELETE /items/{id}"] * 2,
        "assertion": {"metric": "http.status", "value": 204},
    }
    samples = schedule([case])
    assert [s.expected for s in samples] == [None, 204]
    xml = compile_jmx(samples)
    assert "private-id" not in xml and "DELETE" in xml
    case["routes"][0] = "GET /items"
    with pytest.raises(ValueError):
        schedule([case])


def test_nested_body_and_response_binding_survive_planning():
    from test_intelligent import decision, fixture, run

    work = fixture()
    api = next(unit for unit in work.units if unit.kind == "API")
    api.content = "## 订单\nPOST /orders\n提取：id=$.data.id\nPATCH /items"
    proposal = decision()
    step = proposal["scenarios"][0]["steps"][1]
    step["inputs"] = {"notify": False}
    step["jsonBody"] = {
        "items": [{"orderId": "${response.id}", "team": "${team}", "note": None}]
    }
    result = run(work, [proposal], [])[0]["steps"][1]
    request = prepare(result, {"team": "demo"}, {(1, "$.data.id"): 28})
    assert request.path == "/items?notify=false"
    assert json.loads(request.body) == {
        "items": [{"orderId": 28, "team": "demo", "note": None}]
    }
    assert step["jsonBody"]["items"][0]["orderId"] == "${response.id}"


def test_no_implicit_response_disclosure():
    from domain import PlanningError
    from test_intelligent import decision, fixture, run

    proposal = decision()
    proposal["scenarios"][0]["steps"][1]["inputs"] = {"token": "${response.secret}"}
    with pytest.raises(PlanningError, match="INVALID_DEPENDENCY"):
        run(fixture(), [proposal], [])


def test_invalid_body_and_size_are_rejected():
    from pydantic import ValidationError

    from domain import Step

    with pytest.raises(ValidationError):
        Step(routeId="D1.1", instruction="创建", jsonBody=["x" * 8192])
    with pytest.raises(ValueError):
        prepare({"method": "GET", "path": "/orders", "jsonBody": []}, {}, {})
    with pytest.raises(KeyError):
        prepare(
            {"method": "POST", "path": "/orders", "jsonBody": [{"x": "${missing}"}]}, {}, {}
        )


def test_body_is_part_of_scenario_identity():
    from copy import deepcopy

    from test_intelligent import decision, fixture, run

    work = fixture()
    api = next(unit for unit in work.units if unit.kind == "API")
    api.content = "## 订单\nPOST /orders\nGET /orders"
    proposal = decision()
    first = proposal["scenarios"][0]
    first["steps"][0]["jsonBody"] = {"items": []}
    second = deepcopy(first)
    second["steps"][0]["jsonBody"] = {"items": [{"count": 1}]}
    proposal["scenarios"].append(second)
    assert len(run(work, [proposal], [])) == 2
