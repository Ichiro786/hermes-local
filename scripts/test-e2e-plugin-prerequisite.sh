#!/bin/bash
# Offline regression: bash scripts/test-e2e-plugin-prerequisite.sh
set -euo pipefail
cd -- "$(dirname -- "$0")"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
export TEST_WORK="$work" HOME="$work/home" HERMES_HOME="$work/home/.hermes"
mkdir -p "$work/bin" "$HERMES_HOME/installs/fixture/environments/base"
export PATH="$work/bin:$PATH"

cat >"$work/bin/hermes" <<'SH'
#!/bin/bash
case "$*" in
  'plugins install langfuse --enable --yes-deps')
    echo 'install ran' >>"$OUT/trace"
    if [ "$CASE" = install-failure ]; then
      for i in {1..60}; do printf 'resolver diagnostic %s\n' "$i"; done
      printf '%0900d\n' 0
      echo 'fixture: dependency resolution failed' >&2
      exit 42
    fi
    if [ "$CASE" != no-generation ]; then
      mkdir -p "$HERMES_HOME/installs/fixture/environments/plugin"
    fi
    ;;
  'plugins list')
    echo 'list ran' >>"$OUT/trace"
    if [ "$CASE" = disabled ]; then
      echo '│ langfuse │ disabled │'
    else
      echo '│ langfuse │ enabled │'
      for i in {1..45}; do printf 'fixture plugin %s\n' "$i"; done
    fi
    ;;
  *) exit 99 ;;
esac
SH
cat >"$work/bin/hermes-py" <<'SH'
#!/bin/bash
echo 'import ran' >>"$OUT/trace"
[ "$CASE" != import-failure ] || { echo 'fixture: cannot import langfuse' >&2; exit 43; }
SH
chmod +x "$work/bin/hermes" "$work/bin/hermes-py"

# Source only the real guest/check functions and the real install-to-Cleanup flow;
# never start the emulator, app, network stub, or any of the other E2E stages.
awk '/^ci_log\(\)/ { section=1 } section { print } /^all_ok=1$/ { exit }' e2e-emulator.sh >"$work/runner"
awk '/^base_kb=\$\(kb\)/ { section=1 } /^echo "== auto-wake/ { exit } section { print }' e2e-emulator.sh >"$work/flow"

adb() {
  case "$1" in
    shell)
      local cmd=${2#* -e ci_guest \'}
      [[ "$cmd" != "$2" && "$cmd" == *\' ]] || return 99
      cmd=${cmd%\'}
      cmd=${cmd//\/tmp\//"$TEST_WORK/"}
      # Model MainActivity: run the wrapper, log its lines and exit code, but
      # report successful intent dispatch even when the guest process failed.
      local rc=0
      bash -c "$cmd" >"$OUT/guest.raw" 2>&1 || rc=$?
      sed 's/^/I\/HermesLocalCI( 42): guest: /' "$OUT/guest.raw" >"$OUT/logcat"
      if [ "$CASE" = missing-frame ]; then
        sed '/: guest: GUEST_END_/d' "$OUT/logcat" >"$OUT/truncated-logcat"
        mv "$OUT/truncated-logcat" "$OUT/logcat"
      fi
      printf 'I/HermesLocalCI( 42): guest-exit: %s\n' "$rc" >>"$OUT/logcat"
      ;;
    logcat) cat "$OUT/logcat" ;;
    *) return 99 ;;
  esac
}
kb() { echo 1024; }
screen() {
  [ "$*" = 'storage 10' ] && [ "$all_ok" = 1 ] || exit 99
  echo 'reached Cleanup' >>"$OUT/trace"
  exit 0  # Stop at the first real call into the Cleanup UI.
}
fail() { echo "FAIL: $*" >&2; exit 1; }
export PKG=fixture
source "$work/runner"

for CASE in install-failure no-generation disabled import-failure success; do
  export CASE OUT="$work/$CASE"
  mkdir -p "$OUT"
  prov_ok=1
  ( set +e; source "$work/flow"; [ "$all_ok" = 0 ] ) >"$OUT/harness.log" 2>&1 || fail "$CASE: failure did not reach the suite result"
  grep -qx 'install ran' "$OUT/trace" || fail "$CASE: no install attempt"
  if [ "$CASE" = success ]; then
    grep -qx 'reached Cleanup' "$OUT/trace" || fail 'success did not reach Cleanup'
    grep -qx 'list ran' "$OUT/trace" && grep -qx 'import ran' "$OUT/trace" || fail 'success did not verify plugin'
    grep -q '^CHECK ok .*langfuse.*prerequisite' "$OUT/checks.txt" || fail 'missing successful prerequisite check'
  else
    ! grep -qx 'reached Cleanup' "$OUT/trace" || fail "$CASE reached Cleanup"
    grep -q '^CHECK FAIL .*langfuse.*prerequisite' "$OUT/checks.txt" || fail "$CASE: missing failed prerequisite check"
  fi
  case "$CASE" in
    install-failure)
      grep -q 'install.*exit 42' "$OUT/checks.txt" || fail 'install status 42 lost'
      grep -q 'fixture: dependency resolution failed' "$OUT/plugin-install.txt" || fail 'resolver diagnostic lost'
      ! grep -qx 'list ran' "$OUT/trace" || fail 'failed install attempted verification'
      awk 'length > 400 { exit 1 } END { if (NR > 45) exit 1 }' "$OUT/plugin-install.txt" || fail 'diagnostics were not bounded'
      ;;
    disabled)
      grep -q 'enabled.*exit 1' "$OUT/checks.txt" || fail 'disabled plugin not attributed'
      ! grep -qx 'import ran' "$OUT/trace" || fail 'disabled plugin attempted import'
      ;;
    import-failure)
      grep -q 'import.*exit 43' "$OUT/checks.txt" || fail 'import status 43 lost'
      ;;
    no-generation)
      grep -q 'generations.*exit 1' "$OUT/checks.txt" || fail 'missing generation not attributed'
      grep -qx 'LANGFUSE_GENERATIONS 1' "$OUT/plugin-install.txt" || fail 'generation count lost'
      ;;
  esac
  echo "PASS: $CASE"
done

OUT="$work/silent"; mkdir -p "$OUT"
rc=0; result=$(guest 'exit 37' 1) || rc=$?
[ "$rc" = 37 ] && [ -z "$result" ] || fail "silent guest exit: expected 37/no stdout, got $rc/$result"
echo 'PASS: guest parser propagates silent nonzero exit'

CASE=missing-frame; OUT="$work/missing-frame"; mkdir -p "$OUT"
rc=0; result=$(guest 'echo partial; exit 0' 1 2>"$OUT/error") || rc=$?
[ "$rc" = 125 ] && [ "$result" = partial ] || fail 'missing frame did not fail closed with partial output'
grep -q 'no complete output frame' "$OUT/error" || fail 'missing frame diagnostic lost'
echo 'PASS: guest parser rejects missing completion frame despite guest-exit: 0'
