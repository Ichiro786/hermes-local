# Hermes Local engine: independent architecture and optimization audit

**Snapshot:** 2026-11-29 UTC. **Scope:** Android control plane, PRoot/Ubuntu runtime and image build, release artifacts and CI, networking and trust, storage and upgrades, provider and voice adapters, startup, battery, and thermal policy. **Method:** read-only public source and metadata review, exact-ref comparisons, official platform and upstream cross-checks, and local syntax checks. No code changes. Source evidence is linked to commits rather than moving branches.

## Executive summary

Keep the Kotlin host plus PRoot engine for the next release. It preserves a valuable capability: upstream Hermes with its real Linux tools and plugins on a non-rooted phone, with cloud providers for inference where configured.[9][12][25]
The biggest gains are not an engine rewrite or exact alarms. They are preserving user data across interrupted upgrades, making listeners and the external MCP tunnel explicitly opt-in, making engine health represent actual subsystem availability, and declining to publish an image that failed required smoke tests.[1][5][6]

1. **P0 — Protect upgrades.** Main destructively moves user state into staging, deletes the old root before promotion, and deletes staging on later startup.[1]
   A process death or I/O failure in that window can lose state; installation can also proceed even after the stop wait times out.[2]
   Make the old engine/data recoverable until the new pair has passed a health gate.[1][2][4]
2. **P0 — Bound network exposure and artifact trust.** The launcher starts SSH without an explicit loopback bind and launches the optional Bridge whenever the helper is present, regardless of the LAN toggle.[6]
   The Bridge requests a feature path that looks for a public tunnel URL and can print a credential-bearing URL into persistent/exportable diagnostics.[5][11]
   Gate both surfaces separately and redact at source. Audit archive extraction as a filesystem boundary, not merely a lexical path check.[3][6][11]
3. **P1 — Android 17 LAN is a release compatibility risk.** The project targets SDK 37 and does not declare `ACCESS_LOCAL_NETWORK`.[7][8]
   Android 17 applies the permission to receiving LAN TCP connections as well as initiating them, including raw/native sockets.[51]
   Request it only for explicit LAN use, handle denial/revocation, and keep a verified same-device mode.[7][8][51]
4. **P1 — Supervise the gateway separately.** Dashboard liveness currently gates overall “Running,” the guest waits only for dashboard exit, and a cron alarm does not start a cold engine.[5][6]
   A process can look available while sessions, cron, or another required capability are not.[5][6][33]
   Use a single lifecycle owner and typed, generation-scoped readiness signals.[5][6][33]
5. **P1 — Measure startup, storage growth, and power before changing defaults.** Main already has zstd, timestamp `.pyc` preservation, a trimmed image, stopped-only cleanup, and no idle partial lock in normal loopback mode once the startup/activity tail ends.[3][10][12]
   Use measured phase costs to choose optional-component gating, storage scan de-duplication, or package/codec changes. Exact alarms and prewarm are conditional later experiments.[3][10][12]

## 1. Verified baseline and branch relevance

| Item | Revision / observation | Implication |
|---|---|---|
| Current `main` | `83ccd6693fd3fde76fde92938fd199efb02a26ea`; remote HEAD pointed to main; audited using a separate shallow clone | Source baseline for all findings unless noted |
| Latest APK release observed | `v1.1.1` at `6be9b1c728d3ba6a521b1d8c39f93b32d519a14f`; release API lists an arm64 asset named `hermes-local-1.1.0-arm64-v8a.apk`.[29] | Tag name, APK file name, embedded Android version, and bundled engine selection are separate facts; the APK internals and signature were not independently checked |
| Latest engine release observed | `engine-v0.23.3-3` at `83ccd669…`; published arm64 payload **664 MiB compressed / 2,840 MiB installed**, x86_64 **728 / 3,026 MiB** per release metadata.[30] | Release-reported values, not measured on a phone; x86_64 is the CI engine. Main's source default is `engine-v0.23.3-1`; actual APK pipeline accepts an engine tag and digest.[8][18] |
| Source release delta | `v1.1.1` and main Android source trees match; diff under Android/engine/scripts/workflows shows mainly image/build-side Antigravity patches and related smoke coverage.[12][20][29] | Do not infer the installed APK or image from SDK/source defaults; show both actual build identities in diagnostics |
| Battery-report branch | `fix/engine-size-limit-workflow` at `c69dbe70d0814627ce12c95b6a2b8f9ad98e8db7`, inspected against main | Old branch is not a substitute for main; cron cold-start gap is common, but current main has official-client auto-wake and the newer health probe.[5][23] |
| `research/optimize` | `98a0701d128351f6773bde7c50ca31fafb63a201`; separate arm64 runner workflow and six probe phases for setup/compression/boot/use/precompile/update.[26][27] | Reuse its ideas, not its older build as performance truth. A Linux runner using host-built PRoot is not Android/SELinux, ART extraction, phone storage, or idle power. Phase artifacts were not verified |
| Other relevant refs | `empryo-poc` `7d71a7c` is a separate headless pairing experiment; main preserves its canonical `.l2s` lesson. `fix/android-browser-and-provider-runtime` `593fc40` is the older `engine-v0.23.2-2` baseline. `antigravity-gemini-4-picker` `3cf9925` has an experimental picker change, not main's catalog behavior.[9][15][28] | Test these features with main's current contracts; do not import a POC or a hard-coded model catalog wholesale |
| Upstream Agent | Image target `v0.23.3` resolves to `caafe5389ae585ef77387a962aee05b1bcf17029`; upstream latest stable observed was `v0.23.5`, peeled commit `a428f5344f777ccafe389c79d5b09384abef1437`.[30][37][40] | Compared both versions' dashboard and model-assignment sources, plus both versions' selected auth, cron, inventory, and live APIs. The inspected model-assignment file was byte-identical, which is not a promise that private interfaces or the entire release are compatible.[35][39] |

