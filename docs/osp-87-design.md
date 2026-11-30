# OSP-87 Design Note: Standby Foreground Service, SOS State Machine, Wake Lock and Self-Check

Jira: OSP-87 (Sprint 5 card #4, FR-V-05, FR-V-08, AC-01, AC-03, epic E1, label TEST-2, 2 SP, assignee Eren).
Branch `OSP-87` from main 727a821 (= OSP-84 #1 + OSP-85 #2 + OSP-92 #7 + OSP-86 #3).

**Status.** The design is decided: the user decided D1–D22 on 2026-11-30 and 2026-12-01 (§11).
- D9a (the Fake must handle `Heartbeat`) was decided on 2026-12-01: one line in the Fake, nothing else (§11).
- **Strict user rule for teammate files:** only the exact changes in §6.2 are allowed; nothing else in Kerem's or
  Cansu's code changes.
- No code has been written.

**Source tags used below**
- **[J87]**: the OSP-87 Jira description. It is the source of truth and has no comments (checked 2026-11-30).
- **[J84] [J88] [J90] [J92]**: the OSP-84 (#1), OSP-88 (#9), OSP-90 (#5) and OSP-92 (#7) Jira descriptions.
- **[P:n]**: `documents/CONNECT_Sprint5_Plan.pdf`, read as the pdftotext dump `sprint5.txt`; n is its line
  number. The #4 card is at P:238–264.
- **[86D §x] / [86R §x]**: `docs/osp-86-design.md` and `docs/osp-86-report.md`.
- **Code**: a path relative to `app/src/main/java/com/connect/mobile/` unless another root is given.
- **[verify]**: an Android behaviour that is not settled from memory. It is checked on the S24+ (§7.3), and the
  answer goes into `docs/osp-87-report.md`.

---

## 1. Scope

### 1.1 What OSP-87 delivers
1. **The real `SosController`.**
   - `StandbySosController` replaces `FakeSosController` in `AppContainer`. It lives for the whole process and
     is the single owner of the SosState machine and of seqNum progression (D1).
   - Sources: [J87] "owns the shared SosController state machine (K4) and single-authority seqNum progression
     (K2)"; [P:248].
2. **The Standby foreground service.**
   - The user starts it before a disaster; it shows a persistent notification.
   - It replaces the placeholder `sos/service/VictimSosService.kt`.
   - It checks the #3 Bluetooth-permission precondition with
     `StandbyReadiness.check(GatePurpose.SERVICE_START)`, both before `startForegroundService` and again before
     `startForeground`.
   - Sources: [J87] AC 1; [P:248–249]; [86D §3.3].
3. **A background countdown.**
   - The default is 45 s. A persisted setting allows 30–60 s and has no UI (D17).
   - It runs in the process that the service keeps alive, never in UI code.
   - It holds a time-bounded `PARTIAL_WAKE_LOCK` for the remaining time + 15 s (D18) and measures time with
     `SystemClock.elapsedRealtime()`.
   - Sources: [J87]; [P:244–251]; [J92] "timer runs in background service, never only in ViewModel".
4. **Idempotent triggers.** A `Trigger` during COUNTDOWN or SOS_ACTIVE is ignored and only logged to debug
   logcat (D19). It never resets the timer and never starts a second countdown. Sources: [J87]; [P:254–255].
5. **Persistence and START_STICKY recovery.**
   - A plain Preferences DataStore (D4) keeps the active state, sessionId, last seqNum, countdown deadline and
     SOS start timestamp. It also keeps the extra fields of §3.7.
   - After process death the app resumes with the same sessionId and a monotonic seqNum (§4.4, D5–D7).
   - Sources: [J87]; [P:251–253].
6. **A periodic WorkManager self-check.**
   - The minimum interval is 15 min, and it is best-effort under Doze.
   - It alerts the user if the service stops, a `USER_START` blocker appears, or the battery exemption is
     revoked. It also makes one restart attempt (D13).
   - Sources: [J87]; [P:255–256, 262], which do not mention the battery exemption (§10 C8).
7. **The countdown-expiry hand-off to the BLE broadcast (#9 / OSP-88).**
   - On expiry the controller enters `SosActive` and calls `SosBroadcaster.start()` in the same actor turn.
   - OSP-87 ships the interface and a logging stand-in; OSP-88 implements the real advertiser (D12).
8. **Unit tests** for every transition, idempotent triggers, persistence recovery and the self-check logic,
   plus a locked-screen test on a physical phone. Sources: [J87] AC 4; [P:263–264].

### 1.2 What OSP-87 does NOT deliver (boundaries)
| Not in OSP-87 | Owner | Grounding |
|---|---|---|
| The BLE `AdvertisingSet` and the 18-byte payload at broadcast time; adaptive interval; **the 5-min heartbeat timer**; Bluetooth-off auto-resume; the FR-V-13 broadcast log file | #9 / OSP-88 (Eren) | [J88]: "update payload … every 5 minutes (heartbeat) via #4 SosController seqNum increment" and "Handle Bluetooth-off … setting advertisingError on SosState and auto-resuming"; [P:273–279]. OSP-87 only handles the `Heartbeat` event that the timer sends (D9) |
| Shake detector and whitelisted earthquake-notification listener; deciding *when* to fire `Trigger` | #5 / OSP-90 (Ömer Faruk) | [J90]: "On valid trigger, dispatch SosEvent.Trigger(SHAKE \| NOTIF) to #4 SosController"; [P:322–331]. #5 watches `sosController.state` itself; OSP-87 adds no hook (D22) |
| "Are you OK?" / "I need help" screens, manual SOS button, hold-to-stop, the full-screen versus high-priority-notification fallback | #7 / OSP-92 (Cansu), merged | [J92]; [P:372–376]. OSP-87 only calls the existing `SosAlertNotifier` (D16) |
| Readiness checklist, `StandbyGate` rules, permission requests, battery-exemption request | #3 / OSP-86, merged | [86D §3.3]. OSP-87 adds no gate rule; the self-check reuses the evaluator |
| Profile, consent and headcount editing (sender of `ProfileChanged`) | #6 / OSP-91 (Cansu) | `sos/SosEvent.kt` KDoc "Sender: #6" |
| Restart after a phone reboot | Not in OSP-87 (D6) | Neither [J87] nor [P:238–264] mentions boot. The record format allows it later |
| The 4-hour Doze endurance test (AC-03 in full) | Spring, S7–S8 / E11 | [P:74–75]. Sprint 5 verifies AC-03 only partially (§7.3 steps 8 and 12) |
| Manifest and version-catalog edits | #1 / K7 (Kerem) | [P:159]; [J84]. OSP-87 needs **no** manifest or catalog change (§6.3) |
| Vibration during the countdown | Open question to Cansu (#7) | D16: none in OSP-87 |

---

## 2. Current state (main 727a821)

### 2.1 What exists
| File | What it is | Relevance |
|---|---|---|
| `sos/SosController.kt` | `interface SosController { val state: StateFlow<SosState>; fun send(event: SosEvent) }`; `SosDefaults.COUNTDOWN_DEFAULT_MS = 45_000`, `MIN = 30_000`, `MAX = 60_000` | The contract OSP-87 implements. Its KDoc asks #4 to publish the real value after a restore, avoid a transient `Off` where possible, and prove this with a test (TODO(#4)) |
| `sos/SosState.kt` | `Off`; `Standby`; `Countdown(source, deadlineElapsedMs)`; `SosActive(sessionId: Long, seq: Int, startedAtEpochMs: Long, advertisingError: AdvertisingError? = null)`; `TriggerSource { SHAKE, NOTIFICATION }`; `AdvertisingError { BLUETOOTH_OFF, PERMISSION_MISSING, NOT_SUPPORTED, DATA_TOO_LARGE, TOO_MANY_ADVERTISERS, INTERNAL_ERROR }` | Kerem's file (K4). Unchanged |
| `sos/SosEvent.kt` | `StartStandby`, `StopStandby`, `Trigger(source)`, `ImOk`, `NeedHelp`, `ManualSos`, `StopSos`, `ProfileChanged`, `CountdownExpired`, `AdvertisingStarted`, `AdvertisingFailed(error)` | Kerem's file. OSP-87 adds `Heartbeat` (D9, §6.2) |
| `sos/FakeSosController.kt` | In-memory reducer; `forceState()`; non-zero `SecureRandom` sessionId; first seq 0; `ProfileChanged` gives seq+1, and once seq ≥ 65535 a new sessionId with seq 0; hidden flag `standbyEnabled`. **`reduce` is an exhaustive `when (event)` with no `else`** | The behavioural reference (§4). `VictimRouteTest` (androidTest) and `FakeSosControllerTest` use it. The exhaustive `when` is the cause of D9a |
| `sos/service/VictimSosService.kt` | Placeholder: `onStartCommand` → `stopSelf(startId)`, `START_NOT_STICKY` | Replaced. The manifest comment assigns it to "#4 and #9 (Eren)" |
| `AndroidManifest.xml` | Service with `exported=false`, `foregroundServiceType="connectedDevice"`; permissions `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`, `USE_FULL_SCREEN_INTENT`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `VIBRATE`, `RECEIVE_BOOT_COMPLETED`, BT ADVERTISE/SCAN/CONNECT; WorkManager auto-init removed | Everything OSP-87 needs is declared |
| `security/ManifestComponentsTest` | Asserts the permissions above; **forbids** `SCHEDULE_EXACT_ALARM`; both FGS are private `connectedDevice` services | No exact-alarm backstop (D18) |
| `readiness/StandbyReadiness.kt`, `StandbyGate.kt` | `check(GatePurpose.SERVICE_START): GateResult`; `SERVICE_START` blocks only on missing BT permissions | Called by the host and the service (§3.6) |
| `readiness/ReadinessEvaluator.kt`, `ReadinessProbe` / `AndroidReadinessProbe` | `USER_START` blockers are BT permissions, BT radio, notifications (including a muted `sos_alerts` channel, OSP-86 D1) and advertiser `UNSUPPORTED`; `BATTERY_OPTIMIZATION` never blocks | Reused by the self-check (D13) |
| `ui/readiness/ReadinessViewModel.kt` | `startStandby()` → gate `USER_START` → `send(StartStandby)`; `stopStandby()` sends `StopStandby` only while in `Standby` | Unchanged: the controller starts the service on `StartStandby` |
| `ui/sos/SosAlertNotifier.kt` (Cansu) | `show()`, `cancel()`; channel `sos_alerts` (IMPORTANCE_HIGH) created lazily in `private fun ensureChannel()`; id 9201, full-screen intent to `SosAlertActivity` | KDoc: "the caller is the #4 standby service"; no caller on main today [86R §6 row 13]. OSP-87 calls it, and removes only `private` (D16) |
| `ui/sos/SosAlertActivity.kt`, `SosViewModel.kt`, `VictimSosRoute.kt` (Cansu) | Observe `controller.state`; `debugTriggerCountdown()` sends `StartStandby` + `Trigger(SHAKE)` without the gate (debug only) | Unchanged; see §9 for the emulator consequence of D8 |
| `ui/AppModeViewModel.kt` | `initialState()` reads `sosState.value` synchronously | Reason for D2 |
| `auth/grant/Clocks.kt` | `MonotonicClock { elapsedRealtimeMillis(); bootCount() }`; boot count is −1 if unreadable | Used to detect a deadline from a previous boot (D5, D6) |
| `ConnectApplication.kt`, `data/LocalDataModule.kt`, `data/victims/retention/*` | WorkManager is initialised on demand. `RetentionWorkerFactory` returns null for unknown workers, so WorkManager falls back to reflection. KDoc: WorkManager is never opened on a victim-only device | The self-check changes this. Only the comments are updated (D14) |
| `system/BootReceiver.kt` (OSP-73) | Grant time only | Not touched (D6) |
| `util/AppLogger.kt` | `AppLogger.android(enabled = BuildConfig.DEBUG)` | The meaning of "logged" (D19) |
| `gradle/libs.versions.toml`, `app/build.gradle.kts` | compileSdk 37, targetSdk 37, minSdk 26. Present: `datastore-preferences` 1.3.0, `work-runtime` 2.12.0, `core-ktx` 1.19.1, coroutines-test. Absent: `lifecycle-service`, `work-testing`, Robolectric | No new dependency is needed |

### 2.2 Requirement map
| # | Requirement ([J87] unless noted) | Exists today | Built in OSP-87 |
|---|---|---|---|
| R1 | OFF ↔ STANDBY → COUNTDOWN → SOS_ACTIVE | Contract and Fake reducer | `SosReducer` plus persistence (§4) |
| R2 | Default 45 s, configurable 30–60 s | `SosDefaults` | Persisted setting, clamped, no UI (D17) |
| R3 | Time-bounded `PARTIAL_WAKE_LOCK` during COUNTDOWN | `WAKE_LOCK` | `CountdownWakeLock`, remaining time + 15 s (D18) |
| R4 | Measure with `elapsedRealtime()` | `MonotonicClock` | Ticker loop (§3.3) |
| R5 | START_STICKY | Placeholder is not sticky | `VictimSosService` |
| R6 | DataStore persistence | DataStore library | `DataStoreSosStateStore` (D3, D4) |
| R7 | Same sessionId; seq never back to 0 on restart | — | Restore (§4.4, D5–D7, D11) |
| R8 | Repeated Trigger ignored, logged only | Fake ignores, no log | `LogIgnored` effect (D19) |
| R9 | Self-check ≥ 15 min; alert on service stop or permission/battery revoke | WorkManager library | Worker, rules, alert (D13–D15) |
| R10 | Clean start/stop on Android 14+/API 37 with FGS type and #3 BT precondition | Manifest, gate | Host and service (§3.6, §5, D8) |
| R11 | AC-01: locked-screen expiry → BLE ≤ 5 s | — | `SosBroadcaster` seam (D12, §7.2) |
| R12 | Unit tests; physical phone with screen locked | — | §7 |
| R13 | [P:258]: no crash on start/stop with a missing permission; persistent notification visible | Gate | D8 |

---

## 3. Architecture

### 3.1 Components
```
sos/standby/                      (pure Kotlin, no android.* imports — StandbyPurityTest)
  SosMachine.kt                   SosMachine(state, standbyEnabled), SosEffect, Transition
  SosReducer.kt                   reduce(machine, event, ctx): Transition   — the whole §4.2 table
  PersistedSos.kt                 persisted record
  SosRestore.kt                   restore rules (§4.4)
  SeqPolicy.kt                    next / onRestore (D7, D11)
  SelfCheckRules.kt               evaluate(SelfCheckInput): SelfCheckVerdict (D13)
  Ports.kt                        StandbyHost, CountdownWakeLock, CountdownAlert, SosBroadcaster, SelfCheckScheduler,
                                  SosStateStore, CountdownSettings
  StandbySosController.kt         SosController impl: single-writer actor, timer, effect interpreter
sos/standby/system/               (thin Android adapters)
  DataStoreSosStateStore.kt       plain Preferences DataStore "connect_sos_state" (D4)
  AndroidStandbyHost.kt           gate + ContextCompat.startForegroundService / stopService; catches start exceptions (D8)
  AndroidCountdownWakeLock.kt     PARTIAL_WAKE_LOCK "connect:sos-countdown"
  NotifierCountdownAlert.kt       adapter over ui/sos/SosAlertNotifier (D16)
  StandbyNotifications.kt         channels standby_service / standby_health, FGS and alert notifications (D15, D21)
  StandbySelfCheckWorker.kt       CoroutineWorker(Context, WorkerParameters), reflection-constructed (D14)
  WorkManagerSelfCheckScheduler.kt unique periodic work, KEEP, 15 min, no input Data
sos/service/VictimSosService.kt   FGS: gate → startForeground(connectedDevice) → notification; START_STICKY
sos/broadcast/LoggingSosBroadcaster.kt  stand-in for #9 (D12); OSP-88 replaces it
res/values{,-tr}/strings_standby.xml   new EN/TR strings (D15)
```

### 3.2 Who owns the state machine (D1)
- **The controller.** One process-wide `StandbySosController` is created in `AppContainer` in place of
  `FakeSosController`.
- **The service's role.** The service hosts the controller:
  - it keeps the process alive as a foreground process and shows the ongoing notification;
  - the controller starts and stops it.
- **The timer.** The countdown timer runs in the controller's coroutine scope inside that process, so it
  never depends on an Activity or ViewModel.
- **Why this layout:**
  - `ManualSos` must work while Standby is off and must start the service ([J92]; [P:373–374]);
  - `AppModeViewModel` and `ReadinessViewModel` read `state.value` synchronously;
  - #5's listener and the self-check worker share the process.
- **How it reads against Jira.** "The Standby Foreground Service … owns the state machine" [J87] is read as
  "owned by the service's process and hosted by the service".

### 3.3 Threading and coroutine model
- **Single writer.**
  - `send(event)` is non-blocking: `Channel.trySend` on an unlimited channel.
  - One actor coroutine on `Dispatchers.Default.limitedParallelism(1)` in a `SupervisorJob` scope processes
    events in order.
  - For each event it runs: `reduce → persist (if the record changed) → publish state → run effects` (D3).
- **The reducer is pure:** `ReduceContext(nowElapsed, nowWall, bootCount, countdownMs, newSessionId)`.
- **Countdown timer.**
  - One `Job`: `while (now < deadline) delay(min(remaining, 1000))`, reading `elapsedRealtime` each pass.
  - When the deadline is reached it enqueues an internal `Expire(deadline)` token. The token is ignored unless
    the state is still that same `Countdown`.
  - Why a ticker: `elapsedRealtime` is documented to include deep sleep. `Handler` timing (`uptimeMillis`) and
    coroutine `delay` (`nanoTime`) are understood not to advance while the CPU is suspended **[verify: §7.3
    step 8 logs both]**. The wake lock prevents suspension; the ticker bounds lateness if it is ignored.
- **Service.** `CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)` only collects `state` for the
  notification. No `LifecycleService` (not in the catalog, K7).
- **I/O.** DataStore I/O runs on `Dispatchers.IO` inside the store; the actor awaits it.
- **Asynchronous publish (accepted with D3 and D20).**
  - `FakeSosController` updates `state.value` inside `send()`. The real controller publishes a few
    milliseconds later, after the write.
  - No current caller depends on the synchronous update: `ReadinessViewModel.stopStandby()` reads the state
    *before* sending, and the UI collects the flow.
  - The contract test waits with `advanceUntilIdle` / `first { }`.

### 3.4 Event paths into the controller
| Sender | Path |
|---|---|
| #3 Start/Stop standby (`ReadinessViewModel`) | `send(StartStandby / StopStandby)`; the `USER_START` gate stays in the ViewModel |
| #7 screens | `send(ImOk / NeedHelp / ManualSos / StopSos)` |
| #5 shake / notification (OSP-90) | `send(Trigger(SHAKE / NOTIFICATION))` in-process. #5 starts its sensor by collecting `sosController.state` (D22) |
| #6 profile (OSP-91) | `send(ProfileChanged)` |
| #9 advertiser (OSP-88) | `send(AdvertisingStarted / AdvertisingFailed(e))`; the 5-min timer sends `send(Heartbeat)` (D9) |
| Controller timer | internal `Expire(deadline)`, which has the same meaning as `CountdownExpired` |
| Service / host / worker | not events: they call `onHostStarted()`, `onHostStartFailed(result)` and `selfCheckInput(probe)` |

No Intents carry SOS events. Delivering events by Intent would need background FGS starts, which Android 12+
restricts (§5.1).

### 3.5 Effects
The reducer returns `effects: List<SosEffect>`, and the actor runs them in order after publishing:
- **`EnsureHost` / `StopHost`:** `StandbyHost.ensureRunning()` / `stop()`.
  - `EnsureHost` is emitted on every entry into a non-Off state, and `StopHost` on every entry into Off.
  - If the host cannot start, `onHostStartFailed` applies D8. That is the only case where a non-Off state can
    exist without a host: SosActive only.
- **`EnsureAlertChannel`:** `CountdownAlert.ensureChannel()`, which calls
  `SosAlertNotifier.ensureChannel()`. Emitted on entry into Standby (D16).
- **`ArmCountdown(deadline)` / `DisarmCountdown`:** start or cancel the ticker;
  `CountdownWakeLock.acquire(remaining + 15 s)` / `release()` (D18).
- **`ShowAlert` / `CancelAlert`:** `CountdownAlert.show()` on entering Countdown and on a Countdown restore;
  `cancel()` whenever Countdown ends, whatever the next state (D16).
- **`BroadcastStart(active)` / `BroadcastUpdate(active)` / `BroadcastStop`:** `SosBroadcaster` (D12).
- **`ScheduleSelfCheck` / `CancelSelfCheck`:** `SelfCheckScheduler` (D13, D14).
- **`LogIgnored(event, stateKind)`:** `AppLogger.debug`, which is debug logcat only (D19). It logs the event
  name and state kind only, never health data.

### 3.6 Service lifecycle
1. **Start: `AndroidStandbyHost.ensureRunning()`.**
   - It runs `standbyReadiness.check(SERVICE_START)` **before** `startForegroundService`. If that is
     `Blocked`, it returns `HostStart.Blocked` and starts nothing.
   - Otherwise it calls `ContextCompat.startForegroundService(...)` and catches
     `ForegroundServiceStartNotAllowedException` (API 31+) and `SecurityException`. Either one becomes
     `HostStart.NotAllowed`.
2. **`VictimSosService.onStartCommand`** (an explicit start, or a sticky restart with a `null` intent):
   - It runs the gate again.
     - If `Allowed`, it immediately calls `ServiceCompat.startForeground(this, 9101, notification,
       FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)`.
     - If `Blocked`, it reports `controller.onHostStartFailed(Blocked)` and calls `stopSelf()`. Whether a
       sticky restart that stops without `startForeground` crashes is unknown (§10 C13) **[verify, §7.3
       step 3]**.
   - It calls `controller.onHostStarted()`.
   - If `state == Off` (a sticky restart after the user stopped standby), it calls `stopSelf()`.
   - It returns `START_STICKY`.
3. **Running.**
   - `VictimSosService.running` is a static `AtomicBoolean`, set in `onCreate` and cleared in `onDestroy`.
   - It is the single source of `StandbyHost.isRunning()`. It is process-local, so it reads `false` after
     process death.
   - The service collects `state` and updates the notification text.
4. **Stop.** `StopHost` → `stopService(...)`. `onDestroy` cancels the service scope; the controller keeps its
   state.
5. **Task removal.** There is no `onTaskRemoved` override, so swiping the app away from recents does not stop
   standby (§7.3 step 9).

### 3.7 Persistence (D3, D4)
- **Store.** Plain Preferences DataStore, `files/datastore/connect_sos_state.preferences_pb`. It is not
  encrypted: it holds no health data, the sessionId is broadcast in clear anyway, and a Keystore failure must
  never block a restore.
- **Writes.** One atomic `edit {}` per transition, written **before** publishing (D3). If a write throws
  `IOException`, the controller keeps running in memory, logs, and retries on the next transition.
- **Fields:**
  - `schemaVersion`, `kind` (OFF / STANDBY / COUNTDOWN / SOS_ACTIVE), `standbyEnabled`;
  - `countdownSource`, `countdownDeadlineElapsedMs`, `countdownBootCount`;
  - `sessionId`, `seq`, `startedAtEpochMs`;
  - `countdownDurationMs` (D17);
  - `batteryExemptBaseline` (D13).
- **Not persisted:** `advertisingError`; #9 reports it again after a restore.
- **First read.** `readBlocking(300 ms)` when the controller is created (D2). If it times out, the controller
  publishes `Off`, then the restored value.

### 3.8 Self-check (D13, D14)
`StandbySelfCheckWorker.doWork()`:
1. Reads `controller.selfCheckInput(probe)`:
   - expected-running (state ≠ Off);
   - `StandbyHost.isRunning()`;
   - the `USER_START` blockers from `ReadinessEvaluator`;
   - battery exemption now, and its baseline.
2. Runs `SelfCheckRules.evaluate`.
3. If the verdict is `Alert` and contains `SERVICE_STOPPED`, makes **one** `ensureRunning()` attempt. It
   succeeds only under a background-start exemption, such as the battery exemption; otherwise the exception
   is caught.
4. Posts or updates the single `standby_health` notification (id 9102). The notification is re-posted only
   when the set of reasons changes, and cleared when the verdict is `Healthy`.
5. Returns `success()`.

Scheduling:
- The work is scheduled on the first non-Off state and cancelled on Off.
- `ExistingPeriodicWorkPolicy.KEEP`, unique name `connect.standby.selfcheck`, 15 min, no constraints.
- **No input Data**, because WorkManager's internal DB is unencrypted (same rule as OSP-85).
- The worker is reflection-constructed, so `LocalDataModule`'s factory is unchanged.

### 3.9 Notifications (D15, D16, D21)
| Id | Channel | Importance | Posted by | Content |
|---|---|---|---|---|
| 9101 | `standby_service` (new) | LOW | `VictimSosService` (FGS) | "CONNECT standby is on" / "SOS countdown running" / "SOS active"; tap opens `MainActivity`; **no action buttons** (D21) |
| 9102 | `standby_health` (new) | HIGH | Self-check worker; `onHostStartFailed` (D8) | "Standby stopped" / "Bluetooth permission removed" / "Battery optimization turned back on" …; tap opens `MainActivity` |
| 9201 | `sos_alerts` (Cansu, existing) | HIGH, full-screen intent | Controller via `SosAlertNotifier.show()` | Existing "Are you OK?" text; shown only during Countdown |

Strings live in a new `res/values{,-tr}/strings_standby.xml` (EN and TR). The exact texts are proposed in the
implementation PR.

---

## 4. State machine

### 4.1 Model
`SosMachine(state: SosState, standbyEnabled: Boolean)`. `standbyEnabled` is the Fake's hidden flag: it says
whether `StopSos` returns to Standby or to Off. It is persisted.

### 4.2 Transition table
- **Notation.** "→" is the next state. **S** is `standbyEnabled`. "ign" means ignored: the state is unchanged
  and `LogIgnored` runs. Effects are in brackets. "persist" means the write happens before publishing (D3).
- **Basis.** The table reproduces `FakeSosController.reduce` (the K4 contract, [J92]), plus effects, logging
  and `Heartbeat` (D9).
- **★ rows.** These are where [J87]'s linear "OFF ↔ STANDBY → COUNTDOWN → SOS_ACTIVE" is narrower than the
  merged contract (§10 C11).

| Event \ State | **Off** | **Standby** | **Countdown(src, dl)** | **SosActive(sid, seq, t0, err)** |
|---|---|---|---|---|
| `StartStandby` | → Standby, S=true [persist, EnsureHost, EnsureAlertChannel, ScheduleSelfCheck] | ign (S=true) | S=true, state unchanged (log) | ★ S=true, state unchanged [persist] |
| `StopStandby` | ign (S=false) | → Off, S=false [persist, StopHost, CancelSelfCheck] | ★ → Off, S=false [persist, DisarmCountdown, CancelAlert, StopHost, CancelSelfCheck] | ★ S=false, broadcast continues [persist] |
| `Trigger(src')` | ign | → Countdown(src', now + D), D = setting [persist, ArmCountdown, ShowAlert] | **ign: no reset, no second timer** | **ign** |
| `ImOk` | ign | ign | ★ → Standby [persist, DisarmCountdown, CancelAlert] | ign (§10 C3) |
| `NeedHelp` | ign | ign | → SosActive(new sid, 0, nowWall) [persist, DisarmCountdown, CancelAlert, BroadcastStart] | ign |
| `ManualSos` | ★ → SosActive(new, 0, now), S stays false [persist, EnsureHost, ScheduleSelfCheck, BroadcastStart] | ★ → SosActive(new, 0, now) [persist, BroadcastStart] | ★ → SosActive(new, 0, now) [persist, DisarmCountdown, CancelAlert, BroadcastStart] | ign (no new session) |
| `StopSos` | ign | ign | ign | ★ → Standby if S, else Off [persist, BroadcastStop; if Off: StopHost, CancelSelfCheck] |
| `ProfileChanged` | ign | ign | ign | `SeqPolicy.next`: seq+1, or rotation at 65535 [persist, then BroadcastUpdate] |
| `Heartbeat` (D9) | ign | ign | ign | same as `ProfileChanged` [persist, then BroadcastUpdate] |
| `CountdownExpired` / internal `Expire(dl)` | ign | ign | if `dl` matches → SosActive(new, 0, nowWall) [persist, DisarmCountdown, CancelAlert, BroadcastStart]; otherwise ign (stale) | ign |
| `AdvertisingStarted` | ign | ign | ign | err=null (not persisted) |
| `AdvertisingFailed(e)` | ign | ign | ign | err=e (not persisted) |

**Cancel paths**
- Countdown → Standby: `ImOk`.
- Countdown → Off: `StopStandby`. The Stop button shows only in Standby [86R §5 item 12], so this path is a
  safeguard.
- SosActive → Standby or Off: `StopSos`.

**Host failure (D8, from `onHostStartFailed`)**
- Standby or Countdown → Off (persisted), S=false, with a `standby_health` alert naming the reason.
- SosActive stays SosActive (persisted) with `err = PERMISSION_MISSING`, plus the alert.

**Invariants (unit-tested)**
1. `EnsureHost` is emitted on every entry into a non-Off state, and `StopHost` on every entry into Off.
2. Wake lock held ⇔ Countdown; it is released on every exit from Countdown.
3. At most one timer job.
4. `Trigger` never changes a Countdown or SosActive value, deadline included.
5. `ShowAlert` only on entering Countdown; `CancelAlert` on every exit from Countdown.

### 4.3 sessionId and seqNum rules
- **sessionId.**
  - A new non-zero 32-bit `SecureRandom` value, created only on entry to SosActive (`NeedHelp`, `ManualSos`,
    expiry) and on rotation.
  - A restore never changes it.
  - Owner: #4 (D10). #9 reads `SosActive.sessionId`.
- **seq.**
  - The first value is 0 (D11).
  - Only the controller changes it (K2 [P:248]; `SosPacket` KDoc).
  - It increments on `ProfileChanged`, `Heartbeat` (D9) and every SosActive restore (D7).
  - It never decreases within a session and is never reset to 0 except at the start of a new session.
- **Rollover (D11).**
  - Rule: `SeqPolicy.next`. If `seq < 65535`, seq becomes seq+1. If `seq == 65535`, a new sessionId with seq 0.
  - So 65535 itself is broadcast once, then the session rotates. This is the same as the Fake.
  - The D7 restore bump uses the same `next`, so a restore at 65535 rotates the session.
- **Persist order (D3).**
  - Every change of sid or seq is on disk before it is published or broadcast.
  - So a crash never leads to the same (sid, seq) going out again with different bytes. That would trip
    #14's "same (session_id, seq_num) + different content → suspicious_flag" [P:475].

### 4.4 Process-death and restart restore
When the process starts, the controller reads the record (D2) and applies:

| Persisted kind | Condition | Restored state | Effects |
|---|---|---|---|
| none / OFF / unreadable | — | Off | none |
| STANDBY | — | Standby (S=true) | EnsureHost (D8 on failure), EnsureAlertChannel, ScheduleSelfCheck |
| COUNTDOWN | same boot (`bootCount` equal and ≠ −1), `deadline > now` | Countdown(src, **same** deadline) | ArmCountdown (wake lock for the remaining time + 15 s), ShowAlert, EnsureHost |
| COUNTDOWN | same boot, overdue by **≤ 10 s** (D5) | SosActive(new sid, 0, nowWall) | persist, CancelAlert, EnsureHost, BroadcastStart |
| COUNTDOWN | same boot, overdue by **> 10 s** (D5) | Countdown(src, now + D), a fresh full countdown | persist, ArmCountdown, ShowAlert, EnsureHost |
| COUNTDOWN | different or unknown boot (D6 sub-question 1) | Countdown(src, now + D), a fresh full countdown | persist, ArmCountdown, ShowAlert, EnsureHost |
| SOS_ACTIVE | any boot | SosActive(same sid, `SeqPolicy.onRestore` = `next(seq)`, same `startedAtEpochMs`, err=null) (D7) | **persist before** BroadcastStart, EnsureHost |

- **D5 delay, stated correctly.** In the "> 10 s" branch, SOS starts later than a countdown that was never
  interrupted. The extra delay is **Android's sticky-restart delay (unknown, [verify]) plus at most one
  countdown length (30–60 s)**. If nobody answers, the fresh countdown still ends in SOS.
- **Restore paths.** A restore needs a process start: the sticky restart, the user opening the app, the
  self-check worker, or #5's listener binding. There is no boot restart (D6). After a reboot, standby or SOS
  comes back only through those paths. The self-check, which WorkManager is expected to reschedule after
  boot **[verify]**, alerts after about one interval (best-effort).
- **`EnsureHost` from a background process** (worker, listener) works only under a background-start
  exemption (§5.1). Otherwise D8 applies and the self-check alert asks the user to open the app.

---

## 5. Android specifics (compileSdk/targetSdk 37, minSdk 26; test phone Samsung S24+ SM-S926B, Android 16 / API 36)
No API-37 device or image is available. API-37 behaviour is covered only by compiling and linting against
target 37 (§10 C10).

### 5.1 Foreground-service type and permissions
| API | Rule | OSP-87 handling |
|---|---|---|
| 26–28 | `startForegroundService`, then `startForeground` within the system timeout | `ServiceCompat.startForeground` |
| 29–33 | Type argument accepted | `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` |
| 31+ | Background `startForegroundService` throws `ForegroundServiceStartNotAllowedException` unless an exemption applies, e.g. a visible activity, or the battery exemption as listed in the Android 12 docs **[verify the exemption list]** | Host catches it → D8; the battery exemption is the #3 "strongly recommended" item |
| 34+ | `connectedDevice` needs `FOREGROUND_SERVICE_CONNECTED_DEVICE` (declared) and a granted runtime prerequisite; here only the BT runtime permissions qualify [86D §3.3]. Otherwise `startForeground` throws `SecurityException` | `SERVICE_START` gate in the host and in `onStartCommand` |
| 34+ | Users can dismiss the FGS notification; the service keeps running **[verify]** | Re-posted on the next state change |
| 35+ | `BOOT_COMPLETED` may not start some FGS types; `connectedDevice` is believed not to be among them **[verify]** | Not relevant: no boot restart (D6) |
| 37 | [J87] "Android 14+/API 37"; API-37-specific rules unknown **[verify when possible]** | Lint against target 37 |

### 5.2 START_STICKY
- After process death the system recreates the service with `onStartCommand(null, …)`. The restart may be
  delayed with back-off **[verify the delay on the S24+]**.
- Force stop, and possibly the Android 13+ Task Manager "Stop" **[verify]**, prevent sticky restarts. Force
  stop is expected to cancel WorkManager jobs too **[verify]**. The self-check cannot cover this (§9).

### 5.3 PARTIAL_WAKE_LOCK (D18)
- Acquired on entering Countdown (and on a Countdown restore) with `acquire(remaining + 15 s)`. Released on
  every exit from Countdown.
- Tag `connect:sos-countdown`; `setReferenceCounted(false)`.
- Not held in Standby or SosActive.
- There is no alarm backstop: `SCHEDULE_EXACT_ALARM` is forbidden by `ManifestComponentsTest`, and
  `USE_EXACT_ALARM` would need a K7 change.
- The timeout releases the lock even if the process crashes in the middle of a countdown.

### 5.4 Clocks
- The countdown deadline is `elapsedRealtime`, stored next to the `bootCount` (D5, D6).
- `startedAtEpochMs` is wall clock by contract, so a manual clock change shifts #9's `sosDurationMin`. This is
  not changed here (§10 C2).

### 5.5 Doze, App Standby and WorkManager
- **WorkManager.** The periodic minimum is 15 min. Under Doze, work runs in maintenance windows. In the
  Restricted bucket it can run as rarely as about once a day **[verify on Samsung]**.
- **Wake locks.** Whether Doze ignores the wake lock of an FGS app without the battery exemption is
  **[verify]**; the ticker bounds lateness if it does.
- **Sprint 5 testing.** The 4-hour Doze test is deferred [P:74–75]. Sprint 5 runs one `force-idle` test and
  one 2-hour survival test (§7.3 steps 8 and 12).

### 5.6 "Alert the user"
- An alert is a `standby_health` (HIGH) notification that opens the app.
- If notification permission is revoked, no alert can be shown. That is why notifications are a `USER_START`
  blocker [86D §9 item 1].
- There is no sound or vibration beyond the channel defaults (D16). Whether an IMPORTANCE_HIGH channel
  vibrates by default is **[verify]**.

### 5.7 Boot
OSP-87 adds no boot restart (D6). `BootReceiver` is untouched. The record format (with `countdownBootCount`)
allows adding a restart later.

---

## 6. Contracts

### 6.1 New types (`com.connect.mobile.sos.standby` unless noted)
```kotlin
data class SosMachine(val state: SosState, val standbyEnabled: Boolean)

sealed interface SosEffect {
    data class LogIgnored(val event: SosEvent, val stateKind: String) : SosEffect   // D19
    data object EnsureHost : SosEffect
    data object StopHost : SosEffect
    data object EnsureAlertChannel : SosEffect                                      // D16
    data class ArmCountdown(val deadlineElapsedMs: Long) : SosEffect
    data object DisarmCountdown : SosEffect
    data object ShowAlert : SosEffect
    data object CancelAlert : SosEffect
    data class BroadcastStart(val active: SosState.SosActive) : SosEffect
    data class BroadcastUpdate(val active: SosState.SosActive) : SosEffect
    data object BroadcastStop : SosEffect
    data object ScheduleSelfCheck : SosEffect
    data object CancelSelfCheck : SosEffect
}

data class ReduceContext(
    val nowElapsedMs: Long, val nowWallMs: Long, val bootCount: Int,
    val countdownMs: Long, val newSessionId: () -> Long,
)
data class Transition(val next: SosMachine, val effects: List<SosEffect>, val persist: Boolean, val ignored: Boolean)
object SosReducer { fun reduce(m: SosMachine, e: SosEvent, ctx: ReduceContext): Transition }

data class PersistedSos(
    val schemaVersion: Int, val kind: Kind, val standbyEnabled: Boolean,
    val countdownSource: TriggerSource?, val countdownDeadlineElapsedMs: Long?, val countdownBootCount: Int?,
    val sessionId: Long?, val seq: Int?, val startedAtEpochMs: Long?,
    val countdownDurationMs: Long?,            // D17 (null → SosDefaults.COUNTDOWN_DEFAULT_MS)
    val batteryExemptBaseline: Boolean?,       // D13
) { enum class Kind { OFF, STANDBY, COUNTDOWN, SOS_ACTIVE } }

object SosRestore {                                                        // §4.4
    const val OVERDUE_GRACE_MS = 10_000L                                   // D5
    fun restore(p: PersistedSos?, ctx: ReduceContext): Transition
}

object SeqPolicy {                                                         // §4.3, D7, D11
    const val INITIAL_SEQ = 0
    /** seq < 65535 → seq+1; seq == 65535 → new sessionId with INITIAL_SEQ. */
    fun next(current: SosState.SosActive, newSessionId: () -> Long): SosState.SosActive
    /** D7: every SosActive restore = next(restored); same sid unless next() rotates. */
    fun onRestore(restored: SosState.SosActive, newSessionId: () -> Long): SosState.SosActive
}

interface SosStateStore {
    fun readBlocking(timeoutMs: Long): PersistedSos?          // D2: 300 ms
    suspend fun write(record: PersistedSos)                   // throws IOException; D3 (i)
}
interface CountdownSettings { fun countdownMs(): Long }       // clamped to SosDefaults MIN..MAX (D17)

sealed interface HostStart {
    data object Started : HostStart
    data class Blocked(val missing: Set<ReadinessItemId>) : HostStart
    data class NotAllowed(val reason: String) : HostStart
}
interface StandbyHost { fun ensureRunning(): HostStart; fun stop(); fun isRunning(): Boolean }
interface CountdownWakeLock { fun acquire(timeoutMs: Long); fun release() }
interface CountdownAlert { fun ensureChannel(); fun show(); fun cancel() }   // D16
interface SosBroadcaster {                                     // D12 — OSP-88 implements it
    fun start(active: SosState.SosActive)
    fun update(active: SosState.SosActive)
    fun stop()
}
interface SelfCheckScheduler { fun schedule(); fun cancel() }

data class SelfCheckInput(
    val expectedRunning: Boolean, val serviceRunning: Boolean,
    val userStartBlockers: Set<ReadinessItemId>, val batteryExempt: Boolean?, val batteryExemptBaseline: Boolean?,
)
sealed interface SelfCheckVerdict {
    data object Healthy : SelfCheckVerdict
    data class Alert(val reasons: Set<SelfCheckReason>) : SelfCheckVerdict
}
enum class SelfCheckReason {
    SERVICE_STOPPED, BT_PERMISSION, BT_RADIO_OFF, NOTIFICATIONS, ADVERTISER_UNSUPPORTED, BATTERY_EXEMPTION_REVOKED,
}
object SelfCheckRules { fun evaluate(input: SelfCheckInput): SelfCheckVerdict }

class StandbySosController(
    scope: CoroutineScope, store: SosStateStore, clock: MonotonicClock, wallClock: () -> Long,
    settings: CountdownSettings, host: StandbyHost, wakeLock: CountdownWakeLock, alert: CountdownAlert,
    broadcaster: SosBroadcaster, selfCheck: SelfCheckScheduler, log: AppLogger,
    random: java.util.Random = java.security.SecureRandom(),
) : SosController {
    fun onHostStarted()
    fun onHostStartFailed(result: HostStart)   // D8
    fun selfCheckInput(probe: ReadinessProbe): SelfCheckInput
}
```

Android adapters (`sos/standby/system/`, `sos/service/`, `sos/broadcast/`):
```kotlin
class DataStoreSosStateStore(produceFile: () -> File, io: CoroutineDispatcher = Dispatchers.IO) :
    SosStateStore, CountdownSettings { companion object { const val FILE_NAME = "connect_sos_state" } }
class AndroidStandbyHost(context: Context, readiness: StandbyReadiness) : StandbyHost   // isRunning() = VictimSosService.running
class AndroidCountdownWakeLock(context: Context) : CountdownWakeLock                 // tag "connect:sos-countdown"
class NotifierCountdownAlert(notifier: SosAlertNotifier) : CountdownAlert             // ensureChannel/show/cancel delegate
class StandbyNotifications(context: Context) {
    fun ensureChannels()
    fun foreground(state: SosState): Notification            // id 9101, channel standby_service (LOW)
    fun showHealthAlert(reasons: Set<SelfCheckReason>)       // id 9102, channel standby_health (HIGH)
    fun clearHealthAlert()
}
class VictimSosService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int   // START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    companion object { val running: AtomicBoolean }
}
class StandbySelfCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params)
class WorkManagerSelfCheckScheduler(context: Context) : SelfCheckScheduler {
    companion object { const val UNIQUE_NAME = "connect.standby.selfcheck"; const val INTERVAL_MINUTES = 15L }
}
class LoggingSosBroadcaster(log: AppLogger, clock: MonotonicClock) : SosBroadcaster   // D12 stand-in
```

### 6.2 Teammate files and the exact changes allowed
| File | Owner | Exact allowed change | Decision |
|---|---|---|---|
| `sos/SosEvent.kt` | Kerem (#1, K4) | Add only `data object Heartbeat : SosEvent` with its KDoc ("5-min heartbeat: seq+1 in SosActive only, ignored elsewhere. Sender: #9."). Nothing else | D9 |
| `sos/FakeSosController.kt` | Kerem | **Only** line 105: `SosEvent.ProfileChanged ->` → `SosEvent.ProfileChanged, SosEvent.Heartbeat ->`. No other line | D9a |
| `ui/sos/SosAlertNotifier.kt` | Cansu (#7) | **Only** remove the `private` modifier from `ensureChannel()`: `private fun ensureChannel() {` → `fun ensureChannel() {`. No renames, comments, formatting or any other line | D16 |
| `ConnectApplication.kt`, `data/LocalDataModule.kt` | Kerem (#2) | **Only** the comment/KDoc lines that say WorkManager is never opened on a victim-only device; no code line: WorkManager is now also started by the #4 self-check on victim devices; the worker has no input Data | D14 |
| `AppContainer.kt` | Shared (lines by Kerem) | **Only three lines** (user, 2026-12-01): import line 42 `FakeSosController` → `sos.standby.StandbyModule`; Kerem's comment line 178 updated (TODO done, real controller); line 180 `FakeSosController(...)` → `StandbyModule.createController(...)`. All wiring (store, host, adapters, scheduler) lives in the new file `sos/standby/StandbyModule.kt`. Nothing else in `AppContainer` changes; Cansu's comment at line 189 stays (stale; tell Cansu) | D1 |
| `sos/service/VictimSosService.kt` | Kerem's placeholder (OSP-84), its KDoc assigns it to #4/#9 (Eren) | Body replaced by the real service (§3.6), approved by the user 2026-12-01. Same class name and package; manifest untouched | — |
| `AndroidManifest.xml`, `libs.versions.toml`, `app/build.gradle.kts`, `BootReceiver.kt`, `strings_sos.xml`, all UI files | Kerem / Cansu / Eren | **No change** | — |

**Follow-ups the user passes on:**
- **Kerem:**
  - D9: the `Heartbeat` event in `SosEvent.kt`, and D9a (Fake line 105).
  - `VictimSosService.kt` body replaced; `AppContainer` lines 42/178/180 swapped to the real controller.
  - D14: WorkManager now starts on victim-only devices; comments updated.
- **Cansu:**
  - D16: `ensureChannel()` loses `private`, and OSP-87 calls it at standby start.
  - Open question: does countdown vibration belong to #7?
- **Ömer Faruk:** D22. OSP-87 offers no sensor hook, so #5 collects `sosController.state` and registers the
  shake sensor while it is Standby.
- **OSP-88 Jira wording:**
  - D10: #4 generates the sessionId and #9 reads it.
  - D9: the heartbeat timer sends `SosEvent.Heartbeat`.
  - D8: #4 sets `advertisingError = PERMISSION_MISSING` when the host cannot start.

### 6.3 Why no manifest or catalog change
- **Already declared:** the service, the FGS permissions, `WAKE_LOCK`, `POST_NOTIFICATIONS`,
  `USE_FULL_SCREEN_INTENT` and `RECEIVE_BOOT_COMPLETED`. The WorkManager on-demand init still works.
- **Not a manifest component:** the worker. WorkManager's own receivers come from its AAR.
- **Already `implementation`:** DataStore Preferences, WorkManager and `core-ktx`.
- **Excluded:** exact alarms, `lifecycle-service`, `work-testing` and Robolectric.

---

## 7. Testing

### 7.1 JVM unit tests (no Robolectric; `runTest` + `StandardTestDispatcher` + fake `MonotonicClock`)
**`SosReducerTest`:** one test per cell of §4.2 (4 states × 12 events = 48 cells, `Heartbeat` included).
- Each test asserts the next state, S, the exact effect list and `ignored`.
- Named tests:
  - `triggerDuringCountdownKeepsDeadline`, `triggerDuringSosActiveIsIgnoredAndLogged`,
    `secondTriggerDoesNotArmSecondTimer`, `staleExpireTokenIgnored`;
  - `manualSosFromOffStartsHost`, `stopSosReturnsToStandbyOnlyIfEnabled`;
  - `heartbeatIncrementsSeqOnlyInSosActive`, `heartbeatIgnoredInOffStandbyCountdown`,
    `heartbeatAt65535RotatesSession`;
  - `profileChangedAt65535RotatesSession`;
  - `startStandbyEnsuresAlertChannel`, `alertShownOnlyOnCountdownEntryAndCancelledOnEveryExit`.
- It also checks the §4.2 invariants.

**`SosRestoreTest`:** every row of §4.4, including:
- deadline in the future → same deadline, alert shown, wake lock for the remaining time;
- overdue by exactly 10 000 ms → SosActive; by 10 001 ms → fresh countdown + alert (D5);
- different boot count, and boot count −1 → fresh countdown + alert (D6);
- missing, corrupt or unknown-schema record → Off;
- SosActive restore → same sid, `seq + 1`, written **before** `BroadcastStart` (D7);
- SosActive restore at seq 65535 → new sid, seq 0 (D7 + D11);
- two restores in a row → seq + 2 (monotonic across repeated deaths).

**`StandbySosControllerTest`** (virtual time):
- expiry at the deadline ± one tick;
- `BroadcastStart` at the same virtual instant as expiry (AC-01 logic);
- wake lock acquired with remaining + 15 000 ms and released on every exit;
- persist-then-publish order, checked with a store that records the call order against state emissions (D3);
- a write `IOException` → the state is still published, logged, and retried on the next transition (D3 (i));
- `onHostStartFailed`: Standby/Countdown → Off plus alert; SosActive keeps state with `PERMISSION_MISSING`
  (D8).

**`SosControllerContractTest`** (abstract): run against both `FakeSosController` and `StandbySosController`.
- The 14 scenarios of `FakeSosControllerTest` must give the same observable state sequence (D20).
- No transient `Off` is published before a restored non-Off state. This closes the `SosController` KDoc
  TODO(#4) (D2).
- `readBlocking` timeout → `Off`, then the restored value.

**Other tests:**
- **`DataStoreSosStateStoreTest`:** real DataStore on a temp file; round-trip of all fields; `readBlocking`
  timeout; clamping of `countdownDurationMs` to 30 000–60 000 (D17).
- **`SelfCheckRulesTest`:**
  - healthy;
  - service stopped while expected (→ `SERVICE_STOPPED`, restart attempt requested);
  - each `USER_START` blocker, BT radio off included;
  - battery: baseline true and now false → alert, baseline false or null → no alert;
  - Off → healthy even with blockers;
  - the same reason set gives the same notification (dedupe).
- **`StandbyPurityTest`:** `sos/standby/` without `system/` imports no `android.*`.
- **`StandbyStringsParityTest`:** `strings_standby.xml` EN/TR key parity; no unescaped `'` or `"`.
- **Unchanged and still passing:** `SosViewModelTest`, `ReadinessViewModelTest`, `AppModeViewModelTest`,
  `ManifestComponentsTest`. `FakeSosControllerTest` is also unchanged; it still passes once D9a is settled.

### 7.2 AC-01 before OSP-88 exists (D12)
- **Unit level.** On `Expire`, `SosBroadcaster.start()` runs in the same actor turn: zero virtual delay plus
  one DataStore write.
- **Device level.**
  - `LoggingSosBroadcaster` logs `AC01 broadcaster.start=<elapsedRealtime>`, and the controller logs
    `AC01 expire=<elapsedRealtime>`.
  - Run `adb logcat -s CONNECT` on the locked S24+; the pass condition is a gap of ≤ 5000 ms.
- **What this proves.** The broadcast is *requested* within 5 s while the phone is locked. Packets on air
  within 5 s is OSP-88's AC (nRF Connect, or Ömer Faruk's phone). The report says this explicitly.

### 7.3 Physical phone (S24+, API 36; debug build; each step: do → expected)
1. "Start standby" → the ongoing "CONNECT standby is on" notification appears, no crash, and
   `dumpsys activity services com.connect.mobile` shows `connectedDevice`. The "SOS alerts" category now exists
   in the app's notification settings (D16).
2. "Stop standby" → the notification is gone, the service is stopped, the state is Off.
3. Revoke the BT permission during standby → no crash on the sticky restart; the state is Off with a
   `standby_health` alert (D8). Record whether stopping without `startForeground` crashes (C13). Force a
   self-check run with `adb shell cmd jobscheduler run -f com.connect.mobile <jobId>` (the job id comes from
   `dumpsys jobscheduler`).
4. **Locked countdown (AC-01):**
   - tap the debug trigger, press power at once, and wait 60 s;
   - the full-screen alert appears over the lock screen (or the heads-up fallback);
   - the AC01 logcat gap is ≤ 5 s;
   - the state is SosActive when unlocked;
   - repeat 3 times.
5. Repeated trigger 10 s apart → the deadline is unchanged ("ignored Trigger in Countdown"); one expiry.
6. Kill the process during the countdown (`adb shell kill <pid>` from `pidof`; **[verify]** that this kills
   an FGS process) → the service restarts. Expected: the same deadline if it has not passed yet; otherwise
   behaviour per D5 (≤ 10 s → SOS; > 10 s → fresh countdown + alert). Record the sticky-restart delay.
7. Kill the process in SosActive → the same sessionId and seq + 1 after the restart (logcat).
8. Doze: screen off, unplugged, `adb shell dumpsys deviceidle force-idle` during a countdown **[verify that
   this order is feasible]**. Log the expiry lateness and both clocks (§3.3).
9. Swipe the app away from recents during standby → the service keeps running.
10. OSP-86 D1 re-test: mute only "SOS alerts" → "Start standby" is refused [86R §6 row 13].
11. Reboot during standby → nothing restarts by itself (D6). Note when the self-check alert appears.
12. **Standby survival** (handed over by [86D §8]; the 4-hour AC-03 run is deferred [P:74]):
    - 2 h with the screen off and the phone unplugged, once with and once without the battery exemption;
    - record whether the service is alive, the number of sticky restarts and self-check runs, and whether a
      final trigger still reaches SosActive.

---

## 8. Implementation plan
- **Commits.** Each checkpoint is one or more commits, with no Claude co-author line. Teammate-file changes
  are separate commits that name the owner. Commands run in `connect-mobile/`.
- **Usage limit: safe stop points.** Every checkpoint ends with a green command and a commit, and leaves the
  app building and working.
  - The controller swap in `AppContainer` happens only at 87.4. Before that, the app still runs on the Fake.
  - If work stops (for example at a usage limit), resume at the next checkpoint. The last commit shows where
    the work stopped.
  - No checkpoint leaves half-edited teammate files.

Checkpoints:
- **87.1** `SosEvent.Heartbeat` and the pure model.
  - First commit (Kerem's files, nothing else in them): `Heartbeat` in `SosEvent.kt` + Fake line 105 (D9, D9a), in
    the same commit so the build stays green.
  - Then: `SosMachine`, `SosEffect`, `SosReducer`, `SeqPolicy`, `PersistedSos`, `SosRestore`, `Ports`, with
    `SosReducerTest`, `SosRestoreTest` and `StandbyPurityTest`.
  - `timeout 900 ./gradlew testDebugUnitTest --tests 'com.connect.mobile.sos.*'`
- **87.2** Store: `DataStoreSosStateStore` (+ `CountdownSettings`) and its test.
  - `timeout 900 ./gradlew testDebugUnitTest --tests '*DataStoreSosStateStoreTest'`
- **87.3** Controller: `StandbySosController` (actor, ticker, effects, bounded first read), with
  `StandbySosControllerTest` and `SosControllerContractTest`.
  - `timeout 900 ./gradlew testDebugUnitTest --tests 'com.connect.mobile.sos.*'`
- **87.4** Android adapters, service and swap.
  - Separate commit: the `SosAlertNotifier.kt` change of removing `private` only (Cansu).
  - Then: `VictimSosService`, `AndroidStandbyHost`, `AndroidCountdownWakeLock`, `NotifierCountdownAlert`,
    `StandbyNotifications`, `LoggingSosBroadcaster`, `strings_standby.xml` EN/TR + `StandbyStringsParityTest`,
    and the `AppContainer` swap.
  - `timeout 1500 ./gradlew assembleDebug lintDebug testDebugUnitTest`
- **87.5** Self-check: `SelfCheckRules` + test, `StandbySelfCheckWorker`, `WorkManagerSelfCheckScheduler`.
  - Separate commit: comments only in `ConnectApplication.kt` and `LocalDataModule.kt` (Kerem, D14).
  - `timeout 900 ./gradlew testDebugUnitTest --tests '*SelfCheck*'`
- **87.6** Full verification. `VictimRouteTest` and `SosScreensTest` must still compile.
  - `timeout 1500 ./gradlew assembleDebug testDebugUnitTest lintDebug --rerun-tasks`
  - `timeout 1800 ./gradlew assembleDebugAndroidTest assembleRelease`
- **87.7** Run the §7.3 list on the S24+ and write `docs/osp-87-report.md`: results, AC-01 gaps, the
  [verify] answers, and the D7 interpretation note (§10 C19).

---

## 9. Risks and known limits
- **Force stop and OEM killers.** Force stop (and possibly Task Manager "Stop") ends standby; neither the
  sticky restart nor WorkManager survives it. Without the battery exemption, Samsung or Xiaomi may still stop
  the service.
- **Notification permission.** If it is revoked later, neither the FGS notification nor the alert is
  visible.
- **Delayed sticky restart.** It delays restores. See D5 for the exact effect on SOS timing.
- **Wake lock under Doze.** Behaviour without the exemption is unverified (§5.5).
- **First read.** It blocks the main thread for at most 300 ms at first access (D2).
- **Debug trigger on an emulator without Bluetooth.** `debugTriggerCountdown` sends `StartStandby` +
  `Trigger` without the gate. With D8, the host start is blocked, so the state goes Standby → Countdown →
  Off shortly after.
  - The debug countdown is therefore not usable on such an emulator.
  - Countdown UI testing there uses the Fake-based `VictimRouteTest`.
  - The real path is tested on the S24+.
- **`advertisingError` from #4 (D8).** It overlaps #9's reporting role. Both cards are Eren's, and OSP-88
  must not clear `PERMISSION_MISSING` while the host is down.

---

## 10. Contradictions and notes (Jira ↔ plan ↔ code)
| # | Finding | Resolution |
|---|---|---|
| C1 | Countdown payload: plan `COUNTDOWN(kaynak, kalan_sn)` (source, remaining seconds) [P:156]; Jira `deadlineMs` [J84][J87]; code `deadlineElapsedMs` | Code followed (merged K4). Note only |
| C2 | Start time: Jira `startedAtMs`; code `startedAtEpochMs` (wall clock) | Code followed (§5.4). Note only |
| C3 | Stop event: [J92] `StopBroadcast`, code `StopSos`. [J88] AC says the broadcast stops on "I am safe", but in code `ImOk` acts only in Countdown | Code followed. Note for OSP-88: in SosActive the stop is `StopSos` (hold-to-stop) |
| C4 | Trigger source: [J90] `NOTIF`, code `NOTIFICATION` | Code followed |
| C5 | sessionId generator: code (#4) vs [J88] (#9) | **Resolved by D10**: #4 generates; the OSP-88 Jira wording follow-up is passed on by the user |
| C6 | Heartbeat seq+1 "via #4" [J88][P:278], but `SosEvent` has no such event | **Resolved by D9 + D9a**: `SosEvent.Heartbeat`; Fake line 105 handles it |
| C7 | Persisted fields: the plan omits the deadline; [J87] includes it; neither lists `standbyEnabled`, boot count or source | Resolved in design (§3.7) |
| C8 | Self-check: [J87] includes the battery exemption; the plan [P:255–256, 262] does not | **Resolved by D13**: follows Jira, compared against the baseline at standby start |
| C9 | [J87] cites AC-03; the 4-hour Doze test is deferred [P:74–75] | Partial verification in Sprint 5 (§7.3 steps 8 and 12) |
| C10 | "Android 14+/API 37" [J87]; only an API-36 device exists | API-37 runtime is unverified; stated in the report |
| C11 | [J87]'s linear state list is narrower than the merged contract | Contract followed (★ rows, §4.2) |
| C12 | OSP-85: "WorkManager never opened on victim-only devices" vs [J87]'s WorkManager self-check | **Resolved by D14**: accepted, no input Data, comments updated |
| C13 | [86D §3.3] `Blocked -> stopSelf()` inside the service may crash after `startForegroundService` | Design: the host runs the gate before starting (§3.6). Sticky-restart case **[verify]**, §7.3 step 3 |
| C14 | Rollover: "seqNum == 65535 olursa yeni sessionId" (if seqNum reaches 65535, new sessionId) [P:278] vs the Fake rotating after 65535 | **Resolved by D11**: the Fake semantics (65535 is broadcast once, then rotated) |
| C15 | [J87] "never resets seq to 0" vs a new session starting at 0 | **Resolved by D11**: "never resets" applies within a session and across restarts |
| C16 | Manifest `VIBRATE` comment "#4/#7", but no card says who vibrates | **Resolved by D16 (x)** for OSP-87: no vibration. Question to Cansu still open |
| C17 | [J92] "Manual SOS … starts foreground service", but OSP-92 only sends `ManualSos` | Design: the controller starts the host on `ManualSos` (§4.2) |
| C18 | `SosController` KDoc requires a "no transient Off on restore" test | **Resolved by D2** + contract test (§7.1) |
| C19 | [J87] "process restart preserves sessionId and last seqNum" vs D7's seq + 1 on restore | **Resolved by D7**: read as "the same sessionId, with the last seqNum as the base"; seq stays monotonic and is never reset. Recorded in the report |
| C20 | D9 adds a member to the sealed `SosEvent`, but `FakeSosController.reduce` is an exhaustive `when (event)` without `else`, so it stops compiling. D20 says the Fake stays untouched | **Resolved by D9a**: one-line exception in the Fake |

---

## 11. Decisions (user, dated 2026-11-30 / 2026-12-01)
- **D1 Where the state machine lives** → (a) a process-wide controller in `AppContainer`, with the service as
  host. *Why:* `ManualSos` from Off, synchronous `state.value` readers and #5 all need it without binding.
- **D2 First state after a process start** → (a) synchronous read, bounded to 300 ms. *Why:* a transient Off
  sends the user to the mode chooser.
- **D3 Write order and write failure** → (a) persist, then publish, for every transition + (i) on write
  failure keep running in memory, log, and retry. *Why:* a crash must never repeat a broadcast seq with
  different bytes, and storage must never block an SOS. Accepted side effect: `state` publishes a few ms after
  `send()` (§3.3).
- **D4 Encryption of the SOS store** → (a) plain Preferences DataStore. *Why:* there is no health data, the
  sessionId is broadcast in clear anyway, and a Keystore failure must not block a restore.
- **D5 Countdown overdue on restore (same boot)** → (b) with grace = 10 s: overdue ≤ 10 s → SosActive now;
  > 10 s → fresh full countdown + alert. *Why:* this avoids a very late surprise SOS and still ends in SOS
  if nobody answers. Extra delay in the > 10 s case = the sticky-restart delay + at most one countdown length
  (30–60 s).
- **D6 Reboot** → (a) no boot restart in OSP-87; a Countdown from another or an unknown boot → (1) a fresh
  countdown + alert. *Why:* neither Jira nor the plan mentions boot, and the record format allows adding it
  later.
- **D7 SosActive restore** → (b) seq + 1 on every restore, persisted before `BroadcastStart`, same sessionId;
  at 65535 `SeqPolicy.next` rotates the session (D11). *Why:* #9 rebuilds the payload, and a reused seq with
  new bytes would be flagged suspicious by #14 (C19).
- **D8 Host blocked or not allowed** → (a) Standby/Countdown → Off + alert; SosActive stays SosActive with
  `PERMISSION_MISSING` + alert. *Why:* no crash, and the UI never claims standby while nothing runs. A
  consequence on BT-less emulators is described in §9.
- **D9 Heartbeat path** → (a) `data object Heartbeat : SosEvent` with KDoc in Kerem's `SosEvent.kt`, handled
  exactly like `ProfileChanged`: seq + 1 only in SosActive, ignored elsewhere. *Why:* [J88] puts the timer in
  #9 and the increment in #4. The user tells Kerem.
- **D9a Fake and `Heartbeat`** → (a), decided 2026-12-01: in Kerem's `FakeSosController.kt` change **only** line 105,
  `SosEvent.ProfileChanged ->` → `SosEvent.ProfileChanged, SosEvent.Heartbeat ->`. *Why:* the Fake's exhaustive
  `when (event)` must compile. **User rule: nothing else in Kerem's code changes** (only the lines listed in §6.2).
- **D10 sessionId owner** → (a) #4 generates; #9 reads `SosActive.sessionId`. *Why:* there is a single
  authority (K2), and the code already does this. The OSP-88 Jira wording follow-up is passed on by the user.
- **D11 First seq and rollover** → (a) the Fake semantics: start at 0, broadcast 65535 once, rotate on the
  next increment. *Why:* the Fake and the real controller keep one contract.
- **D12 BLE seam and AC-01** → (a) the `SosBroadcaster` interface with a `LoggingSosBroadcaster` stand-in;
  AC-01 is shown as "broadcast requested ≤ 5 s" (§7.2). *Why:* it makes the expiry → broadcast timing testable
  before OSP-88.
- **D13 Self-check content** → (a) conditions: service stopped, any `USER_START` blocker (radio off
  included), battery exemption revoked against the baseline at standby start; (ii) one restart attempt;
  dedupe with one updatable notification. *Why:* it alerts on real loss without spamming users who never
  granted the exemption.
- **D14 WorkManager on victim-only devices** → (a) accept it. Only KDoc and comment updates in
  `ConnectApplication.kt` and `LocalDataModule.kt`; no input Data. *Why:* [J87] requires WorkManager. The
  user tells Kerem.
- **D15 Channels and strings** → (a) new `standby_service` (LOW) and `standby_health` (HIGH) channels; a new
  `strings_standby.xml` (EN/TR). *Why:* no noisy FGS notification, no conflict with Cansu's files or with the
  OSP-86 D1 `sos_alerts` rule.
- **D16 Countdown alert** → (a) `show()` on entering Countdown and on a Countdown restore, `cancel()`
  whenever Countdown ends; (i) call `ensureChannel()` at standby start. **The only change allowed in Cansu's
  `SosAlertNotifier.kt` is removing `private` from `ensureChannel()`.** (x) no vibration in OSP-87; the user
  asks Cansu whether it belongs to #7. *Why:* the "Are you OK?" text only fits the countdown, and the channel
  must exist for the OSP-86 D1 check.
- **D17 Countdown duration** → (a) a persisted setting clamped to 30–60 s, read at each Trigger; no UI in
  OSP-87. *Why:* no card owns a settings UI.
- **D18 Wake lock** → (a) remaining time + 15 s; (i) no alarm backstop. *Why:* enough margin to hand off to
  #9 without leaking, and exact alarms are forbidden by `ManifestComponentsTest` / K7.
- **D19 "Logged only"** → (a) `AppLogger`, which is debug logcat only, with the event and state kind. *Why:*
  minimal data in release (the AC-22 spirit); tests use the `ignored` flag.
- **D20 Fake versus real** → (a) the Fake stays untouched; a new pure `SosReducer` plus a contract test run
  against both. *Why:* Cansu's androidTests use `forceState()`. **Single exception: D9a (line 105).**
- **D21 FGS notification actions** → (a) none; tapping opens the app. *Why:* a one-tap stop would bypass
  OSP-92's hold-to-stop protection.
- **D22 #5 sensor hook** → (a) no hook; #5 collects `sosController.state` and registers the sensor while it
  is Standby. *Why:* this keeps OSP-87 small and the sensor code in #5. The user tells Ömer Faruk.
