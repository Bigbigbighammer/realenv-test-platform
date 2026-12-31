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