## 2. Architecture and trust boundaries

- **Android host:** Compose/UI and app controller orchestrate downloads, settings, provider operations, and an opt-in official-client foreground detector.[2][23]
  A non-exported `specialUse` foreground service launches and monitors PRoot; boot/package-replaced and notification actions supply other entry points.[5][24]
  Accessibility service listening is separate from cron.[7][10][23]
  Keep it optional and prefer a supported authenticated client wake contract if both apps can adopt one; retain tap-to-start when background launch is denied.[2][5][23]
- **Guest runtime:** Termux-derived native PRoot and loader are shipped in the APK native-library directory.[8][9]
  Guest programs run through PRoot under the Android app UID.[9][44][45]
  It presents a short private rootfs path, fake root, selected fake `/proc` data, a canonical link-to-symlink store, and explicit system mounts.[9]
  The loader is a platform compatibility dependency; fake root and pathname rewriting are not a security boundary for mutually untrusted plugins or workloads.[9][44][45]
  The Android app sandbox is the relevant external boundary.[9][44][45]
- **Guest services:** bash launches Hermes gateway (cron, sessions and optional OpenAI-compatible API), dashboard (browser/mobile), and, if present, SSH and Bridge.[6]
  Gateway and dashboard are Python entry points; Node is relevant to optional tooling such as Bridge, not proof of two Node boots.[6][11][33]
  Preserve gateway ownership of scheduling, records, and built-in credential semantics rather than reimplementing it natively.[33][36][37]
- **State and supply chain:** Signed APK and downloaded rootfs have separate lifecycles.[1][18]
  The image contains Ubuntu/glibc, vendor app/tool binaries, an upstream Hermes install and PM-selected venv, runtime overrides, a prebuilt dashboard, browser/media support, and integration helpers.[12]
  Guest data shares the replaceable image tree today.[1]
  The guest uses cloud model and voice services where configured; local orchestration does not mean offline inference or that audio stays on the phone.[1][12][25]

## 3. Findings with remedies

### A. P0: update is staged but not crash-transactional

**Verified:** `EngineInstaller.extractAndSwap` unpacks into `r.partial`, tests for a launcher file, then `carryUserData` moves allow-listed `.hermes` entries and other `/root` entries into staging.[1]
It deletes `r` before promoting the new tree and writes `installed.json` afterward.[1]
Startup cleanup deletes staging without a transaction record; the migration is skipped entirely if the old `config.yaml` is missing.[1]
`NativeFs.move` can fall back from rename to copy/delete, and deletion errors are suppressed.[4]
`AppController`'s bounded stop wait is not checked before install/reset proceeds.[1][2][4]

**Consequence from control flow:** On interruption after migration begins, neither tree is assured to contain a complete old state.[1][4]
On next launch, cleanup can erase the copy that now owns migrated files.[1][2]
Stop timeout, auto-wake/boot, provider subprocesses, or cleanup are distinct lifecycle participants; an in-memory install flag does not prove writer quiescence. No private data or interrupted install was exercised.[1][2][5]

**Change:** First add an exclusive lifecycle/update operation with `stopAndAwaitQuiescence` and fail closed on timeout; include provider subprocesses and turn/cron drain policy. Persist a phase/generation record and retain an old image plus recoverable data until the new dashboard, gateway, and storage contract pass. Use same-filesystem atomic promotion plus durability barriers where supported, atomic metadata, and deterministic startup reconciliation. Separate durable data/workspace from the replaceable image in a follow-on, preserving short guest paths, image-managed plugins, per-profile state, `.l2s` canonical targets, and SQLite consistency. A boot rollback is not a schema rollback: use a compatible snapshot/restore or a one-way migration warning. Dry-run/surface what is excluded and provide encrypted explicit backup/restore with no secret export by default.[1][4][9]

