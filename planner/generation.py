"""Turn untrusted model selections into traceable, declarative test cases."""

import json
import re
from dataclasses import dataclass

import httpx

from documents import Index, Section, candidates
from domain import Decision, PlanningError, Scenario
from provider import PROMPT_VERSION, SENSITIVE, Provider


def is_concrete(expected: str) -> bool:
    return bool(expected and not re.search("待确认|未明确|待定|TBD", expected, re.I))


def criterion(req: Section, routes: list[str], refs: list[dict]) -> dict:
    expected, action, role = (req.field(key) for key in ("预期", "操作", "角色"))
    issue = ""
    if not routes:
        issue = "缺少关联接口"
    elif not action or not role or len(role) > 64:
        issue = "角色或操作不明确"
    elif not is_concrete(expected):
        issue = "预期结果未明确"
    return {
        "code": req.code,
        "criterionCode": req.code,
        "title": req.title,
        "role": role,
        "action": action,
        "expected": expected,
        "sourceId": req.unit.id,
        "risk": "WRITE" if any(not r.startswith("GET ") for r in routes) else "UNKNOWN",
        "routes": routes,
        "refs": [req.reference(), *refs],
        "issue": issue,
    }


def baseline(doc: Index):
    result = []
    for req in doc.requirements.values():
        selected = {k for k, ref in doc.evidence.items() if ref.code == req.code}
        matches = [ref for k, ref in doc.evidence.items() if k in selected]
        routes = list(dict.fromkeys(r for ref in matches for r in ref.routes))
        case = criterion(req, routes, [ref.reference() for ref in matches])
        rules = extraction_rules(doc, selected)
        choices = req.values("预期")
        if any(len(paths) > 1 for mapping in rules.values() for paths in mapping.values()):
            case["issue"] = "同一接口的响应提取路径冲突，请对照关联文件修订契约"
        elif (
            len(choices) > 1
            and case["issue"] == "预期结果未明确"
            and all(is_concrete(text) for text in choices)
        ):
            case["issue"] = "原文有多个不同预期，请选择本次验收依据"
            case["alternatives"] = [
                {"text": text, "assertion": assertion(text)} for text in choices
            ]
        if not case["issue"]:
            case["assertion"] = assertion(case["expected"])
        result.append(case)
    return result


def assertion(expected: str):
    """Derive simple comparisons only from explicit acceptance wording."""
    status = (
        re.fullmatch(
            r"(?:[^，,。；\d]+[，,]\s*)?(?:返回|响应)?(?:HTTP\s*)?(?:状态码[为：:]?)?\s*([1-5]\d\d)[。.]?",
            expected,
            re.IGNORECASE,
        )
        if re.search(r"返回|响应|HTTP|状态码", expected, re.IGNORECASE)
        else None
    )
    if status:
        return {"metric": "http.status", "operator": "eq", "value": int(status[1])}
    delay = re.fullmatch(
        r"[^，。；]+后\s*(\d{1,6})\s*(毫秒|秒)内(?:显示|可见|展示|看到).+[。.]?", expected
    )
    if delay:
        return {
            "metric": "visibleDelayMs",
            "operator": "lte",
            "value": int(delay[1]) * (1000 if delay[2] == "秒" else 1),
        }
    return {"metric": "business", "operator": "matches", "value": expected}


@dataclass
class Batch:
    payload: dict
    allowed: dict[str, list[str]]
    routes: dict[str, str]


def make_batch(doc: Index, requirements: list[Section]) -> Batch:
    allowed = {req.code: candidates(doc, req) for req in requirements}
    refs = {}
    routes = {}
    for key in dict.fromkeys(k for ids in allowed.values() for k in ids):
        item = doc.evidence[key]
        endpoints = {f"{key}.{i}": r for i, r in enumerate(item.routes, 1)}
        refs[key] = {
            "kind": item.unit.kind,
            "code": item.code,
            "title": item.title,
            "lines": item.lines,
            "routes": endpoints,
        }
        routes.update(endpoints)
    payload = {
        "criteria": [
            {
                "criterion": req.code,
                "title": req.title,
                "lines": req.lines,
                "candidates": allowed[req.code],
            }
            for req in requirements
        ],
        "evidence": refs,
    }
    if doc.hints:
        payload["reviewedSuggestions"] = [
            {"action": h.action, "note": h.note} for h in doc.hints
        ]
    text = json.dumps(payload, ensure_ascii=False)
    if len(text) > 40000:
        raise PlanningError("CONTEXT_LIMIT")
    if SENSITIVE.search(text):
        raise PlanningError("SENSITIVE_INPUT")
    return Batch(payload, allowed, routes)


def extraction_rules(doc: Index, selected: set[str]) -> dict:
    """Merge repeated endpoints across cited API sections, preserving conflicts."""
    rules = {}
    for ref in selected:
        section = doc.evidence[ref]
        if section.unit.kind != "API":
            continue
        routes = set(section.routes)
        route = None
        for line in section.lines:
            if line in routes:
                route = tuple(line.split())
            match = re.fullmatch(r"提取[:：]\s*(\w+)\s*=\s*(\$(?:\.\w+)+)", line)
            if match and route:
                key, source = match.groups()
                rules.setdefault(route, {}).setdefault(key, set()).add(source)
    return rules


