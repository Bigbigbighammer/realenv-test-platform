"""Local, deterministic planner. No uploaded code is executed."""
import os
import re
import secrets
from typing import Literal, TypedDict

from fastapi import FastAPI, Header, HTTPException
from langgraph.graph import END, START, StateGraph
from pydantic import BaseModel, Field

app = FastAPI(title="RealEnv planning service", docs_url=None, redoc_url=None)
HEADING = re.compile(r"^#{1,6}\s+(AC-\d{1,10})(?!\w|-)\s*(.*)$")
ROUTE = re.compile(r"^(GET|POST|PUT|PATCH|DELETE)\s+(/\S+)$")


class Unit(BaseModel):
    id: str
    kind: Literal["PRD", "API", "MODEL", "CODE"]
    path: str
    content: str = Field(max_length=60000)


class Work(BaseModel):
    jobId: str
    versionId: str
    config: dict
    units: list[Unit] = Field(min_length=1, max_length=32)


class State(TypedDict, total=False):
    work: Work
    sections: dict
    cases: list[dict]


def parse(state: State):
    sections = {}
    for unit in state["work"].units:
        current = None
        for line_no, line in enumerate(unit.content.splitlines(), 1):
            line = line.strip()
            match = HEADING.match(line)
            if match:
                code, title = match.groups()
                current = {"sourceId": unit.id, "file": unit.path, "line": line_no,
                           "kind": unit.kind, "title": title, "lines": []}
                sections.setdefault(code, []).append(current)
            elif line.startswith("#"):
                current = None
            elif current and line:
                current["lines"].append(line)
    return {"sections": sections}


def assemble(state: State):
    cases = []
    for code, refs in state["sections"].items():
        prds = [r for r in refs if r["kind"] == "PRD"]
        if not prds:
            continue
        if len(prds) != 1:
            raise ValueError("DUPLICATE_CRITERION")
        prd = prds[0]
        routes = list(dict.fromkeys(line for ref in refs if ref["kind"] == "API"
                                    for line in ref["lines"] if ROUTE.fullmatch(line)))
        fields = {}
        for line in prd["lines"]:
            pair = re.split(r"[:：]", line, maxsplit=1)
            if len(pair) == 2:
                fields.setdefault(pair[0].strip(), set()).add(pair[1].strip())
        def single(name):
            values = fields.get(name, set())
            return next(iter(values)) if len(values) == 1 else ""

        expected = single("预期")
        action, role = single("操作"), single("角色")
        issue = ""
        if not routes:
            issue = "缺少关联接口"
        elif not action or not role or len(role) > 64:
            issue = "角色或操作不明确"
        elif not expected or re.search("待确认|未明确|待定|TBD", expected, re.I):
            issue = "预期结果未明确"
        cases.append({
            "code": code, "title": prd["title"] or code, "role": role,
            "action": action, "expected": expected, "sourceId": prd["sourceId"],
            "risk": "WRITE" if any(not r.startswith("GET ") for r in routes) else "UNKNOWN",
            "routes": routes, "refs": refs, "issue": issue,
        })
    if not cases or len(cases) > 300:
        raise ValueError("NO_CRITERIA" if not cases else "TOO_MANY_CRITERIA")
    return {"cases": cases}


graph = StateGraph(State)
graph.add_node("parse", parse)
graph.add_node("assemble", assemble)
graph.add_edge(START, "parse")
graph.add_edge("parse", "assemble")
graph.add_edge("assemble", END)
planner = graph.compile()


@app.get("/health")
def health():
    return {"status": "UP"}


@app.post("/internal/v1/plan-drafts")
def generate(work: Work, authorization: str = Header(default="")):
    token = os.getenv("REALENV_SERVICE_TOKEN")
    if not token or not secrets.compare_digest(authorization, "Bearer " + token):
        raise HTTPException(401, "UNAUTHORIZED")
    if work.config.get("strategy") != "A" or work.config.get("useKnowledge"):
        raise HTTPException(422, "UNSUPPORTED_STRATEGY")
    try:
        cases = planner.invoke({"work": work})["cases"]
    except ValueError as exc:
        raise HTTPException(422, str(exc)) from exc
    return {"jobId": work.jobId, "versionId": work.versionId, "cases": cases}
