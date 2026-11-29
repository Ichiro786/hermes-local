# Hermes Local battery/background audit — cross-verification

Date: 2026-11-29

## Scope and source baseline

Reviewed the attached `hermes-local-battery-research-2026-11-29.pdf` (15 pages), fetched the exact repository branch named in the report, and checked relevant Android developer documentation. The PDF says it inspected `fix/engine-size-limit-workflow` at `c69dbe7`; fetched branch HEAD is `c69dbe70d0814627ce12c95b6a2b8f9ad98e8db7`, matching that abbreviated hash. This is distinct from `main` at `83ccd6693fd3fde76fde92938fd199efb02a26ea`. No source was modified and no device-level battery/Doze measurements were made.

## High-level verdict

The report is a useful repository-grounded investigation and test plan, but it is not yet a safe implementation spec. Its strongest finding is that the app already has a native governor, a foreground proot service, and an inexact Doze-allowed cron alarm. Its central proposal—replace that with exact alarms and imply reliable on-time task execution—is too confident: Android exact alarms are intended for user-requested, genuinely precise user-facing actions; the FGS-start exemption is explicitly scoped to exact alarms completing an action the user requests. It also misses a concrete code-path issue: the alarm's `ACTION_CRON_WAKE` stops the service when its engine `runJob` is not active, rather than starting the engine. Exactness alone does not fix cold-start/recovery. Independent review from **@graphene** agrees with this assessment and adds that the report's `c69dbe7` snapshot is not representative of current `main`/`v1.1.1`; it omits the release's opt-in official-client auto-wake (separate from cron).

## Confirmed in branch c69dbe7

- `targetSdk=37`, `compileSdk=37`, `minSdk=29`; manifest declares `FOREGROUND_SERVICE_SPECIAL_USE`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, but no `SCHEDULE_EXACT_ALARM`.
- `EngineService` runs the proot process as a `specialUse` foreground service and holds a persistent low-importance notification. It returns `START_STICKY`; the app has a separate `wantRunning` preference and up to three in-process restart retries.
- `PowerGovernor` samples engine CPU every 10 seconds, holds a partial wake lock for startup/activity/cron/LAN/keep-awake, and uses a 10-second renewable timeout. Keep-awake defaults off. LAN mode also obtains a high-performance Wi-Fi lock, so idle power is not near-zero in that mode.
- Cron wake reads the earliest enabled `next_run_at` from `~/.hermes/cron/jobs.json`, schedules `setAndAllowWhileIdle(RTC_WAKEUP, next - 60s, PendingIntent.getForegroundService(...ACTION_CRON_WAKE))`, and holds the lock for five minutes.
- On `ACTION_CRON_WAKE`, `EngineService` calls `goForeground()` before inspecting state, then calls `governor.onCronWake()` only when `runJob?.isActive == true`; otherwise it immediately stops the service. That is not a cold-start path. The alarm is scheduled by the already-running governor, and Android alarms do not survive reboot; `BootReceiver` only starts on explicit `startOnBoot` or package-replaced+`wantRunning`, not to independently re-arm alarms without running the engine.
- `hermes-local-start` waits for an HTTP response from `/api/auth/providers`, then waits for `state.db`, before printing `HERMES_LOCAL_READY`; that marker does not prove the cron scheduler has loaded or dispatched jobs. The app-side health probe uses `/api/health`. Neither is a measured cold-start duration.
- On exact-ref `main` and `v1.1.1`, the Android source also includes opt-in accessibility-based auto-wake triggered when the official Hermes app opens. That is separate from cron and does not repair cron recovery; the cited `c69dbe7` report branch lacks this release feature.
- `specialUse` is not automatically policy-approved or equivalent to “unlimited”; Android docs say the manifest subtype is reviewed in Play Console. Avoid presenting “no daily cap” as assurance of Play/device compliance.

## Key corrections to the PDF

