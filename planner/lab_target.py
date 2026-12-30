"""Resolve project HTTP settings only inside the local planner and execution gateway."""

import base64
import json
import os
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, HTTPServer

import httpx


def expand(value, variables):
    return re.sub(r"\$\{(\w+)\}", lambda m: variables[m[1]], value)


def header_names(target):
    names = sorted(target.get("headers", {}))
    if target.get("auth", "none") != "none":
        names.append("X-API-Key" if target["auth"] == "apiKey" else "Authorization")
    return names


class ConfigurationError(ValueError):
    """Messages in this exception contain no header values or credentials."""


def resolve(target):
    variables = target.get("variables", {})
    headers = {
        key: expand(value, variables) for key, value in target.get("headers", {}).items()
    }
    protocol = target.get("protocol", "fixture")
    base = ""
    if protocol != "fixture":
        origin = f"{protocol}://{target['address']}:{target['port']}"
        if origin not in os.getenv("REALENV_LAB_TARGETS", "").split(","):
            raise ConfigurationError("未在 REALENV_LAB_TARGETS 中授权该地址和端口")
        base = origin + expand(target["basePath"], variables)
    if any(not v or v != v.strip() for v in headers.values()):
        raise ConfigurationError("请求头值不能为空或包含首尾空格")
    auth = target.get("auth", "none")
    if auth != "none":
        key = target["credential"]
        if not re.fullmatch(r"REALENV_AUTH_[A-Z0-9_]{1,64}", key):
            raise ConfigurationError("认证引用无效")
        secret = os.getenv(key, "")
        if not secret or secret != secret.strip() or not re.fullmatch(r"[ -~]{1,4096}", secret):
            raise ConfigurationError("服务端认证变量未配置或格式错误")
        if protocol == "http" and target["address"] not in ("127.0.0.1", "localhost"):
            raise ConfigurationError("非本机地址使用认证时需要 HTTPS")
        if auth == "basic":
            if ":" not in secret:
                raise ConfigurationError("Basic 凭据应为用户名和密码，以冒号分隔")
            headers["Authorization"] = "Basic " + base64.b64encode(secret.encode()).decode()
        elif auth == "bearer":
            headers["Authorization"] = "Bearer " + secret
        elif auth == "apiKey":
            headers["X-API-Key"] = secret
        else:
            raise ConfigurationError("不支持该认证方式")
    return base, headers


class Probe(BaseHTTPRequestHandler):
    def do_HEAD(self):
        self.send_response(204)
        self.end_headers()

    def log_message(self, *args):
        pass


def probe(target):
    start = time.monotonic()
    try:
        base, headers = resolve(target)
        with httpx.Client(timeout=3, trust_env=False, follow_redirects=False) as client:
            if base:
                reply = client.head(base, headers=headers)
            else:
                with HTTPServer(("127.0.0.1", 0), Probe) as server:
                    server.timeout = 4
                    thread = threading.Thread(target=server.handle_request, daemon=True)
                    thread.start()
                    reply = client.head(
                        f"http://127.0.0.1:{server.server_port}/", headers=headers
                    )
                    thread.join(4)
        return {
            "ok": reply.is_success,
            "status": reply.status_code,
            "elapsedMs": round((time.monotonic() - start) * 1000),
        }
    except (httpx.HTTPError, OSError):
        return {"ok": False, "message": "连接失败，请检查服务、端口、证书或超时"}
    except (ValueError, KeyError) as e:
        return {
            "ok": False,
            "message": str(e) if isinstance(e, ConfigurationError) else "配置无效",
        }


def forward(base, headers, method, path):
    # Never follow redirects or persist response data from the configured HTTP service.
    with httpx.stream(
        method,
        base + "/" + path,
        headers=headers,
        content=b"fixture-image" if method == "POST" else None,
        timeout=3,
        trust_env=False,
        follow_redirects=False,
    ) as reply:
        data = bytearray()
        for chunk in reply.iter_bytes():
            if len(data) + len(chunk) > 65536:
                raise ValueError("Unexpected response size")
            data.extend(chunk)
        if not reply.is_success or path.endswith("/download"):
            return reply.status_code, {}
        obj = json.loads(data)
        if not isinstance(obj, dict):
            raise ValueError("Invalid response")
        if method == "POST":
            value = obj["data"].get("id") if isinstance(obj.get("data"), dict) else None
            if not isinstance(value, str) or not re.fullmatch(r"[a-zA-Z0-9_-]{1,80}", value):
                raise ValueError("Unexpected file id")
            return reply.status_code, {"data": {"id": value}}
        return reply.status_code, {
            "status": "READY" if obj.get("status") == "READY" else "FAILED"
        }


def header_properties(target, headers):
    # Encode property values literally, including separators and backslashes.
    return "".join(
        f"header{i}=" + "".join(f"\\u{ord(c):04x}" for c in headers[name]) + "\n"
        for i, name in enumerate(header_names(target))
    )
