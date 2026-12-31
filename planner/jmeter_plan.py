"""Compile approved cases to gateway-bound JMeter samplers."""

import csv
import io
import math
from dataclasses import dataclass
from xml.etree import ElementTree as ET

from business_http import gateway_path
from lab_target import expand, header_names

UPLOAD = "POST /files"
PREVIEW = "GET /files/{id}/preview"
DOWNLOAD = "GET /files/{id}/download"


@dataclass(frozen=True)
class Sample:
    case: str
    route: str
    expected: int | None
    lane: int = 0
    offset: int = 0
    phase: int = 1
    number: int = 1

    @property
    def business(self):
        return self.route not in (UPLOAD, PREVIEW, DOWNLOAD)


def rate(capacity, reserve, background, approved):
    if type(background) is not int or background < 0:
        return 0
    return max(0, min(approved, capacity - reserve - background))


def schedule(steps):
    auth = steps[0]["authorization"]
    load = auth.get("load")
    cases = {s["caseId"]: s for s in steps}

    def sample(case, route, lane=0, offset=0, phase=1, number=1):
        business = route not in (UPLOAD, PREVIEW, DOWNLOAD)
        if business:
            gateway_path(route)
            request = cases[case]["requests"][number - 1]
            if request["method"] + " " + request["path"] != route:
                raise ValueError("Request mapping mismatch")
        check = cases[case].get("assertion") or {}
        code = None if business else (403 if route == DOWNLOAD else 200)
        if check.get("metric") == "http.status" and number == len(cases[case]["routes"]):
            code = int(check["value"])
        if code is not None and not 100 <= code <= 599:
            raise ValueError("Invalid response code")
        return Sample(case, route, code, lane, offset, phase, number)

    if not load:
        return [
            sample(c, r, number=i)
            for c, s in cases.items()
            for i, r in enumerate(s["routes"], 1)
        ]
    weights = load["weights"]
    balance = dict.fromkeys(sorted(weights), 0)
    result = []
    elapsed = 0
    for phase, stage in enumerate(load["stages"], 1):
        target = stage["targetRps"]
        for i in range(stage["durationSeconds"] * target):
            for key in balance:
                balance[key] += weights[key]
            case = max(balance, key=balance.get)
            balance[case] -= 100
            result.append(
                sample(
                    case,
                    cases[case]["routes"][0],
                    i % stage["concurrency"],
                    elapsed + round(1000 * i / target),
                    phase,
                )
            )
        elapsed += stage["durationSeconds"] * 1000
    return result


def node(parent, tag, gui, title):
    item = ET.SubElement(parent, tag, guiclass=gui, testclass=tag, testname=title)
    return item, ET.SubElement(parent, "hashTree")


def prop(parent, key, value):
    tag = "boolProp" if isinstance(value, bool) else "stringProp"
    ET.SubElement(parent, tag, name=key).text = (
        str(value).lower() if isinstance(value, bool) else str(value)
    )


def compile_jmx(samples, target=None):
    root = ET.Element("jmeterTestPlan", version="1.2", properties="5.0", jmeter="5.6.3")
    plan, tree = node(ET.SubElement(root, "hashTree"), "TestPlan", "TestPlanGui", "Local lab")
    args = ET.SubElement(
        plan, "elementProp", name="TestPlan.user_defined_variables", elementType="Arguments"
    )
    ET.SubElement(args, "collectionProp", name="Arguments.arguments")
    if target:
        # Keep admission and cancellation in the loopback gateway, even for configured targets.
        destination = (
            "fixture"
            if target["protocol"] == "fixture"
            else f"{target['protocol']}://{target['address']}:{target['port']}"
            + expand(target["basePath"], target["variables"])
        )
        prop(plan, "TestPlan.comments", "Gateway destination: " + destination)
        manager, _ = node(tree, "HeaderManager", "HeaderPanel", "Project environment")
        values = ET.SubElement(manager, "collectionProp", name="HeaderManager.headers")
        for i, name in enumerate(header_names(target)):
            item = ET.SubElement(values, "elementProp", name="", elementType="Header")
            prop(item, "Header.name", name)
            prop(item, "Header.value", "${__P(header" + str(i) + ",)}")
    for lane in sorted({s.lane for s in samples}):
        group, items = node(tree, "ThreadGroup", "ThreadGroupGui", f"lane-{lane}")
        prop(group, "ThreadGroup.on_sample_error", "continue")
        controller = ET.SubElement(
            group,
            "elementProp",
            name="ThreadGroup.main_controller",
            elementType="LoopController",
        )
        prop(controller, "LoopController.continue_forever", False)
        ET.SubElement(controller, "intProp", name="LoopController.loops").text = "1"
        prop(group, "ThreadGroup.num_threads", 1)
        prop(group, "ThreadGroup.ramp_time", 0)
        last = 0
        for index, s in enumerate(samples):
            if s.lane != lane:
                continue
            sampler, details = node(
                items, "HTTPSamplerProxy", "HttpTestSampleGui", f"step-{index}"
            )
            args = ET.SubElement(
                sampler, "elementProp", name="HTTPsampler.Arguments", elementType="Arguments"
            )
            fields = ET.SubElement(args, "collectionProp", name="Arguments.arguments")
            method, path = s.route.split()
            if s.route == UPLOAD:
                prop(sampler, "HTTPSampler.postBodyRaw", True)
                arg = ET.SubElement(fields, "elementProp", name="", elementType="HTTPArgument")
                prop(arg, "HTTPArgument.always_encode", False)
                prop(arg, "Argument.value", "fixture-image")
                prop(arg, "Argument.metadata", "=")
            file_id = (
                "${fileId}"
                if any(x.case == s.case and x.route == UPLOAD for x in samples[:index])
                else "demo-file"
            )
            path = gateway_path(s.route) if s.business else path.replace("{id}", file_id)
            for key, value in {
                "domain": "127.0.0.1",
                "port": "${__P(port,0)}",
                "protocol": "http",
                "method": method,
                "path": "/${__P(session,closed)}/" + str(index) + path,
                "connect_timeout": 2000,
                "response_timeout": 5000,
                "follow_redirects": False,
                "auto_redirects": False,
            }.items():
                prop(sampler, "HTTPSampler." + key, value)
            if s.offset > last:
                timer, _ = node(details, "ConstantTimer", "ConstantTimerGui", "pace")
                prop(timer, "ConstantTimer.delay", s.offset - last)
            last = s.offset
            if s.route == UPLOAD:
                extractor, _ = node(
                    details, "JSONPostProcessor", "JSONPostProcessorGui", "fileId"
                )
                for key, value in {
                    "referenceNames": "fileId",
                    "jsonPathExprs": "$.data.id",
                    "match_numbers": "1",
                    "defaultValues": "missing",
                }.items():
                    prop(extractor, "JSONPostProcessor." + key, value)
            check, _ = node(details, "ResponseAssertion", "AssertionGui", "HTTP status")
            prop(check, "Assertion.test_field", "Assertion.response_code")
            prop(check, "Assertion.assume_success", True)
            ET.SubElement(check, "intProp", name="Assertion.test_type").text = (
                "8" if s.expected else "1"
            )
            patterns = ET.SubElement(check, "collectionProp", name="Asserion.test_strings")
            prop(patterns, "expected", s.expected or "2[0-9][0-9]")
            if s.route == PREVIEW:
                state, _ = node(
                    details, "JSONPathAssertion", "JSONPathAssertionGui", "Preview ready"
                )
                for key, value in {
                    "JSON_PATH": "$.status",
                    "EXPECTED_VALUE": "READY",
                    "JSONVALIDATION": True,
                    "ISREGEX": False,
                }.items():
                    prop(state, key, value)
    ET.indent(root)
    return ET.tostring(root, encoding="unicode", xml_declaration=True)