def bindings(steps: list[dict], dependencies: list[int], path: str, rules: dict) -> dict:
    """Bind path variables only to response fields explicitly declared by the contract."""
    outputs = {}
    for number in dependencies:
        previous = steps[number - 1]
        route = previous["method"], previous["path"]
        for key, sources in rules.get(route, {}).items():
            if "{" + key + "}" not in path:
                continue
            if key in outputs or len(sources) != 1:
                raise PlanningError("INVALID_DEPENDENCY")
            (source,) = sources
            outputs[key] = {"stepNo": number, "responsePath": source}
    return outputs


def compile_steps(
    scenario: Scenario, selected: set[str], routes: dict, rules: dict
) -> list[dict]:
    steps = []
    for i, step in enumerate(scenario.steps, 1):
        ref = step.routeId.partition(".")[0]
        if ref not in selected or step.routeId not in routes:
            raise PlanningError("INVALID_REFERENCE")
        if any(dep < 1 or dep >= i for dep in step.dependsOn):
            raise PlanningError("INVALID_DEPENDENCY")
        method, path = routes[step.routeId].split(maxsplit=1)
        deps = sorted(set(step.dependsOn))
        bound = bindings(steps, deps, path, rules)
        steps.append(
            {
                "stepNo": i,
                "action": "http.request",
                "method": method,
                "path": path,
                "instruction": step.instruction,
                "inputs": {
                    key: value for key, value in step.inputs.items() if key not in bound
                },
                "bindings": bound,
                "dependsOn": deps,
                "ref": ref,
            }
        )
    return steps


def materialize(doc: Index, batch: Batch, decision: Decision) -> list[dict]:
    req = doc.requirements[decision.criterion]
    selected = {link.ref for link in decision.links}
    if len(selected) != len(decision.links) or not selected.issubset(batch.allowed[req.code]):
        raise PlanningError("INVALID_REFERENCE")
    refs = []
    routes = []
    for link in decision.links:
        item = doc.evidence[link.ref]
        refs.append(
            {
                **item.reference(),
                "ref": link.ref,
                "reason": link.reason,
                "method": "NUMBER" if item.code == req.code else "SEMANTIC",
            }
        )
        routes.extend(item.routes)
    base = criterion(req, list(dict.fromkeys(routes)), refs)
    issue = base["issue"] or decision.uncertainty
    if issue or not decision.scenarios:
        return [{**base, "issue": issue or "缺少可验证场景", "steps": []}]
    cases = []
    seen = set()
    rules = extraction_rules(doc, selected)
    for scenario in decision.scenarios:
        steps = compile_steps(scenario, selected, batch.routes, rules)
        fingerprint = json.dumps(
            [
                scenario.preconditions,
                [
                    (s["method"], s["path"], s["inputs"], s["dependsOn"], s["bindings"])
                    for s in steps
                ],
            ],
            sort_keys=True,
        )
        if fingerprint in seen:
            continue
        seen.add(fingerprint)
        cases.append(
            {
                **base,
                "code": f"{req.code}-{len(cases) + 1:02d}",
                "title": scenario.title,
                "criterionTitle": req.title,
                "scenarioKind": scenario.kind,
                "preconditions": scenario.preconditions,
                "steps": steps,
                "assertion": assertion(base["expected"]),
            }
        )
    return cases


REVIEW_REASONS = {
    "INVALID_REFERENCE": "模型引用了无效资料或路由，请复核接口关联",
    "INVALID_DEPENDENCY": "模型步骤依赖无效，请复核调用顺序",
}


def generate(doc: Index, provider: Provider, client: httpx.Client) -> list[dict]:
    requirements = list(doc.requirements.values())
    if len(requirements) > 24:
        raise PlanningError("CONTEXT_LIMIT")
    # Validate the entire submission before any model request.
    batches = [make_batch(doc, requirements[i : i + 6]) for i in range(0, len(requirements), 6)]
    result = []
    rejected = []
    for batch in batches:
        proposal = provider.complete(batch.payload, client)
        decisions = {d.criterion: d for d in proposal.decisions}
        if (
            len(decisions) != len(proposal.decisions)
            or decisions.keys() != batch.allowed.keys()
        ):
            raise PlanningError("INCOMPLETE_PLAN")
        for key in batch.allowed:
            try:
                cases = materialize(doc, batch, decisions[key])
            except PlanningError as exc:
                reason = REVIEW_REASONS.get(str(exc))
                if not reason:
                    raise
                # Discard the whole decision. Only the trusted PRD enters manual review.
                rejected.append(str(exc))
                base = criterion(doc.requirements[key], [], [])
                cases = [{**base, "issue": reason, "steps": []}]
            for case in cases:
                if doc.hints:
                    case["knowledge"] = [
                        {"id": h.id, "revision": h.revision} for h in doc.hints
                    ]
                result.append(
                    {**case, "model": provider.model, "promptVersion": PROMPT_VERSION}
                )
    if len(rejected) == len(requirements):
        raise PlanningError(rejected[0])
    return result
