"""Resolve approved business requests in the gateway, keeping payloads out of JMX/JTL."""

import json
import re
from dataclasses import dataclass

import httpx

PARAM = re.compile(r"(?:[{]([A-Za-z_]\w*)[}]|:([A-Za-z_]\w*))", re.ASCII)
LITERAL = re.compile(r"[A-Za-z0-9_~-][A-Za-z0-9_.~-]*")


def gateway_path(route):
    method, path = route.split(" ", 1)
    if method not in {"GET", "POST", "PUT", "PATCH", "DELETE"} or len(route) > 160:
        raise ValueError("Invalid operation")
    if not path.startswith("/") or "//" in path:
        raise ValueError("Invalid path")
    for part in path.strip("/").split("/"):
        if not LITERAL.fullmatch(part) and not PARAM.fullmatch(part):
            raise ValueError("Invalid path segment")
    return "/business" + PARAM.sub("_param", path)


@dataclass(frozen=True)
class Request:
    method: str
    path: str
    body: bytes


REFERENCE = re.compile(r"[$][{]response[.](\w+)[}]")


def response_keys(value):
    if isinstance(value, dict):
        value = list(value.values())
    if isinstance(value, list):
        return {key for child in value for key in response_keys(child)}
    match = REFERENCE.fullmatch(value) if isinstance(value, str) else None
    return {match[1]} if match else set()


def prepare(step, variables, outputs):
    method = step["method"]
    path = step["path"]
    gateway_path(method + " " + path)

    def resolve(value):
        if isinstance(value, list):
            return [resolve(v) for v in value]
        if isinstance(value, dict):
            return {k: resolve(v) for k, v in value.items()}
        if isinstance(value, str):
            ref = REFERENCE.fullmatch(value)
            if ref:
                binding = step["bindings"][ref[1]]
                return outputs[(binding["stepNo"], binding["responsePath"])]
            if re.fullmatch(r"[$][{]\w+[}]", value):
                return variables[value[2:-1]]
        return value

    args = resolve(step.get("inputs", {}))
    if any(type(value) not in (str, int, bool) for value in args.values()):
        raise ValueError("Invalid request input")
    used = set()

    def parameter(match):
        key = match[1] or match[2]
        binding = step.get("bindings", {}).get(key)
        if binding:
            value = outputs[(binding["stepNo"], binding["responsePath"])]
        else:
            value = args.get(key, variables.get(key))
        used.add(key)
        if type(value) not in (str, int) or not LITERAL.fullmatch(str(value)):
            raise ValueError("Missing or unsafe path parameter")
        return str(value)

    path = PARAM.sub(parameter, path)
    query = {key: value for key, value in args.items() if key not in used}
    payload = step.get("jsonBody")
    body = b""
    if method in ("GET", "DELETE"):
        if payload is not None:
            raise ValueError("Unexpected body")
    else:
        if payload is None:
            payload, query = query, {}
        else:
            payload = resolve(payload)
        body = json.dumps(payload, ensure_ascii=False, allow_nan=False).encode()
    if query:
        path += "?" + str(httpx.QueryParams(query))
    if len(path.encode()) + len(body) > 65536:
        raise ValueError("Request exceeds stage budget")
    return Request(method, path, body)


def send(base, headers, request, required):
    if not base:
        raise ValueError("Missing project environment")
    headers = httpx.Headers(headers)
    if request.body and "Content-Type" not in headers:
        headers["Content-Type"] = "application/json"
    with httpx.stream(
        request.method,
        base + request.path,
        headers=headers,
        content=request.body,
        timeout=3,
        trust_env=False,
        follow_redirects=False,
    ) as response:
        data = bytearray()
        for chunk in response.iter_bytes(chunk_size=8192):
            if len(data) + len(chunk) > 65536:
                raise ValueError("Response too large")
            data.extend(chunk)
        extracted = {}
        if response.is_success and required:
            obj = json.loads(data)
            for path in required:
                if not re.fullmatch(r"[$](?:[.]\w+)+", path):
                    raise ValueError("Invalid extraction path")
                value = obj
                for field in path.split(".")[1:]:
                    if not isinstance(value, dict):
                        raise ValueError("Invalid response field")
                    value = value[field]
                if type(value) not in (int, str) or not LITERAL.fullmatch(str(value)):
                    raise ValueError("Invalid response parameter")
                extracted[path] = value
        return response.status_code, extracted
