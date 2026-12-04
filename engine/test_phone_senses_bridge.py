#!/usr/bin/env python3
"""Offline regression checks for Phone Senses bridge safeguards."""
import importlib.util
import io
import json
import os
import sys
from contextlib import contextmanager, redirect_stdout
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

sys.dont_write_bytecode = True
SOURCE = Path(__file__).with_name("rootfs") / "hermes_local_phone_senses.py"
spec = importlib.util.spec_from_file_location("phone_senses_bridge", SOURCE)
if spec is None or spec.loader is None:
    raise RuntimeError(f"Could not load bridge module from {SOURCE}")
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


LEGACY_URL = "https://legacy_helper.example"
REPLACEMENT_URL = "https://replacement.example:8766"
OLD_TOKEN = "o" * 32
NEW_TOKEN = "n" * 32


@contextmanager
def legacy_settings():
    with TemporaryDirectory() as d:
        config, env = Path(d) / "config.yaml", Path(d) / ".env"
        config.write_text(
            "plugins:\n  enabled:\n    - phone-senses\n  entries:\n    phone-senses:\n"
            "      allow_tool_override: false\n      settings:\n"
            f"        helper_url: {LEGACY_URL}\n        keep_setting: true\n"
        )
        env.write_text(f"KEEP=value\nPHONE_SENSES_TOKEN={OLD_TOKEN}\n")
        env.chmod(0o640)
        with patch.multiple(bridge, CONFIG=config, ENV=env):
            yield config, env


def invoke(action, url=None):
    output = io.StringIO()
    argv = ["bridge", action] if url is None else ["bridge", action, url]
    with (patch.object(sys, "argv", argv), patch.object(sys, "stdin", io.StringIO(NEW_TOKEN + "\n")),
          redirect_stdout(output)):
        code = bridge.main()
    raw = output.getvalue()
    assert all(s not in raw for s in (LEGACY_URL, OLD_TOKEN, NEW_TOKEN))
    return code, json.loads(raw)


def test_configure_replaces_invalid_saved_origin():
    with (legacy_settings() as (_, env),
          patch.object(bridge.urllib.request, "build_opener") as opener):
        ping = opener.return_value.open
        ping.return_value.__enter__.return_value.read.return_value = b'{"ok":true,"data":{"paired":true}}'
        code, status = invoke("configure", REPLACEMENT_URL)
        assert code == 0, status
        assert (status["configured"], status["helper_url"], status["connection"]) == (True, REPLACEMENT_URL, "verified")
        assert ping.call_count == 1
        assert ping.call_args.args[0].full_url == REPLACEMENT_URL + "/v1/ping"
        _, _, data, _ = bridge.load_config()
        entry = data["plugins"]["entries"]["phone-senses"]
        assert entry == {"allow_tool_override": False, "settings": {"helper_url": REPLACEMENT_URL, "keep_setting": True}}
        assert env.read_text() == f"KEEP=value\nPHONE_SENSES_TOKEN={NEW_TOKEN}\n"
        assert env.stat().st_mode & 0o777 == 0o600
        ping.reset_mock()
        assert invoke("check") == (code, status)
        assert ping.call_count == 1
        assert ping.call_args.args[0].full_url == REPLACEMENT_URL + "/v1/ping"


def test_status_and_check_reject_invalid_saved_origin_without_request():
    with (legacy_settings() as (config, env),
          patch.object(bridge.urllib.request, "build_opener") as opener):
        before = config.read_bytes(), env.read_bytes()
        for action in ("status", "check"):
            code, status = invoke(action)
            assert code == 3
            assert status == {
                "ok": False, "configured": True, "helper_url": bridge.DEFAULT_URL, "connection": "error",
                "detail": "Saved helper URL is invalid. Enter a new URL to re-pair.",
            }
        opener.assert_not_called()
        assert (config.read_bytes(), env.read_bytes()) == before


def test_configure_rejects_invalid_replacement_without_request():
    with (legacy_settings() as (config, env),
          patch.object(bridge.urllib.request, "build_opener") as opener):
        before = config.read_bytes(), env.read_bytes()
        code, status = invoke("configure", "not a helper URL")
        assert code == 2
        assert status["detail"] == bridge.INVALID_HELPER_URL
        assert (status["configured"], status["helper_url"]) == (True, bridge.DEFAULT_URL)
        opener.assert_not_called()
        assert (config.read_bytes(), env.read_bytes()) == before