1. **Exact-alarm permission is not a routine reliability toggle.** Android 14+ denies `SCHEDULE_EXACT_ALARM` by default for most new installs targeting API 33+; it needs a clear user-facing rationale, permission check, grant-change handling, and graceful fallback. Exact alarms are for precise user-intentioned notifications/actions, not generic background cron. Do not add the permission unless a concrete user feature truly needs an exact deadline and its store-policy implications are accepted.
2. **The FGS exception is narrower than stated.** Android's exemption describes an exact alarm used to complete an action the user requests. It is not blanket permission to cold-start a persistent `specialUse` server at arbitrary agent-cron times. Verify current platform behavior for this app/use case and handle start denial; do not promise exact alarm = reliable engine restart. Android also distinguishes ordinary process death from Task Manager Stop and Settings Force Stop; test both and ensure background wakes never override an explicit user stop.
3. **Current alarm path does not start a stopped engine.** `ACTION_CRON_WAKE` arriving without an active `runJob` calls `stopSelfClean()`. Fix this state-machine path (and boot/reboot alarm re-arming) before considering alarm precision. Otherwise the report's “cold-start from exact alarm” recommendation is unsupported by the implementation.
4. **Inexact alarm is not simply “may wait hours.”** `setAndAllowWhileIdle` is specifically allowed to fire in Doze, but is inexact/batchable and rate-limited; it must not be sold as punctual. Measure actual lateness on target devices and label job timing guarantees honestly. Android recommends inexact alarms wherever possible.
5. **Wake lock cannot be asserted to save CPU/battery exactly as described without measurement.** In Doze, Android ignores wake locks; exemption from Doze and vendor restrictions is separate from keeping CPU awake. A resident FGS does not guarantee process survival, and “near zero battery”/“RAM only” claims require tests. The governor's CPU threshold may miss I/O-bound or network-waiting work; validate with real cron runs.
6. **ColorOS instructions and kill timing are version-specific observations, not universal facts.** Avoid the report's two-minute kill claim and exact settings path as guarantees. Provide versioned optional troubleshooting steps and measure on the user's build. The app's `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` prompt itself may require a Play-policy justification; direct exemption requests are restricted.
7. **ColorOS 17 and device baseline are not independently verified.** The PDF labels the device as GT 7 Pro / ColorOS 17, but no device log or OS build was supplied. Capture exact Android/ColorOS build and app/engine version during testing.
8. **Proactive-result notification is a real feature proposal, not already present.** Scope it as a separate user-facing feature with notification permission/channel and privacy controls.
9. **JIT P95, “1–2s” warm probe, 1.3% CPU, microsecond socket timings, and <1% battery targets are not measurements for this device.** Treat as hypotheses or replace with repeatable measurements. Do not tune lead time from one or two starts; track distributions and report failed/censored starts.
- Android alarm restrictions also distinguish ordinary process death from user-stop states: Task Manager Stop and system Settings Force Stop have different effects on pending intents and restart eligibility. Test both, and ensure a background wake cannot override the user's explicit Stop choice. These lifecycle cases are absent from the report's alarm analysis.
- Android 17 target-SDK 37 local-network permission is a compatibility risk omitted from the report. The exact branch uses `targetSdk=37`, and its manifest lacks `ACCESS_LOCAL_NETWORK`; Android 17 blocks local-network access by default for target-37 apps unless that runtime permission is declared and granted, subject to documented alternatives. This matters for the optional LAN server; verify actual device OS and test localhost versus LAN separately.
- Some proposed diagnostics require ADB from a computer or a dedicated device test harness; they aren't automatically available from Hermes running inside Android Linux.

## Prioritized improvement path

### P0 — reliability and instrumentation (before changing scheduling policy)
- Add explicit state-machine tests for alarm firing in `Stopped`, `Starting`, `Running`, user-stopped, and reboot states. Decide whether scheduled tasks should start Hermes when the user has turned the engine off; default should honor user intent, with a clear opt-in if background auto-start is desired.
- Re-arm the next alarm from a durable, lightweight component after reboot/update and after cron-file changes, without relying on a continuously running governor to discover jobs. Ensure alarm delivery either safely starts supported work or visibly reports that it could not.
- Avoid starting an FGS for stale/no-op alarm deliveries; validate pending task identity/time and user opt-in before any service start.
- Add structured timestamps and reason codes: alarm scheduled/delivered, service start accepted/rejected, engine process start, gateway ready, dashboard ready, cron actually started/completed/failed, wake-lock acquisition/release, battery/Doze status when available. Redact job content and credentials.
- Establish on-device baselines first: idle/no-LAN versus LAN, screen off, plugged/unplugged, Doze forced by test, ColorOS unrestricted/restricted, process killed, reboot, no-network. Measure battery delta cautiously (multi-night repeat, battery settings/bugreport where available), memory, missed jobs, and p50/p95 start/lateness.

### P1 — user-visible semantics and safe fallbacks
- Show per-job timing semantics: “best effort” for inexact alarms; exact timing only if a legitimate user-facing use case passes policy review and user grants access.
- Surface missed/late job results and reasons in-app; add a user-visible completion notification only after defining permission, opt-in, quiet hours, and sensitive-output handling.
- Make permission denial, OEM process kill, reboot, no network, and engine-not-installed cases degrade cleanly rather than silently claiming the job ran.
- Review whether continuous `specialUse` FGS and direct battery-exemption prompt remain justified under current Android/Google Play policies; document user benefit, stop control, notification, and alternatives.

### P2 — optimize only after evidence
- If logs show startup is the bottleneck, collect robust cold/warm distributions, then consider adaptive lead time; do not hardcode a 3-minute warm-up based on speculation.
- Consider gateway/dashboard/Bridge separation only after proving component dependencies and profiling actual startup. Avoid claims that dashboard can be omitted until tested.
- Retain the current resident-but-idle approach as a hypothesis to test; don't promise “RAM not battery” until measurements support it.

## Sources checked

- Android Developers, “Schedule exact alarms are denied by default”: https://developer.android.com/about/versions/14/changes/schedule-exact-alarms
- Android Developers, “Schedule alarms”: https://developer.android.com/develop/background-work/services/alarms
- Android Developers, “Exemptions from background start restrictions”: https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start
- Android Developers, “Foreground service types” (specialUse review): https://developer.android.com/develop/background-work/services/fgs/service-types
- Android Developers, “Optimize for Doze and App Standby”: https://developer.android.com/training/monitoring-device-state/doze-standby
- Google Play, Device and Network Abuse / Foreground Service policy: https://support.google.com/googleplay/android-developer/answer/9888379
- Android Developers, “Local network permission” (Android 17 / target SDK 37): https://developer.android.com/privacy-and-security/local-network-permission
- Repo source at branch `fix/engine-size-limit-workflow`, HEAD `c69dbe70d0814627ce12c95b6a2b8f9ad98e8db7`; key files: `PowerGovernor.kt`, `EngineService.kt`, `BootReceiver.kt`, `Settings.kt`, `AndroidManifest.xml`, `android/app/build.gradle.kts`, `EngineInstaller.kt`.