def measurements(text):
    rows = list(csv.DictReader(io.StringIO(text)))
    return summarize(rows), rows


def summarize(rows):
    if not rows:
        raise ValueError("No JTL records")
    times = sorted(int(r["elapsed"]) for r in rows)
    end = max(int(r["timeStamp"]) + int(r["elapsed"]) for r in rows)
    start = min(int(r["timeStamp"]) for r in rows)
    errors = sum(r["success"] != "true" for r in rows)
    summary = {
        "count": len(rows),
        "errors": errors,
        "p95Ms": times[math.ceil(0.95 * len(rows)) - 1],
        "meanMs": round(sum(times) / len(rows), 2),
        "errorRate": round(errors / len(rows), 4),
        "throughput": round(len(rows) * 1000 / max(1, end - start), 2),
        "durationMs": end - start,
    }
    return summary


def mapping(samples):
    return [
        {
            "label": f"step-{i}",
            "caseId": s.case,
            "route": s.route,
            "http": s.expected or "2xx",
            "phase": s.phase,
            "thread": s.lane + 1,
            "offsetMs": s.offset,
        }
        for i, s in enumerate(samples)
    ]


def phase_results(samples, rows):
    # Concurrent JMeter lanes may write JTL rows in a different order.
    recorded = {r["label"]: r for r in rows}
    if len(recorded) != len(rows) or set(recorded) != {
        f"step-{i}" for i in range(len(samples))
    }:
        raise ValueError("Missing, duplicate or unexpected sampler")
    groups = {}
    for i, s in enumerate(samples):
        groups.setdefault(s.phase, []).append(recorded[f"step-{i}"])
    return [{"phase": phase, **summarize(group)} for phase, group in groups.items()]


def verdicts(steps, samples, rows, observed):
    by_index = {int(r["label"].removeprefix("step-")): r for r in rows}
    results = []
    for step in steps:
        case = step["caseId"]
        indices = [i for i, s in enumerate(samples) if s.case == case]
        records = [by_index[i] for i in indices if i in by_index]
        check = step.get("assertion") or {}
        timing = observed.get(case, {})
        actual = {"labels": [r["label"] for r in records], "samples": len(records), **timing}
        if any(samples[i].business for i in indices):
            actual["httpStatus"] = [r["responseCode"] for r in records]
        if not records or len(records) != len(indices):
            verdict, reason = "INSUFFICIENT", "采样不完整"
        elif any(r["success"] != "true" for r in records):
            verdict, reason = "FAIL", "HTTP 或预览状态断言失败"
        elif check.get("metric") == "visibleDelayMs":
            actual["limitMs"] = check["value"]
            if timing.get("browser") == "timeout":
                verdict, reason = "FAIL", "页面在规定时限内未显示预览"
            elif "visibleDelayMs" not in timing:
                verdict, reason = "INSUFFICIENT", "缺少浏览器可见时间证据"
            else:
                verdict = "PASS" if timing["visibleDelayMs"] <= check["value"] else "FAIL"
                reason = "页面可见耗时与需求时限比较"
        elif check.get("metric") == "http.status":
            verdict, reason = "PASS", "响应状态符合需求"
        else:
            verdict, reason = "INSUFFICIENT", "接口采样完成，业务文本仍需人工核对"
        results.append({"caseId": case, "verdict": verdict, "reason": reason, "actual": actual})
    return results
