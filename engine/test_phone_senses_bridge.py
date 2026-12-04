#!/usr/bin/env python3
"""Offline regression checks for Phone Senses bridge safeguards."""
import importlib.util
import io
import json
import os
import sys
from contextlib import redirect_stdout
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
              test_pairing_rollback_on_config_replace_failure]
    for check in checks:
        check()
        print(f"PASS {check.__name__}")
    print(f"{len(checks)} bridge checks passed")