def test_failed_replacement_verification_preserves_legacy_pairing():
    with (legacy_settings() as (config, env),
          patch.object(bridge.urllib.request, "build_opener") as opener):
        before = config.read_bytes(), env.read_bytes()
        ping = opener.return_value.open
        ping.side_effect = bridge.urllib.error.HTTPError(REPLACEMENT_URL, 401, "Rejected", {}, None)
        code, status = invoke("configure", REPLACEMENT_URL)
        assert code == 5
        assert (status["configured"], status["helper_url"], status["connection"]) == (True, bridge.DEFAULT_URL, "unauthorized")
        assert ping.call_count == 1
        assert ping.call_args.args[0].full_url == REPLACEMENT_URL + "/v1/ping"
        assert (config.read_bytes(), env.read_bytes()) == before


def test_failed_replacement_config_write_restores_legacy_pairing():
    with (legacy_settings() as (config, env),
          patch.object(bridge.urllib.request, "build_opener") as opener):
        before = config.read_bytes(), env.read_bytes()
        ping = opener.return_value.open
        ping.return_value.__enter__.return_value.read.return_value = b'{"ok":true,"data":{"paired":true}}'
        replace = os.replace

        def fail_config_replace(src, dst):
            if Path(dst) == config:
                raise OSError("injected failure")
            return replace(src, dst)

        with patch.object(bridge.os, "replace", side_effect=fail_config_replace):
            code, status = invoke("configure", REPLACEMENT_URL)
        assert code == 8
        assert (status["configured"], status["helper_url"], status["connection"]) == (True, bridge.DEFAULT_URL, "error")
        assert ping.call_count == 1
        assert ping.call_args.args[0].full_url == REPLACEMENT_URL + "/v1/ping"
        assert (config.read_bytes(), env.read_bytes()) == before
        assert env.stat().st_mode & 0o777 == 0o640


def test_forget_removes_only_credential_with_invalid_saved_origin():
    with (legacy_settings() as (config, env),
          patch.object(bridge.urllib.request, "build_opener") as opener):
        before = config.read_bytes()
        env.write_bytes(f"KEEP=value\r\nPHONE_SENSES_TOKEN={OLD_TOKEN}\r\nKEEP_LAST=last".encode())
        code, status = invoke("forget")
        assert code == 0, status
        assert (status["configured"], status["helper_url"], status["connection"]) == (False, bridge.DEFAULT_URL, "not_paired")
        opener.assert_not_called()
        assert config.read_bytes() == before
        assert env.read_bytes() == b"KEEP=value\r\nKEEP_LAST=last"
        assert env.stat().st_mode & 0o777 == 0o640


def test_url_validation():
    for value, expected in (
        ("http://127.0.0.1:8765", "http://127.0.0.1:8765"),
        ("http://localhost:8765", "http://localhost:8765"),
        ("http://[::1]:8765", "http://[::1]:8765"),
        ("  HTTPS://Helper.Example:00443/  ", "https://helper.example:443"),
        ("https://[2001:DB8::1]:8765", "https://[2001:db8::1]:8765"),
        ("https://192.0.2.1", "https://192.0.2.1"),
    ):
        assert bridge.safe_url(value) == expected
    for value in (
        "https:opaque", "https:///", "https://bad_host", "https://helper%2eexample",
        "https://helper.example:", "https://helper.example:0", "https://helper.example:65536",
        "https://helper.example:-1", "https://helper.example:port", "https://@helper.example",
        "https://user:password@helper.example",
        "https://helper.example/path", "https://helper.example//", "https://helper.example?",
        "https://helper.example#", "https://helper.example\\x", "https://hel\tper.example",
        "https://[::1", "https://[::1%lo]", "https://192.0.002.1", "https://192.0.2.999",
        "http://example.test", "http://localhost.example", "http://127.0.0.2", "http://127.1",
        "http://[::2]", "http://[::ffff:127.0.0.1]", "ftp://localhost",
    ):
        try:
            bridge.safe_url(value)
        except ValueError:
            continue
        raise AssertionError(f"unsafe URL accepted: {value}")


