"""Contracts shared by the graph, HTTP adapter and planning strategies."""

import json
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, JsonValue, StringConstraints, field_validator

Strategy = Literal["A", "B", "C"]
Kind = Literal["PRD", "API", "MODEL", "CODE"]
Text = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=300)]


class PlanningError(Exception):
    """Stable public code. Never expose provider diagnostics or user documents."""


class Unit(BaseModel):
    id: str
    kind: Kind
    path: str
    content: str = Field(max_length=60000)


class Config(BaseModel):
    strategy: Strategy
    useKnowledge: bool = False


class Hint(BaseModel):
    id: Text
    revision: int
    action: Text
    note: str = Field(min_length=1, max_length=500)


class Work(BaseModel):
    jobId: str
    versionId: str
    config: Config
    units: list[Unit] = Field(min_length=1, max_length=32)
    knowledge: list[Hint] = Field(default_factory=list, max_length=5)


class StrictOutput(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, str_strip_whitespace=True)


class Link(StrictOutput):
    ref: Text
    reason: Text


class Step(StrictOutput):
    routeId: Text
    instruction: Text
    inputs: dict[Text, str | int | bool] = Field(default_factory=dict, max_length=12)
    dependsOn: list[int] = Field(default_factory=list, max_length=8)
    jsonBody: dict[str, JsonValue] | list[JsonValue] | None = None

    @field_validator("jsonBody")
    @classmethod
    def bounded_body(cls, body):
        if len(json.dumps(body, ensure_ascii=False, allow_nan=False).encode()) > 8192:
            raise ValueError("Body too large")
        return body


class Scenario(StrictOutput):
    title: Text
    kind: Literal["NORMAL", "BOUNDARY", "NEGATIVE", "CROSS_MODULE"]
    preconditions: list[Text] = Field(default_factory=list, max_length=6)
    steps: list[Step] = Field(min_length=1, max_length=8)


class Decision(StrictOutput):
    criterion: Text
    links: list[Link] = Field(max_length=12)
    scenarios: list[Scenario] = Field(max_length=3)
    uncertainty: str = Field(default="", max_length=250)
    reviewSteps: list[Text] = Field(default_factory=list, max_length=6)
    checks: dict[Literal["ui", "log", "db"], Text] = Field(default_factory=dict)
    signals: dict[Literal["ui", "log", "db"], Text] = Field(default_factory=dict)


class Proposal(StrictOutput):
    # Validate the envelope first, then validate each decision before use.
    decisions: list[dict] = Field(min_length=1, max_length=6)


class Acceptance(StrictOutput):
    section: Text
    role: str = Field(max_length=64)
    action: Text
    expected: Text


class Extraction(StrictOutput):
    requirements: list[Acceptance] = Field(min_length=1, max_length=24)
