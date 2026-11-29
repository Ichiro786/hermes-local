# Hermes Local ordered improvement queue

Status: documentation handoff only. This queue authorizes no implementation, release, or changes to the user’s separate Hermes Agent runtime.

Baseline: `Ichiro786/hermes-local` main at `83ccd6693fd3fde76fde92938fd199efb02a26ea` (review snapshot 2026-11-25). The unsafe local installer-recovery draft and its test file were discarded; no code from that draft is included.

## Order

1. **Installer/update safety (P0).** Design and implement a transaction protocol before any engine update. Preserve ambiguous root/staging/backup trees; serialize installer/reset/start/cleanup; fail closed unless all engine writers are stopped; migrate state non-destructively; journal explicit phases/generation; retain rollback until readiness passes; add deterministic crash/fault-injection tests. Do not revive the discarded draft.
2. **Update the Hermes Local embedded engine (P1, after item 1).** Review upgrade to stable upstream Hermes Agent `v0.23.5` (released Nov 27, 2026), pinning an exact tag/commit and checking build compatibility. The repo’s baseline builder advertises default `HERMES_REF=v0.23.2`; the latest Hermes Local release `v1.1.1` describes engine `engine-v0.23.3-2` / Agent `v0.23.3`. Validate rootfs build, smoke tests, APK packaging, and device upgrade/rollback before changing the bundled version. This is strictly the app’s embedded payload—not the user’s separate Hermes Agent installation.
3. **Exposure, extraction, readiness and release gates.** Make SSH and Bridge independent explicit opt-ins, redact credentials before logging/export, harden archive extraction as a filesystem boundary, establish truthful typed readiness and mandatory release smoke gates.
4. **Android 17 LAN compatibility.** Add explicit runtime permission/denial/revocation behavior where needed; verify same-device loopback separately from LAN.
5. **Battery/startup optimization only after instrumentation.** Establish repeatable on-device latency, power, thermal and missed-job baselines before altering alarm policy, prewarm, or defaults.

## Evidence and constraints

- Upstream stable target observed in the 2026-11-29 audit: Hermes Agent `v0.23.5`, released Nov 27, 2026; avoid canary.
- Latest Hermes Local release observed: `v1.1.1`; its release notes describe embedded `engine-v0.23.3-2` / Agent `v0.23.3`. Baseline source build script advertises `HERMES_REF` default `v0.23.2`. Verify source refs and release metadata afresh before implementation.
- Android/Gradle toolchain and device tools were unavailable for this documentation task. Android build, package, runtime, upgrade/rollback and device checks remain required before a code/release claim.
- Preserve experimental branches `empryo-poc` and `research/optimize`; do not force-update or delete them.
- No application source, configuration, issue, release, or engine artifact was changed by this handoff.