def test_configure_invalid_origin_uses_fixed_error():
    config = {"plugins": {"enabled": ["phone-senses"]}}
    for value in ("https://helper.example:sample-port", "https://[::1", "https://helper.example:65536"):
        output = io.StringIO()
        with (patch.object(sys, "argv", ["bridge", "configure", value]),
              patch.object(bridge, "read_token", return_value=""),
              patch.object(bridge, "load_config", return_value=(None, None, config, None)),
              patch.object(bridge, "signed_ping") as ping, redirect_stdout(output)):
            assert bridge.main() == 2
            ping.assert_not_called()
        assert json.loads(output.getvalue()) == {
            "ok": False, "configured": False, "helper_url": bridge.DEFAULT_URL, "connection": "error",
            "detail": "Enter a valid helper base URL without credentials. Use HTTPS for remote helpers.",
        }


def test_enablement_reads_global_plugins_list():
    assert bridge.plugin_enabled({"plugins": {"enabled": ["phone-senses"]}})
    assert not bridge.plugin_enabled({"plugins": {"entries": {"phone-senses": {"enabled": True}}}})


def test_signed_ping_requires_expected_payload():
    class Response:
        def __init__(self, payload): self.payload = payload
        def __enter__(self): return self
        def __exit__(self, *args): pass
        def read(self, size=-1): return json.dumps(self.payload).encode()
    def opener_for(payload):
        return type("Opener", (), {"open": lambda self, *args, **kwargs: Response(payload)})()
    with patch.object(bridge.urllib.request, "build_opener", return_value=opener_for({"ok": True, "data": {"paired": True}})):
        assert bridge.signed_ping("http://127.0.0.1:8765", "x" * 32)[0] == "verified"
    with patch.object(bridge.urllib.request, "build_opener", return_value=opener_for({"ok": True, "data": {}})):
        assert bridge.signed_ping("http://127.0.0.1:8765", "x" * 32)[0] == "error"


def test_forget_preserves_other_entries_and_mode():
    with TemporaryDirectory() as d:
        bridge.ENV = Path(d) / ".env"
        bridge.ENV.write_text("KEEP=value\nPHONE_SENSES_TOKEN=" + "x" * 32 + "\n")
        bridge.ENV.chmod(0o640)
        bridge.forget_token()
        assert bridge.ENV.read_text() == "KEEP=value\n"
        assert bridge.ENV.stat().st_mode & 0o777 == 0o640


def test_pairing_rollback_on_config_replace_failure():
    with TemporaryDirectory() as d:
        root = Path(d)
        bridge.HOME = root
        bridge.ENV = root / ".env"
        bridge.CONFIG = root / "config.yaml"
        bridge.ENV.write_text("KEEP=value\nPHONE_SENSES_TOKEN=" + "o" * 32 + "\n")
        bridge.CONFIG.write_text("plugins:\n  enabled:\n    - phone-senses\n  entries:\n    phone-senses:\n      allow_tool_override: false\n      settings:\n        helper_url: http://127.0.0.1:8765\n")
        before_env, before_config = bridge.ENV.read_bytes(), bridge.CONFIG.read_bytes()
        original_replace = os.replace
        def fail_config_replace(src, dst):
            if Path(dst) == bridge.CONFIG:
                raise OSError("injected failure")
            return original_replace(src, dst)
        with patch.object(bridge.os, "replace", side_effect=fail_config_replace):
            try:
                bridge.persist_pairing("http://127.0.0.1:8766", "n" * 32)
            except OSError:
                pass
            else:
                raise AssertionError("expected injected config replace failure")
        assert bridge.ENV.read_bytes() == before_env
        assert bridge.CONFIG.read_bytes() == before_config


if __name__ == "__main__":
    checks = [test_url_validation, test_configure_invalid_origin_uses_fixed_error, test_enablement_reads_global_plugins_list,
              test_signed_ping_requires_expected_payload,
              test_forget_preserves_other_entries_and_mode,
              test_pairing_rollback_on_config_replace_failure, test_configure_replaces_invalid_saved_origin,
              test_status_and_check_reject_invalid_saved_origin_without_request,
              test_configure_rejects_invalid_replacement_without_request,
              test_failed_replacement_verification_preserves_legacy_pairing,
              test_failed_replacement_config_write_restores_legacy_pairing,
              test_forget_removes_only_credential_with_invalid_saved_origin]
    for check in checks:
        check()
        print(f"PASS {check.__name__}")
    print(f"{len(checks)} bridge checks passed")