**Install transport:** The baked digest on standard pipeline builds is a positive control.[1][18]
A custom URL's co-hosted digest is integrity, not independently authenticated provenance; a build without an expected digest accepts a locally picked file based on its computed digest.[1]
The offline path opens the content URI twice: verification applies to one stream, extraction to another.[1]
Stage one private immutable copy, enforce an approved signed image manifest (or explicit developer-only trust), validate ABI/runtime revision, unpacked length/count and required capabilities, and cap decoder and disk budgets. Use validated `Content-Range` plus a strong validator for resume, conservative unknown-length behavior, a length-bounded checksum response, explicit HTTPS redirect enforcement, and guaranteed close. Hashing during a single download can save a full read for fresh downloads if measurement justifies it; retained parts still require validated rehash.[1][3][8]

### B. P0: archive boundary and diagnostics need hardening

**Verified static finding, no exploit testing:** `TarExtractor` rejects lexical `..`, but its `mkdirsNoFollow` returns if `lstat` finds *any* existing entry; subsequent file opens and deferred directory metadata operations do not establish that ancestors are directories inside staging.[3][4]
Link entries are supported, including guest absolute symlinks; `NativeFs` no-follow treatment of the final path component is not a guarantee for ancestors.[3][4]
The extractor also leaves XZ memory limits unlimited, counts regular bytes without enforcing a total, and checks cancellation between entries rather than within the copy loop.[3][4]

**Change:** Disallow non-directory ancestors and enforce rooted, no-follow file operations across the entire path. Validate allowed link semantics and hard-link sources; reject duplicate/type-conflicting entries where possible and apply metadata only to verified directory handles. Preserve legitimate guest symlinks for runtime, not host traversal during extraction; keep bounds on links, files, expanded bytes, depth, decompression memory, and free space. Put archive and rollback tests in a controlled temporary sandbox with synthetic fixtures. No proof-of-concept, payload, or installed-device exploitation was attempted or is needed to justify the defensive fix.[1][3][4]

**Verified diagnostic risks:** Bridge forms/prints its connect URL including a credential when available, child output is recorded by Android, and sharing concatenates persisted logs without an explicit redaction pass.[2][5][11]
The per-line log opens a writer repeatedly and only rotates on a new engine start, so a long run has no fixed on-disk limit there.[5]
Avoid logging connection credentials, login challenge data, sensitive headers/URLs, identities, or arbitrary command output by default. Make connect/copy an explicit protected action; rotate/bound app, guest, and Bridge logs independently and redact before persistence and again on support export.[2][5][11]

### C. P0/P1: separate local, LAN, SSH, and remote access

- **Dashboard:** Main deliberately forces upstream auth even on the loopback bind via a non-loopback `HERMES_DASHBOARD_PUBLIC_URL`; verified upstream `v0.23.3` recognizes this trigger and non-loopback binds.[6][33]
  Preserve that protection and smoke test auth invariants on every upstream bump rather than depending on an incidental env hack. The Java network-security XML allows loopback cleartext for the app's own probe; it does not encrypt the guest server or enforce security for native peers.[21][43]
  LAN Dashboard and optional bearer API currently use plain HTTP by the launcher contract; no claim that they have no auth.[6][34]
  Prefer TLS via an explicit trusted pairing/tunnel/proxy flow and show clear exposure and credential-scope boundaries.[6][21][33]
- **SSH:** The launcher starts `sshd` whenever installed and does not pass a `ListenAddress`; the documented dashboard LAN switch does not gate SSH.[6]
  Exact listen addresses depend on effective guest sshd config and Android OS policy; actual reachability has not been measured.[6][51]
  Default SSH to disabled or explicitly loopback for terminal compatibility; separate remote-terminal opt-in; persist host identity outside the replaceable image; prefer keys and distinct credentials, with a migration for existing terminal clients. Password bootstrap currently updates dashboard and guest OS best-effort, which can leave credentials divergent.[6][22][45]
- **Bridge:** The launcher starts the Bridge helper whenever built in; the helper runs Node, waits for a `trycloudflare.com` URL, and records/logs the connect URL as described above.[6][11]
  This is a source-verified default *attempt*, not verified Internet reachability, tunnel provider behavior, or auth bypass.[6][11]
  Move MCP tunnel to a deliberate opt-in, require authenticated/authorized connection semantics, maintain workspace scope, and surface remote exposure and status. If credential provenance is missing, fail closed instead of suggesting a bare remote link. Test stop/revoke clears stale UI, tokens and tunnel state.[6][11][12]
- **LAN:** Main targets SDK 37 without `ACCESS_LOCAL_NETWORK`.[7][8]
  Android 17's permission enforcement applies to accepting incoming TCP and is implemented below networking libraries; PRoot is not an exemption.[9][51]
  Request narrowly on LAN enable; if denied/revoked, disable LAN endpoints or revert to a known loopback configuration, not a stale ‘enabled’ badge. Verify true same-device loopback between apps, incoming LAN TCP, same-LAN provider endpoints, Wi-Fi/VPN changes, and IPv4/IPv6 behavior separately. Native API hosts should use explicit per-capability binding and key scope. Upstream API does enforce a startup key guard; verify disabled state also against persisted guest configuration rather than assuming absence of an enabling env var always disables it.[7][8][34]
