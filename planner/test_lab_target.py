import base64
import secrets
from xml.etree import ElementTree

import pytest

from jmeter_plan import DOWNLOAD, Sample, compile_jmx
from lab_target import ConfigurationError, header_properties, probe, resolve


def config():
    return dict(
        protocol="http",
        address="127.0.0.1",
        port=19091,
        basePath="/${AREA}",
        auth="bearer",
        credential="REALENV_AUTH_SMOKE",
        variables={"AREA": "qa"},
        headers={"X-Env": "run-${AREA}"},
    )


def test_connection_refuses_unlisted_and_missing_credentials(monkeypatch):
    target = config()
    monkeypatch.delenv("REALENV_LAB_TARGETS", raising=False)
    monkeypatch.delenv(target["credential"], raising=False)
    assert "REALENV_LAB_TARGETS" in probe(target)["message"]
    monkeypatch.setenv("REALENV_LAB_TARGETS", "http://127.0.0.1:19091")
    assert not probe(target)["ok"]
    with pytest.raises(ConfigurationError):
        resolve({**target, "credential": "PATH"})
    monkeypatch.setenv(target["credential"], "bad\r\nvalue")
    assert not probe(target)["ok"]


@pytest.mark.parametrize("auth", ["basic", "bearer", "apiKey"])
def test_script_uses_runtime_properties_and_no_credential_value(monkeypatch, auth):
    target = {**config(), "auth": auth}
    secret = "tester:" + secrets.token_hex(15)
    monkeypatch.setenv("REALENV_LAB_TARGETS", "http://127.0.0.1:19091")
    monkeypatch.setenv(target["credential"], secret)
    base, headers = resolve(target)
    assert base == "http://127.0.0.1:19091/qa"
    assert headers["X-Env"] == "run-qa"
    if auth == "apiKey":
        assert headers["X-API-Key"] == secret
    else:
        value = (
            "Basic " + base64.b64encode(secret.encode()).decode()
            if auth == "basic"
            else "Bearer " + secret
        )
        assert headers["Authorization"] == value
    xml = compile_jmx([Sample("a", DOWNLOAD, 403)], target)
    assert secret not in xml and target["credential"] not in xml
    assert {
        node.text
        for node in ElementTree.fromstring(xml).findall(".//stringProp[@name='Header.name']")
    } == set(headers)
    assert len(header_properties(target, headers).splitlines()) == 2
    assert "header0" in xml and "header1" in xml
