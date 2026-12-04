#!/usr/bin/env python3
"""Phone Senses pairing bridge for Hermes Local."""
from __future__ import annotations

import hashlib
import hmac
import ipaddress
import json
import os
import re
import secrets
import socket
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

HOME = Path(os.environ.get("HERMES_HOME", "/root/.hermes"))
CONFIG = HOME / "config.yaml"
ENV = HOME / ".env"
DEFAULT_URL = "http://127.0.0.1:8765"
TOKEN_NAME = "PHONE_SENSES_TOKEN"
MAX_TOKEN_LENGTH = 512
MAX_RESPONSE = 8192
TIMEOUT = 5
INVALID_HELPER_URL = "Enter a valid helper base URL without credentials. Use HTTPS for remote helpers."

# Keep this origin grammar in sync with PhoneSensesStatus on Android. Parse before
# passing the origin to a URL library, which may silently strip invalid characters.
ORIGIN = re.compile(r"([A-Za-z]+)://(\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9.-]+)(?::([0-9]+))?/?")
DNS_LABEL = re.compile(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")


def emit(connection: str, *, configured: bool, helper_url: str = DEFAULT_URL, detail: str = "", exit_code: int = 0) -> int:
    print(json.dumps({"ok": connection in {"verified", "not_paired", "unknown"}, "configured": configured,
                      "helper_url": helper_url, "connection": connection, "detail": detail[:240]}, separators=(",", ":")))
    return exit_code


def safe_url(raw: str) -> str:
    match = ORIGIN.fullmatch(raw.strip(" \t\r\n"))
    if match is None:
        raise ValueError(INVALID_HELPER_URL)
    scheme, host, port = match.groups()
    scheme, host = scheme.lower(), host.lower()
    if scheme not in ("http", "https") or (scheme == "http" and host not in ("127.0.0.1", "localhost", "[::1]")):
        raise ValueError(INVALID_HELPER_URL)
    if host.startswith("["):
        try:
            ipaddress.IPv6Address(host[1:-1])
        except ValueError:
            raise ValueError(INVALID_HELPER_URL) from None
    else:
        name = host.removesuffix(".")
        labels = name.split(".")
        if len(name) > 253 or not all(DNS_LABEL.fullmatch(label) for label in labels):
            raise ValueError(INVALID_HELPER_URL)
        if len(labels) > 1 and not labels[-1][0].isalpha():
            try:
                ipaddress.IPv4Address(host)
            except ValueError:
                raise ValueError(INVALID_HELPER_URL) from None
    if port is None:
        return f"{scheme}://{host}"
    port = port.lstrip("0")
    if not port or len(port) > 5 or int(port) > 65535:
        raise ValueError(INVALID_HELPER_URL)
    return f"{scheme}://{host}:{port}"


def yaml_class():
    try:
        # hermes-py -I ignores the working directory and skips the CLI bootstrap.
        project_root = Path("/opt/hermes/hermes-agent")
        sys.path.insert(0, str(project_root))
        from pm.environments import activate_dependencies

        activate_dependencies(project_root)
        from hermes_yaml import YAML

        return YAML
    except (ImportError, OSError, RuntimeError) as exc:
        raise RuntimeError("Hermes YAML support is unavailable in this engine.") from exc


def load_config():
    YAML = yaml_class()
    doc = YAML()
    try:
        raw = CONFIG.read_bytes()
        data = doc.load(raw.decode("utf-8")) or {}
    except Exception as exc:
        raise RuntimeError("Hermes config could not be read safely.") from exc
    return YAML, doc, data, raw


def plugin_enabled(data) -> bool:
    plugins = data.get("plugins", {}) if isinstance(data, dict) else {}
    enabled = plugins.get("enabled", []) if isinstance(plugins, dict) else []
    if isinstance(enabled, dict):
        return bool(enabled.get("phone-senses", False))
    return "phone-senses" in enabled if isinstance(enabled, (list, tuple, set)) else False


def helper_url_from(data) -> str | None:
    try:
        raw = data["plugins"]["entries"]["phone-senses"]["settings"].get("helper_url", DEFAULT_URL)
        return safe_url(str(raw))
    except (KeyError, TypeError, AttributeError):
        return DEFAULT_URL
    except ValueError:
        return None


def read_token() -> str:
    try:
        for line in ENV.read_text(encoding="utf-8").splitlines():
            name, sep, value = line.partition("=")
            if sep and name == TOKEN_NAME:
                value = value.strip()
                return value if 32 <= len(value) <= MAX_TOKEN_LENGTH else ""
    except OSError:
        pass
    return ""


def atomic_write(path: Path, content: bytes, mode: int) -> None:
    tmp = path.with_name(path.name + ".phone-senses.tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, mode)
    try:
        with os.fdopen(fd, "wb") as fh:
            fh.write(content)
            fh.flush()
            os.fsync(fh.fileno())
        os.chmod(tmp, mode)
        os.replace(tmp, path)
    finally:
        try:
            tmp.unlink()
        except OSError:
            pass


def pairing_config_bytes(url: str) -> tuple[bytes, int]:
    YAML, _, data, _ = load_config()
    try:
        entry = data["plugins"]["entries"]["phone-senses"]
        settings = entry.setdefault("settings", {})
        if not isinstance(settings, dict):
            raise TypeError("invalid settings")
        settings["helper_url"] = url
        mode = CONFIG.stat().st_mode & 0o777
    except (KeyError, TypeError, OSError) as exc:
        raise RuntimeError("Phone Senses settings are missing or invalid.") from exc
    from io import StringIO
    stream = StringIO()
    YAML().dump(data, stream)
    return stream.getvalue().encode("utf-8"), mode


def token_env_bytes(original: bytes | None, token: str) -> bytes:
    try:
        lines = [] if original is None else [line for line in original.decode("utf-8").splitlines() if not line.startswith(TOKEN_NAME + "=")]
    except UnicodeError as exc:
        raise RuntimeError("Hermes secret file is not valid UTF-8; no data was changed.") from exc
    lines.append(f"{TOKEN_NAME}={token}")
    return ("\n".join(lines) + "\n").encode("utf-8")


def persist_pairing(url: str, token: str) -> None:
    try:
        config_new, config_mode = pairing_config_bytes(url)
        env_old = ENV.read_bytes() if ENV.exists() else None
        env_mode = ENV.stat().st_mode & 0o777 if ENV.exists() else 0o600
        env_new = token_env_bytes(env_old, token)
    except (OSError, RuntimeError) as exc:
        raise RuntimeError("Could not safely prepare pairing settings.") from exc
    env_written = False
    try:
        atomic_write(ENV, env_new, 0o600)
        env_written = True
        atomic_write(CONFIG, config_new, config_mode)
    except Exception:
        if env_written:
            if env_old is None:
                ENV.unlink(missing_ok=True)
            else:
                atomic_write(ENV, env_old, env_mode)
        raise


def forget_token() -> None:
    try:
        old = ENV.read_bytes()
    except OSError:
        return
    try:
        lines = [line for line in old.decode("utf-8").splitlines(keepends=True) if not line.startswith(TOKEN_NAME + "=")]
    except UnicodeError as exc:
        raise RuntimeError("Hermes secret file is not valid UTF-8; no data was changed.") from exc
    remaining = "".join(lines).encode("utf-8")
    if remaining == old:
        return
    if not remaining:
        ENV.unlink(missing_ok=True)
    else:
        mode = ENV.stat().st_mode & 0o777
        atomic_write(ENV, remaining, mode)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def signed_ping(url: str, token: str) -> tuple[str, str]:
    path = "/v1/ping"
    timestamp = str(int(time.time()))
    nonce = secrets.token_hex(16)
    digest = hashlib.sha256(b"").hexdigest()
    canonical = "\n".join(("GET", path, timestamp, nonce, digest)).encode()
    signature = hmac.new(token.encode(), canonical, hashlib.sha256).hexdigest()
    request = urllib.request.Request(url + path, headers={
        "X-PS-Timestamp": timestamp, "X-PS-Nonce": nonce, "X-PS-Signature": signature,
        "User-Agent": "Hermes-Local/Phone-Senses-setup",
    }, method="GET")
    try:
        with urllib.request.build_opener(NoRedirect()).open(request, timeout=TIMEOUT) as response:
            raw = response.read(MAX_RESPONSE + 1)
        if len(raw) > MAX_RESPONSE:
            return "error", "Helper response was too large."
        payload = json.loads(raw.decode("utf-8"))
        data = payload.get("data") if isinstance(payload, dict) else None
        if not isinstance(data, dict) or payload.get("ok") is not True or data.get("paired") is not True:
            return "error", "Helper returned an unexpected status."
        return "verified", "Signed pairing verified."
    except urllib.error.HTTPError as exc:
        if exc.code in (301, 302, 303, 307, 308):
            return "error", "Helper redirected the signed request; redirects are blocked."
        if exc.code == 401:
            return "unauthorized", "Pairing code was rejected. Check it in Termux."
        return "error", f"Helper returned HTTP {exc.code}."
    except (urllib.error.URLError, socket.timeout, TimeoutError, ConnectionError, OSError):
        return "unreachable", "Helper did not respond. Check Termux and the helper URL."
    except (ValueError, UnicodeError):
        return "error", "Helper returned an invalid response."


def main() -> int:
    if len(sys.argv) < 2 or sys.argv[1] not in {"status", "check", "configure", "forget"}:
        return emit("error", configured=False, detail="Invalid setup command.", exit_code=2)
    action = sys.argv[1]
    token_before = read_token()
    try:
        _, _, config, _ = load_config()
    except RuntimeError as exc:
        return emit("error", configured=bool(token_before), detail=str(exc), exit_code=3)
    if not plugin_enabled(config):
        return emit("error", configured=bool(token_before), detail="Enable Phone Senses in Hermes first.", exit_code=3)
    saved_url = helper_url_from(config)
    if action in {"status", "check"}:
        if saved_url is None:
            return emit("error", configured=bool(token_before),
                        detail="Saved helper URL is invalid. Enter a new URL to re-pair.", exit_code=3)
        if action == "status":
            return emit("unknown" if token_before else "not_paired", configured=bool(token_before), helper_url=saved_url,
                        detail="Run Check connection to verify the saved pairing." if token_before else "No pairing code is saved.")
        if not token_before:
            return emit("not_paired", configured=False, helper_url=saved_url, detail="Save a pairing code first.", exit_code=6)
        state, detail = signed_ping(saved_url, token_before)
        return emit(state, configured=True, helper_url=saved_url, detail=detail, exit_code=0 if state == "verified" else 7)
    # For recovery actions this is only a safe display value, never a request destination.
    helper_url = saved_url or DEFAULT_URL
    if action == "forget":
        try:
            forget_token()
        except (OSError, RuntimeError):
            return emit("error", configured=bool(read_token()), helper_url=helper_url, detail="Could not safely remove the saved pairing code.", exit_code=4)
        return emit("not_paired", configured=False, helper_url=helper_url, detail="Pairing code removed.")
    if len(sys.argv) != 3:
        return emit("error", configured=bool(token_before), helper_url=helper_url, detail="A helper base URL is required.", exit_code=2)
    try:
        url = safe_url(sys.argv[2])
    except ValueError:
        return emit("error", configured=bool(token_before), helper_url=helper_url, detail=INVALID_HELPER_URL, exit_code=2)
    token = sys.stdin.readline(MAX_TOKEN_LENGTH + 2).strip()
    if not token or len(token) > MAX_TOKEN_LENGTH or any(ord(c) < 33 or ord(c) > 126 for c in token):
        return emit("error", configured=bool(token_before), helper_url=helper_url, detail="Pairing code is malformed; previous settings were kept.", exit_code=2)
    state, detail = signed_ping(url, token)
    if state != "verified":
        return emit(state, configured=bool(token_before), helper_url=helper_url, detail=detail, exit_code=5)
    try:
        persist_pairing(url, token)
    except Exception:
        return emit("error", configured=bool(token_before), helper_url=helper_url, detail="Verified, but saving failed; previous pairing was restored.", exit_code=8)
    return emit("verified", configured=True, helper_url=url, detail=detail)


if __name__ == "__main__":
    raise SystemExit(main())