- **Platform boundary:** Android 10 restricts executing binaries from the writable app home for apps targeting API 29+, explaining the shipped native launcher/loader.[9][52]
  Android 17's read-only native dynamic-code requirement concerns the `System.load()` path; it is not evidence that PRoot `exec` or its current loader is necessarily broken.[9][41]
  Validate separately on real API 37 devices, for 4 KB and 16 KB modes, including APK native libs, zstd JNI and guest loader/Python/Chromium/helper ELFs. Verify actual ELF load alignment and APK packaging; mere API-level success on a 4 KB emulator does not cover this.[42]
  The `specialUse` declaration is reviewed for Play distribution and does not itself grant background-start eligibility or survival.[46][47]
Do not advertise Play approval for `specialUse`, downloaded executables, or accessibility-driven wake without a distribution-policy review.[9][41][42]

### D. P1: one owner, typed readiness and controlled restart

**Verified:** Guest script starts the gateway and dashboard, checks any curl-successful HTTP transaction against `/api/auth/providers`, waits for `state.db` but only warns when absent, then waits for dashboard exit.[6]
Native health accepts 200–499 from `/api/health` and can mark Running independently.[5]
The upstream dashboard itself distinguishes dashboard errors from gateway errors and runs an authenticated DB-touching self-test.[33]
Current readiness thus does not prove the expected server identity, a working gateway, an initialized/migrated store, or a cron scheduler.[5][6][33]

**Concurrency and recovery hypotheses from code:** `onStartCommand`, restart/stop coroutines, `runOnce`, health and thermal callbacks can update shared state across main and I/O; there is no consistent generation token or supervisor command queue.[5]
A late probe/exit can affect a newer generation, configuration changes queue broad restart work, and `markRunning()` resets the retry counter even on short-lived readiness.[2][5]
Host `onDestroy()` calls blocking termination, and guest TERM/child wait relies partly on `/proc`, PID reflection, and wall-clock deadlines.[4][5][6]
These are review findings, not observed loss, ANR, or a reproduced race.[2][4][5]

**Change:** Serialize Start/Stop/Restart/Install/Thermal as one state machine with desired state, reason, operation generation, and observed stage. Move bounded process waits off main; make stdout, writes, probe and shutdown belong to the current generation; use monotonic time and per-exit backoff with a stable-run reset. Supervise required subprocesses and report a degraded optional capability rather than bouncing the whole image. Keep a narrow versioned, app-private guest contract: process launched → authenticated dashboard ready → storage+gateway ready → scheduler ready, with independent SSH/API/Bridge readiness. Use authenticated or identity-bearing local probes with strict status/body, plus one launch-time health deadline. Re-evaluate steady-state polling after measurements; avoid duplicate probes and unnecessary guest I/O, without replacing liveness with blind uptime.[4][5][6]

### E. P1/P2: cron, battery, thermal and cleanup

**Cron:** Current `setAndAllowWhileIdle(RTC_WAKEUP, …)` can fire in Doze but is inexact and throttled.[48]
On both branches `ACTION_CRON_WAKE` only calls the governor when `runJob` is active; if Android delivers to a newly instantiated service, the handler stops it rather than launching the engine.[5]
The governor cancels on clean teardown, polls one `jobs.json`, and switches to a lock-only path if the next time is close.[10]
`BootReceiver` honors boot/app-update settings, not an independent durable cron schedule.[24]
Upstream owns due-slot rules, claims, missed-run policy and a default 60-second in-process ticker; reimplementing these in Kotlin risks duplicate/missed runs, especially with multiple profiles, wall-clock changes, pauses, and catch-up semantics.[5][10][24]

**Fix first:** Keep resident loopback mode without a permanent idle lock. Expose only authoritative wake metadata from the gateway (next due time, profile/coalescing policy, generation and explicit user intent), persist/reconcile it natively across ordinary process death, update, reboot, unlock and clock changes, and preserve explicit user stop and thermal suspension. Release bounded monotonic locks after actual work ends. If Android legitimately prevents background start, show delayed/missed state, not success. Exact access, a user-facing timing requirement, and FGS launch eligibility are separate; Android's exemption attaches to using an exact alarm to complete a user-requested action, not any inferred routine or internal prewarm.[46]
A while-idle dispatch's roughly ten-second power exemption does not ensure sustained network availability or job completion.[48][49]
The app declares neither exact-alarm permission; for opt-in precision, check `canScheduleExactAlarms()` before use and degrade gracefully if access is missing. Android 14+ denies `SCHEDULE_EXACT_ALARM` to most relevant fresh installs, and revocation stops the app and cancels future exact alarms. Do not use `USE_EXACT_ALARM` as a shortcut for general agent jobs.[7][55][58]
Task Manager Stop can leave existing scheduled alarms in place, whereas Settings Force Stop cancels pending intents on Android 15+. Keep these distinct and never silently fight an explicit user stop.[56][57]

