"""Authenticated planning endpoint and LangGraph workflow."""

import os
import secrets
from typing import TypedDict

import httpx
from fastapi import FastAPI, Header, HTTPException
from langgraph.graph import END, START, StateGraph

from documents import Index, index
from domain import PlanningError, Work
from generation import baseline, generate
from jmeter_plan import compile_jmx, mapping, schedule
from lab_report import StageMetrics, suggest
from lab_target import probe
from provider import Provider

app = FastAPI(title="RealEnv planning service", docs_url=None, redoc_url=None)


class State(TypedDict, total=False):
    work: Work
    documents: Index
    cases: list[dict]


def parse(state: State):
    return {"documents": index(state["work"])}


def plan(state: State):
    if state["work"].config.strategy == "A":
        return {"cases": baseline(state["documents"])}
    with httpx.Client(timeout=httpx.Timeout(55, connect=8), trust_env=False) as client:
        return {"cases": generate(state["documents"], Provider.configured(), client)}


graph = StateGraph(State)
graph.add_node("index", parse)
graph.add_node("plan", plan)
graph.add_edge(START, "index")
graph.add_edge("index", "plan")
graph.add_edge("plan", END)
planner = graph.compile()


@app.get("/health")
def health():
    return {"status": "UP"}


def authorize(authorization: str):
    token = os.getenv("REALENV_SERVICE_TOKEN")
    if not token or not secrets.compare_digest(authorization, "Bearer " + token):
        raise HTTPException(401, "UNAUTHORIZED")


@app.post("/internal/v1/report-analysis")
def report_analysis(metrics: StageMetrics, authorization: str = Header(default="")):
    authorize(authorization)
    try:
        return suggest(metrics.model_dump())
    except PlanningError as exc:
        raise HTTPException(422, str(exc)) from None


@app.post("/internal/v1/environment-check")
def environment_check(target: dict, authorization: str = Header(default="")):
    authorize(authorization)
    return probe(target)


@app.post("/internal/v1/jmeter-preview")
def preview(steps: list[dict], authorization: str = Header(default="")):
    authorize(authorization)
    try:
        if not steps or sum(len(step["routes"]) for step in steps) > 120:
            raise ValueError
        load = steps[0]["authorization"].get("load")
        if load and sum(s["targetRps"] * s["durationSeconds"] for s in load["stages"]) > 120:
            raise ValueError
        samples = schedule(steps)
        return {
            "jmx": compile_jmx(
                samples, steps[0]["authorization"].get("scope", {}).get("target")
            ),
            "mapping": mapping(samples),
        }
    except (ValueError, TypeError, IndexError, KeyError):
        raise HTTPException(422, "INVALID_SCRIPT") from None


@app.post("/internal/v1/plan-drafts")
def draft(work: Work, authorization: str = Header(default="")):
    authorize(authorization)
    try:
        cases = planner.invoke({"work": work})["cases"]
    except PlanningError as exc:
        raise HTTPException(422, str(exc)) from None
    return {"jobId": work.jobId, "versionId": work.versionId, "cases": cases}
