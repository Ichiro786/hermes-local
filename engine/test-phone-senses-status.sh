#!/bin/bash
# Run on stdin inside a disposable engine rootfs, before starting Hermes.
set -eu
config=/root/.hermes/config.yaml
backup=$(mktemp -d)
if [ -e "$config" ]; then cp -a "$config" "$backup/config.yaml"; fi
restore() {
  if [ -e "$backup/config.yaml" ]; then mv -f "$backup/config.yaml" "$config"; else rm -f "$config"; fi
  rmdir "$backup"
}
trap restore EXIT
printf '%s\n' 'plugins:' '  enabled:' '    - phone-senses' >"$config"
result=$(/opt/hermes-local/bin/hermes-local-phone-senses status) || {
  printf '%s\n' "$result" >&2
  exit 1
}
/usr/bin/python3 -c 'import json, sys; data = json.load(sys.stdin); assert (data["ok"], data["connection"], data["configured"]) == (True, "not_paired", False), data' <<<"$result"
printf 'HL_PHONE_SENSES_STATUS_OK\n'