**Power/thermal:** The governor scans `/proc` and a cron JSON on a 10-second loop while it can run; a CPU threshold refreshes an activity tail and a timeout is renewed while the reason persists.[10]
LAN currently means a partial wake lock plus a high-performance Wi-Fi lock, independently of actual request traffic.[10]
CPU deltas across short-lived processes and network-waiting turns are not reliable activity signals. Moderate heat reduces priority for observed threads once; severe stop is keyed to that activity proxy, and priority reduction is not a thermal guarantee.[10][53]
Split network availability policy from the LAN permission/switch. Drive awake windows from actual turn/stream/cron lifecycle, keep a hard cap, combine thermal status/headroom only where supported, degrade expensive optional jobs at moderate heat, and use a critical safety deadline and explicit cool-down policy. Keep a bounded fallback for versions without the native-to-guest contract.[10][49][53]

**Storage/cleanup:** `Storage.scan` traverses overlapping subtrees for global totals, categories, stale refs and `.l2s` GC; this is credible I/O contention, not a measured cause for every liveness miss.[14]
Separate fast metadata estimates from cancellable/throttled detail scans, consolidate duplicate walks, and retain fail-closed `.l2s` GC. Only perform GC when all guest writers are stopped, not merely when the UI state reads Off. Record logical versus allocated bytes, `.l2s` and persisted environment growth, and show measured reclaimed bytes rather than estimated bytes when deletion can fail. Preserve a short root, canonical paths and Linux symlink semantics in any layout change.[2][4][9]

### F. P1/P2: provider, voice and model compatibility

The Android controller routes Codex, Antigravity, Nous and Claude via guest helpers and structured `HL_*` lines, with a parser and captures.[15][16][20]
`hermes_local_provider.py` calls upstream private model-assignment and auth primitives, and distinguishes Antigravity's account-returned model IDs from generic picker lists.[15][35]
That account-specific catalog is preferable to the experimental static list.[15][28]
The Codex `prune` operation, however, removes every pool entry except the last without checking account identity; its stated justification concerns repeated sign-in for the same account.[15][36]
Do not silently remove distinct accounts, auto-switch provider after logout without clear feedback, or report credentials unavailable solely because a broad exception was swallowed. Preserve per-profile/default/session model semantics.[15][16][28]

**Recommended contract:** Typed, versioned provider API for capabilities, auth-required vs network error vs unavailable, model IDs distinct from display labels, and cancel/expiry outcomes. Wrap private symbols in one small compatibility adapter and prefer supported upstream interfaces, with a contract gate against the pinned and proposed tags. Verify login/cancel/expiry/refresh/revoke, account-specific dedupe, region/account model availability, and 401/429 handling without live credentials in PR CI. The upstream `v0.23.5` snapshot retains the inspected private methods, not a stable external ABI; candidate upgrade also has to keep web, API, cron, and voice contracts.[25][38][39]
Keep the browser for OAuth interactions, validate expected HTTPS destinations and callbacks, and do not log challenge or account material.[15][16][35]

**Voice and browser:** Guest image locally patches upstream voice, TTS encoding and browser paths and has separate live dependencies; its fake Codex/Gemini peer tests are a useful existing gate.[12][25]
Cloud STT, direct/realtime voice, speech synthesis and text chat are separate capabilities with different credentials/network requirements. Label what leaves the phone and which provider receives it. Fail cleanly when offline or missing a required credential; test cancellation, disconnect, audio format, permission, resource limits and wake behavior. The bundled Chromium and its proot-compatible opt-outs should be reviewed as an untrusted-content boundary; preserve meaningful isolation or use a suitably separated supported browser/tool backend rather than treating the PRoot guest as a sandbox.[12][25][44]

### G. P1/P2: reproducible payload and truthful release gates

**Verified:** Engine workflow resolves a tagged Agent commit and the official image publishes hashes and package size metadata.[17][30]
Some inputs remain moving: cloud base/repository package state and upgrades, upstream installer URL by ref, the agy installer, `cloudflared` latest, package dependencies, and host PRoot cloned from a moving branch.[12][17]
The native packaging script checks packages against the fetched package index and generates a post-patch JNI digest; that is not a pinned, independently reviewed release input lock.[13]
A downloaded image SHA is useful but does not record how the binary was built.[30][54]
Publish a machine-readable manifest separating image and runtime IDs/digests; pin or snapshot components and installer contents, verify signed packages/repository metadata, record SBOM, source→build provenance, and vulnerability/license review. Sign immutable image manifests or verify an approved digest carried by the trusted APK; attest artifacts through CI in addition to application-side trust, not instead of it.[12][13][17]

