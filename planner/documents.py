"""Index bounded Markdown documents and retain source anchors for model citations."""

import re
from dataclasses import dataclass

from domain import Hint, PlanningError, Unit, Work

HEADING = re.compile(r"^#{1,6}\s+(.+)$")
AC = re.compile(r"^(AC-[0-9]{1,10})(?![a-zA-Z0-9-])\s*(.*)$")
ROUTE = re.compile(r"^(GET|POST|PUT|PATCH|DELETE)\s+(/(?!/)[^\s\\#]*)$")


@dataclass
class Section:
    unit: Unit
    line: int
    code: str
    title: str
    lines: list[str]
    extracted: dict[str, str] | None = None

    @property
    def routes(self) -> list[str]:
        if self.unit.kind != "API":
            return []
        return list(
            dict.fromkeys(line for line in [self.title, *self.lines] if ROUTE.fullmatch(line))
        )

    def values(self, name: str) -> list[str]:
        values = {
            m[1].strip() for line in self.lines if (m := re.match(name + r"\s*[:：](.*)", line))
        }
        return sorted(values)

    def field(self, name: str) -> str:
        if self.extracted is not None:
            return self.extracted[name]
        values = self.values(name)
        return values[0] if len(values) == 1 else ""

    def reference(self) -> dict:
        return {
            "sourceId": self.unit.id,
            "kind": self.unit.kind,
            "file": self.unit.path,
            "line": self.line,
            "title": self.title,
            "lines": self.lines,
        }


def sections(unit: Unit):
    current = Section(unit, 1, "", "", [])
    for i, raw in enumerate(unit.content.splitlines(), 1):
        line = raw.strip()
        match = HEADING.match(line)
        if match:
            if current.lines or current.code or current.routes:
                yield current
            heading = match[1]
            ac = AC.match(heading)
            code, title = ac.groups() if ac else ("", heading)
            current = Section(unit, i, code, title or code, [])
        elif line:
            current.lines.append(line)
    if current.lines or current.code or current.routes:
        yield current


@dataclass
class Index:
    requirements: dict[str, Section]
    evidence: dict[str, Section]
    hints: list[Hint]
    documents: list[Unit]


def redact_examples(unit: Unit) -> Unit:
    if unit.kind != "API":
        return unit
    text = re.sub(
        r'"(?:password|secret|access[_-]?token|api[_-]?key)"\s*:\s*"(?:[^"\\\n]|\\.)*"',
        '"[已脱敏字段]":"***"',
        unit.content,
        flags=re.I,
    )
    return unit.model_copy(update={"content": text})


def index(work: Work) -> Index:
    required = {"PRD", "API"}
    units = [u for u in work.units if work.config.strategy != "B" or u.kind in required]
    if not required <= {u.kind for u in units}:
        raise PlanningError("MISSING_SOURCES")
    if work.config.strategy == "C":
        # Do not disclose example credential values or include them in model citations.
        units = [redact_examples(unit) for unit in units]
    reqs, refs = {}, {}
    for unit in sorted(units, key=lambda u: (u.kind, u.path)):
        for part in sections(unit):
            if unit.kind != "PRD":
                refs[f"D{len(refs) + 1}"] = part
            elif part.code or (part.title and part.field("操作")):
                # Project-version order is reproducible across groups, including the A baseline.
                if not part.code:
                    part.code = f"AUTO-{len(reqs) + 1}"
                if part.code in reqs:
                    raise PlanningError("DUPLICATE_CRITERION")
                reqs[part.code] = part
    if (not reqs and work.config.strategy != "C") or len(reqs) > 300:
        raise PlanningError("NO_CRITERIA" if not reqs else "TOO_MANY_CRITERIA")
    if work.config.useKnowledge and (work.config.strategy != "C" or not work.knowledge):
        raise PlanningError("MISSING_SOURCES")
    return Index(
        reqs,
        refs,
        work.knowledge if work.config.useKnowledge else [],
        units if work.config.strategy == "C" else [],
    )


def terms(text: str):
    """Identifier tokens and overlapping Chinese bigrams for recall before LLM ranking."""
    words = re.findall(r"[a-z0-9_]+|[\u4e00-\u9fff]+", text.lower())
    return {
        term
        for w in words
        for term in (
            [w] if w.isascii() or len(w) < 2 else [w[i : i + 2] for i in range(len(w) - 1)]
        )
    }


def candidates(doc: Index, req: Section) -> list[str]:
    query = terms(req.title + " " + " ".join(req.lines))
    selected = []
    for kind in ("API", "MODEL", "CODE"):
        group = []
        for key, item in doc.evidence.items():
            if item.unit.kind != kind:
                continue
            words = terms(item.title + " " + " ".join(item.lines)[:1200])
            score = len(query & words) / max(len(query | words), 1)
            group.append((item.code == req.code, score, key))
        # Keep candidates even with no shared words: the model can link synonyms.
        selected.extend(
            k for _, _, k in sorted(group, reverse=True)[: (6 if kind == "API" else 3)]
        )
    return selected