**Verified:** All three main workflows are manually dispatched.[17][18]
Engine chroot/PRoot smokes are `continue-on-error`; smoke outcome is published as metadata and release is not gated on it.[17]
Engine `45691605732` reported success, and the release notes report both smoke modes successful on both ABIs for this release.[30][31]
A public Android run at the v1.1.1 commit (`45268176688`) reports failure; this does not establish which job failed or how the release APK was produced.[29][32]
Android workflow has unit checks plus optional API 36 emulator/upgrade paths; existing tests cover parser fixtures, screens, wake policy, L2S/cleanup, auth and WebSocket chat, and core upgrade checks.[18][19][20]
Neither runner smoke nor a workflow conclusion proves correctness on production API 37 arm64, 16 KB, or Realme firmware.[17][18][19]

**Change:** Establish fast PR validation (shell/Python/workflow lint, Kotlin unit tests and isolated archive/update/lifecycle fixtures). Make native PRoot/core auth/payload smoke mandatory for every supported release ABI, gate release on the actual outcomes, and isolate truly optional external OAuth/feature probes as nonblocking. A release candidate must pair signed APK with the exact signed image/compatibility matrix and run production-like release artifacts without CI hooks. Maintain a nightly or pre-release API 37 arm64 matrix and device smoke. Check signed upgrade from the previous distributed APK, not a branch surrogate, plus engine-only update and rollback. Budget published archive size, per-file/inode count, on-disk high-water mark, and log growth. Declare build inputs and make archival performance evidence available even when measurement jobs fail.[8][17][18]

## 4. Optimization choices and sequencing

| Order | Action | Impact | Effort / regression risk | Release criterion |
|---|---|---|---|---|
| 0 | Prevent interrupted-update loss; require writer quiescence; harden extraction/trust | Critical data integrity | M–L / high migration risk | Every phase fault leaves either the old or new usable state, never a half-migrated home |
| 0 | Stop implicit remote Bridge; make SSH and LAN independently controlled; redact diagnostics | Critical exposure reduction | S–M / possible terminal and remote MCP behavior change | No unrequested remote tunnel/listener; agreed client flows remain available explicitly; support bundle contains no secrets |
| 1 | Android 17 LAN runtime permission and deny/revoke behavior | High compatibility | S–M / reconnect, existing user state | Same-device loopback verified; LAN works after grant and is clearly disabled on denial |
| 1 | Required CI gates, exact APK/image manifest, API 37 and 16 KB smoke | High release confidence | M / build time, infrastructure | Failed required smoke prevents publishing; report artifact and source identities |
| 1 | Single lifecycle coordinator and typed startup/readiness | High correctness + actionable profiling | M / startup and shutdown ordering | Gateway loss no longer reports fully Ready; no stale results or duplicate processes |
| 2 | Deferrable optional services; one-pass storage scan; measured import/cold-start improvements | High potential | M / first-use latency, offline capability | Improve cold first usable action, with no regression in sessions, browser, or voice |
| 2 | Durable native wake metadata and bounded lifecycle-driven power | High for background workloads | M–L / alarm regressions | No duplicate runs, user Stop respected, timing/energy improvement demonstrated |
| 3 | Optional signed packs or modular image, zstd profile experiments; controlled upstream bump | Potentially high | L / tooling, ABI, rollback, no-network UX | Ship only measured, repeatable wins on representative phones and supported offline flows |

**Optimize in this order:** remove unrequested startup work first (SSH, Bridge; defer first-use voice defaults/host-key generation when those features are not enabled, subject to migration compatibility). Then trace guest imports and PRoot overhead, reduce duplicated waits/probes and cache directory metadata. Main already prunes `.git`, build trees, stale generations and duplicate agy copies, precompiles timestamp `.pyc`, packs zstd at `-19 --long=27`, and keeps apt lists because downstream tooling expects them.[12]
Do not double-count existing savings. Compare alternative zstd levels/window and APK-side extractor CPU/RSS, compressed size, storage write throughput, installed inodes and first usable turn. Pinned optional components like browser/agy/Bridge/media are candidates for signed on-demand packs only if user cohorts and compatibility justify the multiple images and offline trade-off.[3][6][12]

**Do not prioritize:** replacing PRoot with native Android Python, an image mount, or a VM without a limited evidence-producing spike. Glibc/native wheels, browser, plugin installs, path/socket behavior, process launch policy, and distribution would all change. Likewise, do not merge gateway/dashboard just to eliminate a process, add a global always-on wake lock, or ship an optimistic performance estimate from Linux CI as a phone result.[9][12][44]

## 5. Verification plan and acceptance criteria

| Test area | Minimum tests and signals |
|---|---|
| Installer and durability | Fault injection before/after every phase; process kill, power-loss recovery approximation and device restart; low storage at download and extraction, invalid range/metadata, changed content URI, cancelled install/reset race, updater while guest/helper active. Assert old/new profile, config, sessions, credentials, workspace, plugin state, SSH identity and selected environment survive or roll back as documented; no orphan staging is deleted if it is the only recoverable state. |
| Archive boundary | Benign synthetic corpus: regular files, legitimate guest links, malformed structure, type conflicts, quota boundaries and large-entry cancellation. Assert no outside-root modifications, clean staging, preserved valid mtimes and reasonable memory/disk bounds. |
| Process/readiness | Reliable start with configured port, wrong listener, slow or failed gateway, SDK start rejection, only-dashboard death, rapid Stop/Start/settings changes, stop timeout, crash-loop, repeated thermal transitions, background/foreground and package update. Check truthful phase labels, one owner/generation, no stale ready or leaked child/lock. |
| Network and auth | Production-equivalent same-device client on 29/34/36/37 where practicable, arm64 4/16 KB, API 37 LAN allow/deny/revoke with second local device, separately enabled SSH/API/Bridge, correct status/auth and transport policy, paired reconnect after update. Confirm no unintended listener or tunnel in default mode, and verify dashboard/auth/API compatibility against exact pinned images. |
| Provider and voice | Offline fake services for Codex/Nous/Anthropic/Antigravity contract and multi-account cases, pinned + candidate upstream tests, UI/browser OAuth cancel/expiry, scoped 429 retry, token refresh and logout. Use synthetic voice audio; track memory/latency and clean teardown. Optional real provider canary outside PR gate with explicit account/data approval. |
| Battery/cron/thermal | Paired, repeated unplugged runs on Realme and an AOSP/Pixel-class device: engine off/idle/active, LAN off/on, no jobs/local-only/network jobs. Natural and forced Doze; reboot/unlock, ordinary process death, app Stop, Task Manager Stop, Settings Force Stop, clock/timezone changes and late schedule arrival. Collect elapsed milestones, wake locks, suspend/CPU and network activity, energy when available, process exit reasons, runtime percentiles and no-duplicate outcomes. Avoid USB charging bias; keep radio/screen/temp conditions comparable.[48][49][50] |
| Performance/release | Compare cold first-install/first-start, cold repeat, warm reconnect, start→dashboard→gateway→cron→first turn, latency under storage analysis, guest/device PSS, compressed/installed bytes and peak update space. Use Perfetto/system tracing and scoped counters with no user content. Establish baseline distributions before choosing numeric thresholds or attributing costs to PRoot, Python, or optional service startup.[27][50] |

## 6. Verification performed and limitations

- Resolved live public refs, fetched named branch heads and release tags in a separate clone, compared the relevant source trees, read current public release and Actions metadata, and compared selected upstream files at pinned `v0.23.3` and candidate `v0.23.5` commits. Platform claims were cross-checked with Android Developers and PRoot primary docs.[29][30][33]
- Ran `git diff --check`, `bash -n` on **13** tracked shell entry points, and Python AST parsing on **18** tracked Python files; these checks passed. The review clone was clean. No Java/Gradle, `adb`, Android hardware, live OAuth, cloud credentials, or private user data were used. Syntax checks are not unit, runtime, package ABI, or battery verification.
- Did not rebuild the rootfs/APK, inspect APK binary alignment or signing, reproduce security issues, collect remote runner phase artifacts, connect to public tunnels, or test actual Android/OEM process/port behavior. Local Android SDK and device tools were unavailable; a proposed separate APK/CI artifact inspection did not execute. Published release metrics and smoke outcomes are reported as such, not independently measured or rerun.[29][30]
- No verified speed, energy, idle drain, or extraction improvement is claimed. Priority ratings are engineering judgments; operational impact depends on device, guest configuration, feature consent, distribution channel and measured usage.

## Sources

[1] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/engine/EngineInstaller.kt — EngineInstaller
[2] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/AppController.kt — Android controller
[3] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/engine/TarExtractor.kt — Archive extraction
[4] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/engine/NativeFs.kt — Filesystem and process primitives
[5] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/engine/EngineService.kt — Engine service
[6] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/engine/rootfs/hermes-local-start — Guest supervisor
[7] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/AndroidManifest.xml — Android manifest
[8] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/build.gradle.kts — Android build configuration
[9] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/engine/ProotCommand.kt — PRoot launcher
[10] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/engine/PowerGovernor.kt — Power governor
[11] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/engine/rootfs/hermes-local-bridge — MCP bridge
[12] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/engine/build-rootfs.sh — Image builder
[13] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/scripts/fetch-proot.sh — Native package fetch
[14] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/engine/Storage.kt — Storage and cleanup
[15] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/engine/rootfs/hermes_local_provider.py — Provider adapter
[16] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/providers/ProviderFlows.kt — Provider UI controller
[17] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/.github/workflows/engine.yml — Engine workflow
[18] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/.github/workflows/android.yml — Android workflow
[19] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/scripts/e2e-emulator.sh — Android emulator E2E
[20] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/engine/smoke-test.sh — Rootfs smoke checks
[21] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/res/xml/network_security_config.xml — Android loopback config
[22] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/engine/rootfs/hermes_local_passwd.py — SSH and dashboard credential bootstrap
[23] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/wake/AutoWake.kt — Official-client auto-wake
[24] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/android/app/src/main/java/dev/syed/hermeslocal/engine/BootReceiver.kt — Boot receiver
[25] https://github.com/Ichiro786/hermes-local/blob/83ccd6693fd3fde76fde92938fd199efb02a26ea/engine/rootfs/hermes_local_live.py — Voice bridge
[26] https://github.com/Ichiro786/hermes-local/blob/98a0701d128351f6773bde7c50ca31fafb63a201/.github/workflows/optimize-probe.yml — Optimization research workflow
[27] https://github.com/Ichiro786/hermes-local/blob/98a0701d128351f6773bde7c50ca31fafb63a201/engine/optim/probe.sh — Optimization probe design
[28] https://github.com/Ichiro786/hermes-local/blob/3cf9925d3fa3b8d1d82036db24a81f3b87f27284/engine/rootfs/hermes_local_provider.py — Experimental model-picker branch
[29] https://github.com/Ichiro786/hermes-local/releases/tag/v1.1.1 — Published v1.1.1
[30] https://github.com/Ichiro786/hermes-local/releases/tag/engine-v0.23.3-3 — Published engine-v0.23.3-3
[31] https://github.com/Ichiro786/hermes-local/actions/runs/45691605732 — Main engine workflow run
[32] https://github.com/Ichiro786/hermes-local/actions/runs/45268176688 — v1.1.1 Android workflow run
[33] https://github.com/NousResearch/hermes-agent/blob/caafe5389ae585ef77387a962aee05b1bcf17029/hermes_cli/web_server.py — Hermes v0.23.3: hermes_cli/web_server.py
[34] https://github.com/NousResearch/hermes-agent/blob/caafe5389ae585ef77387a962aee05b1bcf17029/gateway/platforms/api_server.py — Hermes v0.23.3: gateway/platforms/api_server.py
[35] https://github.com/NousResearch/hermes-agent/blob/caafe5389ae585ef77387a962aee05b1bcf17029/hermes_cli/web_server_config.py — Hermes v0.23.3: hermes_cli/web_server_config.py
[36] https://github.com/NousResearch/hermes-agent/blob/caafe5389ae585ef77387a962aee05b1bcf17029/hermes_cli/auth.py — Hermes v0.23.3: hermes_cli/auth.py
[37] https://github.com/NousResearch/hermes-agent/blob/caafe5389ae585ef77387a962aee05b1bcf17029/cron/scheduler_provider.py — Hermes v0.23.3: cron/scheduler_provider.py
[38] https://github.com/NousResearch/hermes-agent/blob/a428f5344f777ccafe389c79d5b09384abef1437/hermes_cli/web_server.py — Hermes v0.23.5: hermes_cli/web_server.py
[39] https://github.com/NousResearch/hermes-agent/blob/a428f5344f777ccafe389c79d5b09384abef1437/hermes_cli/web_server_config.py — Hermes v0.23.5: hermes_cli/web_server_config.py
[40] https://github.com/NousResearch/hermes-agent/releases/tag/v0.23.5 — Latest stable upstream release
[41] https://developer.android.com/about/versions/17/behavior-changes-17 — Android 17 target behavior
[42] https://developer.android.com/guide/practices/page-sizes — Android 16 KB page support
[43] https://developer.android.com/privacy-and-security/security-config — Android network security config
[44] https://proot-me.github.io — PRoot design
[45] https://developer.android.com/privacy-and-security/security-tips — Android application sandbox
[46] https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start — FGS start restrictions
[47] https://developer.android.com/develop/background-work/services/fgs/service-types — FGS service types
[48] https://developer.android.com/reference/android/app/AlarmManager — AlarmManager semantics
[49] https://developer.android.com/training/monitoring-device-state/doze-standby — Doze and App Standby
[50] https://developer.android.com/topic/performance/power/setup-battery-historian — Android power diagnostics
[51] https://developer.android.com/privacy-and-security/local-network-permission — Android LAN permission
[52] https://developer.android.com/about/versions/10/behavior-changes-10 — Android 10 executable restrictions
[53] https://developer.android.com/games/optimize/adpf/thermal — Android thermal framework
[54] https://docs.github.com/en/actions/how-tos/secure-your-work/use-artifact-attestations/use-artifact-attestations — Build provenance guidance
[55] https://developer.android.com/develop/background-work/services/alarms — Exact-alarm special access
[56] https://developer.android.com/about/versions/15/behavior-changes-all — Android 15 stopped-state behavior
[57] https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping — Android foreground service Task Manager Stop
[58] https://developer.android.com/about/versions/14/changes/schedule-exact-alarms — Android fresh-install exact permissions
