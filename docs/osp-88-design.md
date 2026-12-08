# OSP-88 Design Note: Victim BLE SOS Advertiser (AdvertisingSet), Adaptive Interval, 5-min Heartbeat and Broadcast Log

Jira: OSP-88 (Sprint 5 card #9, FR-V-10, FR-V-12, FR-V-13, AC-01, AC-21, AC-27, epic OSP-79 "E3: Victim Beacon
Broadcasting (BLE)", labels RSCH-1-2, TEST-2, WAPP-3, 3 SP, assignee Eren).
Base: main 06d845e (= OSP-84 #1 + OSP-85 #2 + OSP-92 #7 + OSP-86 #3 + OSP-87 #4 + OSP-94 CI). Work branch: `OSP-88`
from main (K6).

**Status.**
- The user approved K1–K8 on 2026-12-06 (§12). They are binding and are not reopened here.
- This note turns them into exact rules, contracts, tests and a plan. The §11 questions were answered by the user
  on 2026-12-06; the answers are in §12.3 and **override** any §11 option text and any earlier section that
  disagrees with them (in particular §4.6 for Q5 and the reducer/controller rules for Q2).
- The comment-only edit of `VictimSosService.kt` lines 44–45 (§6.3) was approved by the user on 2026-12-06.
- Implemented on branch `OSP-88` (88.1–88.7). The independent review (R1–R15) was answered by the user on
  2026-12-06; the fixes are recorded in **§12.4**, which overrides any earlier text that disagrees with it.
- **Strict user rule for teammate files:** only explicitly approved lines in Kerem's or Cansu's code may change.
  OSP-88 needs no change in any file only Kerem or Cansu wrote. One comment-only edit in the mixed-ownership
  `VictimSosService.kt` (Eren's own lines 44–45) is listed for approval (§6.3).

**Naming.**
- **K1–K8** are the user decisions of 2026-12-06, recorded in `.orkestrator/osp-88/README.md`.
- **Jira-K1 / Jira-K2** are the project rule IDs used inside the Jira text: Jira-K1 = 0xFFFF + "CN" filter,
  Jira-K2 = frozen packet + heartbeat. They are different from the user decisions.
- **D1–D22** are the OSP-87 decisions (`docs/osp-87-design.md` §11).

**Source tags used below**
- **[J88]**: the OSP-88 Jira description. It is the source of truth and has no comments.
- **[P:n]**: `documents/CONNECT_Sprint5_Plan.pdf`, read as a pdftotext dump; n is its line number. The #9 card is at
  P:265–286. This is secondary context only: Jira wins on any conflict.
- **[87D §x] / [87R §x]**: `docs/osp-87-design.md` and `docs/osp-87-report.md`.
- **[README]**: `.orkestrator/osp-88/README.md` (K1–K8 and the K4 rationale).
- **Code**: a path relative to `app/src/main/java/com/connect/mobile/` unless another root is given. Line numbers are
  from main 06d845e.
- **[api37]**: the constant value or method signature was checked on disk in
  `~/Android/Sdk/platforms/android-37.0/android.jar` with `javap`. This proves that it exists in API 37 and what
  its value is. It does **not** prove the API level where it was added: availability on minSdk 26 is checked by
  `lintDebug` (NewApi) at checkpoint 88.5.
- **[verify]**: an Android behaviour that is not settled from the code on disk. It is checked on the S24+ (§7.2),
  and the answer goes into `docs/osp-88-report.md`.

**Comment language.** The same as OSP-87: KDoc and comments in new Kotlin files are in Turkish, and identifiers are
in English (for example `sos/standby/Ports.kt`, `StandbySosController.kt`). Log strings, JSONL keys, commit
messages and this document are in English. No Claude attribution in commits or the PR (K7).

---

## 1. Scope

### 1.1 What OSP-88 delivers
1. **The real `SosBroadcaster`.**
   - `BleSosBroadcaster` replaces `LoggingSosBroadcaster` in `StandbyModule` (D12 seam).
   - It drives one legacy, non-connectable, non-scannable `AdvertisingSet` that carries the #1 manufacturer data:
     0xFFFF + "CN" + 18 bytes.
   - Sources: [J88] "Scope & Context"; [P:273–275].
2. **K1 in-place updates.**
   - Every seq change is applied with `AdvertisingSet.setAdvertisingData()` on the live set.
   - An interval-phase change is `enableAdvertising(false)` → `setAdvertisingParameters()` →
     `enableAdvertising(true)` on the **same** set.
   - `setIncludeDeviceName(false)` and `setIncludeTxPowerLevel(false)` are always set explicitly.
3. **K2 adaptive interval (FR-V-12).** The first 10 min of an SOS run at LOW_LATENCY, then BALANCED. Battery ≤ 30 %
   gives LOW_POWER at any time, and the phase leaves LOW_POWER only above 35 %.
4. **The 5-min heartbeat timer.**
   - It sends `SosEvent.Heartbeat`; the controller does seq + 1 (D9) and calls `update()`.
   - The timer is owned by OSP-88 [87D §1.2].
5. **The packet builder.**
   - It builds a `SosPacket` from `SosActive`, the unrounded `BatteryManager` percentage, the SOS duration and the
     K3 packet-inputs port.
   - Until OSP-91 is wired, the port is the "no profile" source: headcount 1 and `HealthInfo.NONE`.
6. **K5 Bluetooth-off handling and error mapping.**
   - A `BluetoothAdapter.ACTION_STATE_CHANGED` receiver is registered only while SosActive.
   - BT off → `AdvertisingFailed(BLUETOOTH_OFF)`. BT on → a new set with the same sessionId and cached bytes.
   - Every `ADVERTISE_FAILED_*` code and every synchronous exception maps to an `AdvertisingError`, with the K5 retry
     ladder.
7. **The K4 broadcast log (FR-V-13).**
   - JSONL in `filesDir`, capped at 1 MiB with one rotated `.1` file.
   - It never contains health bits, the consent mask, headcount or payload bytes.
8. **AC-01 instrumentation and proof.** The on-air start is ≤ 5 s after activation and the stop is ≤ 5 s after
   `StopSos`. Both are measured on the S24+ (§4.8).
9. **JVM unit tests** for the interval policy, heartbeat timing, retry ladder, packet builder, frozen-bytes rule
   and logger (rotation and no health bits), plus a single-phone S24+ checklist.

### 1.2 What OSP-88 does NOT deliver (boundaries)
| Not in OSP-88 | Owner / when | Grounding |
|---|---|---|
| Bluetooth-off detection **in Standby** (not SOS) | Declined by the user | [87R §7 item 1]; K5 limits the receiver to SosActive |
| 2-phone live test with Ömer Faruk's phone (#10) | Later, in person | K8. The Jira AC stays open until then and is reported as such |
| Wiring OSP-91's `VictimProfileStore` into the packet port | K3 follow-up after OSP-91 merges | K3. OSP-88 only shapes the port (§4.5.3) |
| CSV export, sharing or a UI for the broadcast log | Not planned | [J88] asks only for writing a local file. K4 option (c), per-SOS files, is deferred |
| Choosing *when* SOS starts or stops; sessionId generation; seq increments | #4 / OSP-87 (D1, D10, D11) | OSP-88 reads `SosActive`; it never invents sid or seq |
| Relay / re-advertising of other victims' packets (hopCount > 0) | E4, later sprints | [P:163]; OSP-88 always sends ttl = 5, hop = 0 |
| Barometer and activity sensing | Later sprints | `SosPacket` defaults: baro N/A, activity INCONCLUSIVE |
| Manifest or version-catalog edits | Kerem (#1, K7 of OSP-84) | Not needed (§6.4) |
| Doze endurance test (4 h) | Spring S7–S8 | [87D §1.2]; this sprint measures heartbeat lateness only (§7.2 step 7) |

---

## 2. Current state (main 06d845e)

### 2.1 What exists
| File | What it is | Relevance to OSP-88 |
|---|---|---|
| `sos/standby/Ports.kt:63–68` | `interface SosBroadcaster { fun start(active: SosState.SosActive); fun update(active: SosState.SosActive); fun stop() }` | The D12 port OSP-88 implements. **Kept unchanged** (§6.2) |
| `sos/broadcast/LoggingSosBroadcaster.kt` (Eren) | Stand-in; logs `AC01 broadcaster.start=<elapsedRealtime>` | Deleted; its AC01 line moves into the real broadcaster |
| `sos/standby/StandbyModule.kt:57` | `broadcaster = LoggingSosBroadcaster(log, monotonicClock)` | Replaced by `BleSosBroadcaster` + `attach()` (§3.5) |
| `sos/standby/StandbySosController.kt` | Single-writer actor on `Dispatchers.Default.limitedParallelism(1)`; `runEffects` calls `broadcaster.start/update/stop` (lines 296–298) in the same actor turn as the transition; logs `AC01 expire=` (line 164) | OSP-88 must never block or call back synchronously inside these calls |
| `sos/standby/SosReducer.kt` | `ProfileChanged, Heartbeat` → `SeqPolicy.next` + `BroadcastUpdate(next)` (line 59); `AdvertisingStarted` clears **any** `advertisingError` (line 66); `AdvertisingFailed(e)` sets it (line 71); both have `persist = false`; `hostFailed` sets `PERMISSION_MISSING` in SosActive (line 102); `hostStarted` clears `PERMISSION_MISSING` (line 113–115) | Two writers of `advertisingError` (§4.6.5, Q2) |
| `sos/standby/SeqPolicy.kt:17–22` | `next()`: `seq >= 65535` → new sessionId, seq 0, **same `startedAtEpochMs`**; else seq + 1. `newSessionId` (line 32) is a non-zero UInt32 from `SecureRandom` | **The seq-65535 rotation already exists** (D11). Tests: `SosReducerTest.heartbeatAt65535RotatesSession` (line 226), `profileChangedAt65535RotatesSession` (line 235), `SosRestoreTest.sosActiveRestoreAt65535RotatesSession` (line 135). OSP-88 adds nothing here |
| `sos/standby/SosRestore.kt:77–93` | SosActive restore: same sid, `seq + 1` (D7), persisted before `BroadcastStart(next)`; rejects out-of-range sid or seq (line 84) | After process death OSP-88 receives `start()` with a new seq. The old process's set is gone [verify §7.2 step 9] |
| `sos/SosEvent.kt` (Kerem; `Heartbeat` added by Eren, D9) | `Heartbeat` (line 45), `AdvertisingStarted` (line 51), `AdvertisingFailed(error)` (line 54) | The events OSP-88 sends. **Names differ from the brief and README** ("BroadcastStarted/Failed"); the code is followed (§10 C1) |
| `sos/SosState.kt` (Kerem) | `SosActive(sessionId: Long, seq: Int, startedAtEpochMs: Long, advertisingError: AdvertisingError? = null)`; `AdvertisingError { BLUETOOTH_OFF, PERMISSION_MISSING, NOT_SUPPORTED, DATA_TOO_LARGE, TOO_MANY_ADVERTISERS, INTERNAL_ERROR }` | Enough for every mapping in §4.6.3; unchanged |
| `sos/SosController.kt` (Kerem) | `send()` is "non-blocking, safe from any thread" | Callback path for OSP-88's events |
| `sos/service/VictimSosService.kt` | FGS `connectedDevice` host; KDoc lines 44–45 `TODO(#9)` (Eren's lines in a file Kerem created) | Only the TODO comment, if approved (§6.3) |
| `protocol/SosPacket.kt`, `SosCodec.kt`, `SosProtocol.kt` (Kerem) | `SosPacket` with `require` ranges; `encodeManufacturerData()` = "CN" + 18 (line 55); bytes 15–17 come from `HealthInfo` (lines 43–47); `HealthInfo.NONE` gives 00 00 00 | Used as is |
| `app/src/test/.../protocol/AdvertisementBudgetTest.kt` (Kerem) | Asserts `TOTAL_ADV_BYTES = 3 (Flags) + 4 + 2 + 18 = 27 ≤ 31` and parses `02 01 06 17 FF FF FF …` | The 27-byte figure is the upper bound. For a non-connectable set the Flags AD is believed to be absent (24 bytes) **[verify]** (§4.1.3) |
| `readiness/system/AndroidReadinessProbe.kt:148` (Eren, OSP-86) | `private fun radioState(adapter)`: `STATE_ON/OFF/TURNING_ON/TURNING_OFF` → `RadioState` | K5 reuse: the `when` is extracted into one shared function (§4.6.1) |
| `ui/readiness/ReadinessScreen.kt` (Eren, OSP-86) | Screen-scoped `ACTION_STATE_CHANGED` receiver, registered with `ContextCompat.registerReceiver(…, RECEIVER_NOT_EXPORTED)` | The registration pattern is reused. The file is unchanged |
| `ui/sos/SosScreens.kt:145` (Cansu) | `broadcastOn = advertisingError == null` | The user sees OSP-88's errors here. Unchanged |
| `AndroidManifest.xml` | `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT`, legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` (maxSdk 30), FGS `connectedDevice`; `allowBackup="false"`; `data_extraction_rules.xml` excludes the `file` domain | No change needed; the log file never leaves the phone by backup |
| `app/build.gradle.kts` | `unitTests.isReturnDefaultValues = false`; test deps JUnit 4 + `kotlinx-coroutines-test`; `kotlinx-serialization-json` is `implementation`; no Robolectric, no Mockito | JVM tests use fakes and virtual time only (§7.1) |
| `origin/OSP-91` (Cansu, unmerged) | `VictimProfileStore { suspend fun read(): VictimProfile? }`; `VictimProfile.headcount`, `toHealthInfo()` (consent-off fields → null); `VictimProfileViewModel` launches `store.write()` and then sends `ProfileChanged` **without waiting** | Shapes the K3 port (§4.5.3). The ordering is a follow-up for Cansu (§10 C9) |

### 2.2 Requirement map
| # | Requirement ([J88] unless noted) | Satisfied by | Proved by |
|---|---|---|---|
| R1 | AdvertisingSet, API 26+, legacy, connectable = false | `AndroidBleAdvertiser.start()` parameters (§4.1.1) | `BleSosBroadcasterTest.startRequestsLegacyNonConnectableSet` (fake records params); device step 1 (`dumpsys`) |
| R2 | 0xFFFF + "CN" manufacturer data from the shared #1 encoder | `PacketBuilder` → `SosCodec.encodeManufacturerData` | `PacketBuilderTest.manufacturerDataIsCnPlus18`; existing `AdvertisementBudgetTest` |
| R3 | `setIncludeDeviceName(false)`, `setIncludeTxPowerLevel(false)`; ≤ 27/31 bytes | `AndroidBleAdvertiser.advertiseData()` (§4.1.2–4.1.3) | Code review + `AdvertisementBudgetTest` (27 upper bound); on-air size **[verify]** step 12/13 |
| R4 | Update in place via `setAdvertisingData()`, no stop/start cycling (K1) | §4.1.4 | `updateUsesSetAdvertisingDataOnSameSet`, `phaseChangeDisablesSetsParamsEnablesSameSet` |
| R5 | Non-zero 32-bit `SecureRandom` sessionId, fresh per activation | Already in #4: `SeqPolicy.newSessionId`, `SosReducer.activate` (D10) | Existing `SosReducerTest`; `startBroadcastsTheGivenSessionId` |
| R6 | Unrounded `batteryPct` from `BatteryManager` | `AndroidBatteryReader` (§4.5.2) | `PacketBuilderTest.batteryIsCopiedUnrounded`; device step 1 (log `bat`) |
| R7 | Update at once on headcount/consent/profile change | #6 sends `ProfileChanged` → #4 seq + 1 → `update()` → in place | `updateUsesSetAdvertisingDataOnSameSet`; K3 follow-up for the real profile |
| R8 | 5-min heartbeat via the #4 seq increment | `HeartbeatTimer` in the broadcaster sends `SosEvent.Heartbeat` (§4.3) | `heartbeatFiresFiveMinutesAfterLastSeqChange`, `heartbeatResetsOnProfileUpdate`; device step 7 |
| R9 | Rotate sessionId when seq reaches 65535 | Already in #4: `SeqPolicy.kt:17–22` (D11); OSP-88 applies the new sid in place | Existing tests (§2.1); `rotationIsAppliedInPlaceAndKeepsPhase` |
| R10 | First 10 min LOW_LATENCY, then BALANCED, ≤ 30 % LOW_POWER (FR-V-12, K2) | `IntervalPolicy` (§4.2) | `IntervalPolicyTest` (table); `phaseSwitchesToBalancedAtTenMinutes`; device steps 4–5 |
| R11 | BT off / `ADVERTISE_FAILED_*` → `advertisingError`; auto-resume when BT returns (K5) | §4.6 | `btOffSendsBluetoothOffAndLogsInterrupted`, `btOnCreatesNewSetWithSameSessionAndSeq`, `RetryPolicyTest` (error table), `transientRetriesAt5s15s60sThenOnHeartbeat`, `errorReassertedOnHeartbeatWhileOffAir`; device steps 8–10 |
| R12 | Timestamped start/update/interruption log, no health bits (FR-V-13, K4) | `BroadcastLog` + `JsonlBroadcastLogWriter` (§4.7) | `BroadcastLogTest` (schema, de-dup, `logNeverContainsHealthData`), `JsonlBroadcastLogWriterTest` (rotation, torn line); device step 11 |
| R13 | AC-01: start ≤ 5 s after activation, stop ≤ 5 s after "I am safe"/Cancel | §4.8 | `startEnqueuesWithoutBlocking`; device steps 2–3 (logcat gaps) |
| R14 | AC-21/AC-27: unconsented/withdrawn health = 0x00 in 100 % of later packets | `HealthInfo` from the K3 port; fail-closed to `HealthInfo.NONE`; frozen bytes per (sid, seq) | `PacketBuilderTest.noProfileGivesZeroHealthBytes`, `withdrawnConsentZeroesNextPacket`, `BleSosBroadcasterTest.inputsFailureFailsClosed` |
| R15 | Unit tests for the interval policy, heartbeat timing and logger | §7.1 | — |
| R16 | Live 2-phone decode on Ömer Faruk's phone (#10) | **Not in this delivery** (K8) | Reported as open. Optional single-phone + nRF Connect check: step 12 |

---

## 3. Architecture

### 3.1 Components
```
sos/broadcast/                         (pure Kotlin, no android.* imports — BroadcastPurityTest)
  BleSosBroadcaster.kt                 SosBroadcaster impl: single-writer actor; owns the set life cycle, heartbeat,
                                       phase timer, retry ladder, BT reaction, packet cache, log calls
  BroadcastPorts.kt                    BleAdvertiserPort, BleCallbacks, BluetoothStateSource, BatteryReader,
                                       PacketInputsSource, PacketInputs, AdvParams, BleStatus, BroadcastWakeLock (R1 b)
  LegacyAdvertisement.kt               pure set/data spec applied 1:1 by the adapter + own 31-byte size check (R4, R11)
  IntervalPolicy.kt                    AdvPhase, IntervalPolicy.decide(...)                 (K2)
  RetryPolicy.kt                       ErrorClass, RetryPolicy.classify(...), ladder delays  (K5)
  PacketBuilder.kt                     build(active, inputs, batteryPct, nowWallMs): SosPacket + bytes
  BroadcastLog.kt                      BroadcastLogEvent, BroadcastLogRecord, BroadcastLog (typed API, de-dup)
  JsonlBroadcastLogWriter.kt           java.io file writer: append, 1 MiB cap, rotation to .1 (K4)
sos/broadcast/system/                  (thin Android adapters; their pure rules are JVM-tested, R11)
  AndroidBleAdvertiser.kt              BluetoothLeAdvertiser/AdvertisingSet wrapper; one AdvertisingSetCallback per set,
                                       delivered on a dedicated HandlerThread (R13)
  BleAdvertiserRules.kt                startPreflight (Q5 + permission order), bleFailureOf, GenerationTable (R11)
  AndroidBroadcastWakeLock.kt          PARTIAL_WAKE_LOCK "connect:sos-broadcast", timed ≤ 10 s, not ref-counted (R1 b)
  AndroidBluetoothStateSource.kt       ACTION_STATE_CHANGED receiver, registered only while observed (K5)
  AndroidBatteryReader.kt              BatteryManager.BATTERY_PROPERTY_CAPACITY + sticky ACTION_BATTERY_CHANGED fallback
readiness/system/BluetoothRadioStates.kt  radioStateOf(adapterState: Int): RadioState   (shared by probe and receiver)
sos/standby/StandbyModule.kt          wiring: builds the broadcaster, passes it to the controller, then attach()
```
`LoggingSosBroadcaster.kt` is deleted.

### 3.2 Who owns what
| Concern | Owner | Note |
|---|---|---|
| SOS state, sessionId, seq, `startedAtEpochMs`, rotation at 65535 | #4 controller (D1, D10, D11) | OSP-88 only reads `SosActive` |
| When to start, update or stop the radio | #4, through `SosBroadcaster` calls only | OSP-88 never collects `sosController.state` [87R §7 L4] |
| Heartbeat timing (5 min) | **OSP-88 broadcaster** | It sends `SosEvent.Heartbeat`; the increment is #4's (D9) |
| Interval phase, battery sampling, TX power | OSP-88 broadcaster | Not persisted; derived again after a restore (§4.2.3) |
| Packet bytes for a given (sid, seq) | OSP-88 broadcaster | Built once and cached (§4.5.4) |
| `advertisingError` | Shared: OSP-88 via `AdvertisingStarted/Failed`; #4 via D8 `PERMISSION_MISSING` | See §4.6.5 and Q2 |
| BT state receiver lifetime | OSP-88 broadcaster (K5 "inside the broadcaster") | The receiver *class* is in `system/`; the broadcaster opens and closes it |
| Broadcast log file | OSP-88 | `filesDir/broadcast_log.jsonl` (+ `.1`) |
| Headcount + health | #6 / OSP-91 profile, read through the K3 port | "No profile" source until wired |

### 3.3 Threading and coroutine model (consistent with [87D §3.3])
- **Broadcaster actor.**
  - `start/update/stop` only do `commands.trySend(Cmd.…)` on an unlimited `Channel` and return at once. They are
    O(1), never block, and never call the controller.
  - One actor coroutine processes all commands in order on its own scope,
    `CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))`. This is separate from the
    controller's view, so neither actor can stall the other.
  - Every Android callback is turned into a command: `AdvertisingSetCallback` methods, the BT receiver and timer
    expiry. The actor is the **only** code that touches broadcaster state, so it needs no locks.
- **Android callbacks.**
  - `startAdvertisingSet(…, callback, handler)` is called with a `Handler` on a dedicated, process-lifetime
    `HandlerThread("connect-ble-callbacks")` (review R13), so a main-thread stall longer than 5 s cannot make the
    op watchdog tear down a set that actually succeeded. Each callback only does `trySend` (§6.1). The `Handler`
    overload exists [api37]; `AdvertisingSet` is documented as API 26, and `lintDebug` NewApi confirms it.
  - History. This note first said `handler = null`. An explicit null `Handler` is wrong: the platform posts every
    callback to the given handler, so none would arrive **[unverified: AOSP source from memory]**. At 88.7 the
    implementer therefore used the Handler-less overload `startAdvertisingSet(…, duration, maxEvents, callback)`
    (exists since API 26, checked in `api-versions.xml`), which delivers on the main looper; the reviewer accepted
    that deviation. R13 then replaced it with the `Handler` overload on the dedicated thread. Never pass null.
- **Timers.**
  - Heartbeat, phase switch, retry ladder and the op watchdog are child jobs of the actor scope.
  - Each is an `elapsedRealtime` ticker: `while (now < due) delay(min(due - now, TICK_MS = 10_000))`, then
    `trySend(Cmd.TimerFired(kind, generation))`, the same pattern as the OSP-87 countdown.
  - Why a ticker: coroutine `delay` is understood not to advance while the CPU is suspended [87D §3.3, verify].
    A waiting timer never holds a wake lock (D18, Q3 a), so the ticker bounds lateness to the next CPU wake
    (§9, Q3).
  - **Q3 follow-up (§12.5).** The heartbeat and phase timers are also backed by one inexact allow-while-idle alarm
    at the earlier of their due times; whichever wakes first fires the timer (the token drops the second). The
    retry ladder, the op watchdog and the stop-confirm wait have no alarm.
- **Wake locks (§12.4 R1).**
  - Countdown expiry: the countdown lock (remaining + 15 s, D18) is **kept** until the controller receives the first
    `AdvertisingStarted`/`AdvertisingFailed`, or the state leaves SosActive (R1 a).
  - Broadcaster: `BroadcastWakeLock` is acquired when the actor starts handling a command and is kept only while an
    Android operation waits for its callback (`Starting`, or an `Op`: data, disable, params, enable). Each new
    operation re-acquires it (timeout renewed, ≤ 10 s per acquire; the op watchdog is 5 s). It is released when the
    set is Live with nothing pending, or there is no set (success, failure, watchdog, stale callback, BT off, stop).
    One rule in a `finally` of the command handler, so no exit path can leak it (R1 b).
  - Heartbeat hop (re-review F1): when `onTimer(HEARTBEAT)` sends `SosEvent.Heartbeat`, the broadcaster renews its
    lock and keeps it while it waits for the controller's `Update(heartbeat = true)`, even with no operation in
    flight. The wait ends on that update (whose own operation is then covered by the rule above), on `Stop`, or
    when the session ends. If no update comes, the timed acquire (10 s) lets Android drop the lock; the next
    command sees that `WAKE_LOCK_MS` has passed, clears the wait, treats the lock as released and acquires again.
- **I/O.**
  - The log writer runs on `Dispatchers.IO.limitedParallelism(1)`, fed by its own `Channel(capacity = 256,
    onBufferOverflow = DROP_OLDEST)`. The actor never waits for disk.
  - The K3 port `current()` is `suspend`. The actor awaits it with `withTimeoutOrNull(1_000)` (§4.5.3).
  - Battery reads are a single binder call (`getIntProperty`) and are done on the actor thread.
- **Generation token.**
  - Every set gets an `Int` generation, which the actor increments on each create.
  - Callbacks and timers carry their generation. Stale ones are dropped (§4.6.4).

### 3.4 Result flow without a call cycle or lock-order problem
```
controller actor ──runEffects──► broadcaster.start/update/stop()   = trySend only, returns immediately
broadcaster actor ──sink──────► controller.send(AdvertisingStarted | AdvertisingFailed(e) | Heartbeat)
                                                                   = Channel.trySend only (SosController KDoc)
```
- There is no synchronous re-entry. When the broadcaster runs, the controller turn that called it has already
  finished.
- Neither side holds a lock while it calls the other. The controller has no locks (single-writer actor), and the
  broadcaster has none.
- The event order is defined by the two channels. One example: `AdvertisingFailed(BLUETOOTH_OFF)` sent before
  `stop()` is processed can arrive after `StopSos`. The reducer ignores `Advertising*` outside SosActive
  (`SosReducer.kt:66–75`), so a late event is harmless.
- **Event volume.**
  - `AdvertisingStarted` is sent once each time a set goes on air (first start, resume, or recreate after an
    error), not on every update.
  - `AdvertisingFailed(e)` is sent after **every** failed attempt or interruption. `StateFlow` drops equal values.
  - **Error re-assert rule.** While no set is on air, every heartbeat-caused `update()` re-sends
    `AdvertisingFailed(currentError)`, whatever the error class, even when no attempt is made (`BLUETOOTH_OFF`,
    permanent). Reason: #4 can overwrite or clear the error in between. D8 `hostFailed` sets `PERMISSION_MISSING`,
    and `hostStarted` clears it (`SosReducer.kt:102, 113–115`). Without the rule, the SOS screen could show the
    broadcast as on (`SosScreens.kt:145`) while nothing is on air, until the next radio event. With it, the screen is
    correct again within one heartbeat. Test: `errorReassertedOnHeartbeatWhileOffAir`.

### 3.5 Wiring and the start-before-attach case
- **The problem.** `StandbySosController.init` launches its actor at once, and a SosActive restore runs
  `BroadcastStart` in that actor (`SosRestore.kt:89`). This can happen **before** `StandbyModule.createController`
  has a controller reference to give the broadcaster as its event sink.
- **The rule.**
  1. `StandbyModule` builds `BleSosBroadcaster(…)` without a sink and passes it to `StandbySosController(…,
     broadcaster = it, …)`.
  2. It then calls `broadcaster.attach(controller::send)`.
  3. `attach` starts the broadcaster's actor loop. Until then, `start/update/stop` commands wait in the channel, and
     no timer, callback or event exists.
  4. `attach` is idempotent; a second call is ignored.
- **Effect on AC-01.** The delay is the time from the controller's construction to the end of `createController`.
  That is microseconds, with no I/O in between.
- `createController`'s **signature is unchanged**, so `AppContainer.kt` is untouched (§6.3).

### 3.6 Broadcaster internal model
```kotlin
// Actor-private; never shared.
sealed interface Session {
    data object Idle : Session
    data class Active(
        val startedAtEpochMs: Long,          // session key for the phase anchor (survives rotation)
        val anchorElapsedMs: Long,           // elapsedRealtime that corresponds to startedAtEpochMs (§4.2.3)
        val current: SosState.SosActive,     // last (sid, seq) received from #4
        val bytes: ByteArray,                // frozen manufacturer data for current (sid, seq) (§4.5.4)
        val phase: AdvPhase, val lowBatteryLatched: Boolean,
        val radio: RadioState,               // last known (receiver + initial read)
        val set: SetState,                   // None | Starting(gen) | Live(gen) | Changing(gen, step) | Stopping(gen)
        val error: AdvertisingError?, val errorClass: ErrorClass?, val ladderStep: Int,
        val pendingData: Boolean,            // a newer payload waits for the current op to finish
        val pendingPhase: AdvPhase?,         // a phase change waits for the current op to finish
    ) : Session
}
```
- At most **one** Android operation is in flight per set, and the next starts only after its callback arrives.
  An op is one of: start, setData, the 3-step phase change, or stop.
- A newer payload or phase that arrives meanwhile is coalesced: the latest wins.
- **Op watchdog:** if a callback has not arrived 5 s after the op was issued → `INTERNAL_ERROR` path (§4.6.3).

---

## 4. Behaviour

### 4.1 K1: the advertising set, in-place updates and the byte budget

#### 4.1.1 Set parameters (`AdvertisingSetParameters.Builder`)
| Setter | Value | Why |
|---|---|---|
| `setLegacyMode(true)` | legacy PDU | [J88]; all scanners (including #10 and pre-BT5 phones) see it |
| `setConnectable(false)` | ADV_NONCONN_IND | [J88]; no GATT, no pairing surface |
| `setScannable(false)` | no scan response | Nothing to send in a scan response |
| `setInterval(phase.interval)` | 160 / 400 / 1600 (§4.2.1) | K2 |
| `setTxPowerLevel(TX_POWER_HIGH = 1)` | 1 dBm | Range matters most for rescue. **Q1** |
| `setIncludeTxPower(false)` | — | Not in the advertisement (the default; set explicitly) |
| `setDiscoverable(…)` | **not called** | Exists in API 37 [api37]; it is a newer addition (believed API 34), so `lintDebug` NewApi would flag it on minSdk 26. For a non-connectable set it is believed to have no effect **[verify]** |
| primary/secondary PHY, `setAnonymous` | not called | Not allowed or meaningless for legacy PDUs |

`startAdvertisingSet(params, data, scanResponse = null, periodicParameters = null, periodicData = null,
duration = 0, maxExtendedAdvertisingEvents = 0, callback, handler)` [api37 overload with `int, int`], where
`handler` is a `Handler` on the adapter's own `HandlerThread` (R13; never null, see §3.3 for the 88.7 Handler-less
step). Duration 0 means no timeout. The builder values come from the pure `LegacyAdvertisement.parameters()` /
`data()` spec and are applied field by field (JVM-tested, R11).

#### 4.1.2 Advertise data (`AdvertiseData.Builder`)
`addManufacturerData(SosProtocol.COMPANY_ID /* 0xFFFF */, bytes /* "CN" + 18 */)`, `setIncludeDeviceName(false)`,
`setIncludeTxPowerLevel(false)`. Nothing else: no service UUIDs and no service data.

#### 4.1.3 Byte budget
- Manufacturer AD = length (1) + type 0xFF (1) + company id (2) + "CN" (2) + payload (18) = **24 bytes**.
- `AdvertisementBudgetTest` adds the 3-byte Flags AD (`02 01 06`) and asserts **27 ≤ 31**
  (`SosProtocol.TOTAL_ADV_BYTES`). It models a set where the stack adds Flags.
- **Flags for a non-connectable legacy set.** The AOSP stack is believed to add Flags only for connectable (and,
  on API 34+, discoverable) sets. Our set would then be **24 bytes on air**, with no `02 01 06`.
- This was **not** verified on disk, because the SDK sources are not installed. It is tagged **[verify]** and is
  settled by §7.2 step 12 (nRF Connect raw data, optional) or step 13 (HCI snoop, optional).
- Either way the frame fits: 24 or 27 ≤ 31. The design therefore claims "**≤ 27 of 31 bytes**", as [J88] asks.
  `AdvertisementBudgetTest` stays unchanged as the upper bound (§10 C5).
- **Own size check (R4).** Before any Android call the broadcaster checks `LegacyAdvertisement.fits(bytes)`:
  manufacturer AD header (4) + data ≤ 31. Flags are **not** counted (counting them could wrongly produce a
  permanent error). Over 31 → `DATA_TOO_LARGE`, permanent, no Android call. With 24 bytes this cannot happen.
- Android's own `IllegalArgumentException` (its legacy size check, but also "callback already associated" or an
  OEM parameter rejection) is **transient** `INTERNAL_ERROR` (§4.6.3, R4).

#### 4.1.4 Update rules
| Trigger | Android calls (same set) | Notes |
|---|---|---|
| `update(active)` with a new (sid, seq) and the set Live | `set.setAdvertisingData(data(newBytes))` → wait `onAdvertisingDataSet(status)` | No disable or enable. A sid change (rotation at 65535) uses the same path |
| Phase change while Live | `enableAdvertising(false, 0, 0)` → `onAdvertisingEnabled(false, s)` → `setAdvertisingParameters(params(newPhase))` → `onAdvertisingParametersUpdated(s)` → `enableAdvertising(true, 0, 0)` → `onAdvertisingEnabled(true, s)` | K1. The off-air gap is the time between the two enable callbacks: logged, **[verify]** size (expected tens of ms), §7.2 step 4 |
| Phase change and new data together | phase change first, then `setAdvertisingData` | Keeps one op at a time |
| `update()` while Starting/Changing | stored as `pendingData`; applied when the op completes | Latest wins |
| `update()` while no set (BT off, waiting for retry) | bytes rebuilt and cached for the new (sid, seq); **no** radio call, except that a heartbeat-caused update is the K5 retry point (§4.6.2) | |
| Any op returns non-success, or the watchdog fires | §4.6.3. The set is torn down and a **new set** is created by the retry path | The only case where stop/start happens: error recovery, not routine updates |

### 4.2 K2: adaptive interval policy

#### 4.2.1 Phase → Android constants [api37]
| Jira / FR-V-12 name | `AdvPhase` | `AdvertisingSetParameters` constant | Units of 0.625 ms | Interval |
|---|---|---|---|---|
| LOW_LATENCY (~100 ms) | `LOW_LATENCY` | `INTERVAL_LOW` = 160 | 160 | 100 ms |
| BALANCED (~250 ms) | `BALANCED` | `INTERVAL_MEDIUM` = 400 | 400 | 250 ms |
| LOW_POWER (~1 s) | `LOW_POWER` | `INTERVAL_HIGH` = 1600 | 1600 | 1000 ms |

- The Jira names come from the old `AdvertiseSettings.ADVERTISE_MODE_*` API. In `AdvertisingSetParameters` the
  naming is inverted: `INTERVAL_HIGH` is the **slow** one.
- `IntervalPolicyTest` checks the three numbers against the `android.jar` constants. Kotlin inlines these
  `static final int` values, so this works with `isReturnDefaultValues = false`.

#### 4.2.2 Decision rules (`IntervalPolicy.decide(sinceStartMs, batteryPct: Int?, latchedLow: Boolean)`)
1. **Battery low.** `batteryPct != null && batteryPct <= 30` → `LOW_POWER`, latch = true (K2, even in the first
   10 min).
2. **Hysteresis.** `latchedLow && (batteryPct == null || batteryPct <= 35)` → `LOW_POWER`, latch stays true. The
   phase leaves LOW_POWER only when a reading is **> 35**.
3. **Time phase.** Otherwise latch = false, and `sinceStartMs < 600_000` → `LOW_LATENCY`, else `BALANCED`. The
   boundary is exact: at 600 000 ms it is BALANCED.
4. **Unknown battery** (`null`, §4.5.2) never *enters* LOW_POWER; rule 2 keeps an existing latch.

#### 4.2.3 Clocks, restore and reboot
- **Phase clock.**
  - `sinceStart = nowElapsed − anchorElapsedMs`.
  - On `start()` the anchor is set to `nowElapsed − max(0, nowWall − startedAtEpochMs)`. The wall-clock delta is
    used once, to place the anchor, and is clamped at 0.
  - After that only `elapsedRealtime` advances the phase, so a manual clock change during the SOS does not move it.
- **Why the wall clock at start.** `startedAtEpochMs` is the only start time that survives process death and reboot
  (`SosActive` contract, [87D §5.4]). `elapsedRealtime` is per-boot and is not persisted. OSP-87 restores SosActive
  with the same `startedAtEpochMs` (`SosRestore.kt:78–81`).
- **Rotation** at 65535 arrives as `update()` with a new sid and the **same** `startedAtEpochMs`
  (`SeqPolicy.kt:19`). The anchor and phase are kept, and a rotation never resets the 10-min window.
- A `start()` with a **different** `startedAtEpochMs` is a new SOS: full reset.
- **Process death.** The restore calls `start()` in the new process. The anchor comes from the wall-clock delta, so
  an SOS that started 12 min ago resumes directly in BALANCED.
- **Reboot.** There is no boot restart (D6). When the process starts again by any path, the same rule applies.
  If the wall clock went backwards, the clamp gives `sinceStart = 0`, so 10 min of LOW_LATENCY. That is a safe
  error: more beacon, not less.
- **Latch after a restore** is not persisted. It starts false and rule 1 applies, so a restore at 31–35 % comes
  back in the time phase. It enters LOW_POWER only at ≤ 30 %. This is accepted: at most one extra
  LOW_POWER→time→LOW_POWER cycle per process death.
- **BT-on resume** (K5) uses the same anchor, so the phase comes from the elapsed time since SOS start.

#### 4.2.4 When the policy is evaluated and battery sampled
- **Evaluated** at:
  - `start()`;
  - every `update()`, heartbeat-caused ones included, so at least every 5 min;
  - the phase-switch timer at `anchor + 600 000 ms`, armed only while the phase is LOW_LATENCY;
  - BT-on resume;
  - a retry attempt.
- **Battery** is read once per evaluation with `BatteryReader.percent()`. There is no battery broadcast receiver.
  - Worst-case lag to reach LOW_POWER is one heartbeat (5 min) plus ticker lateness.
  - The 10-min timer does not need the battery: rule 1 is checked at every update anyway.
- A phase change is applied only when `decide()` returns a phase different from the live one. The log gets one
  `phase` record (§4.7).

### 4.3 Heartbeat
1. **Owner.** `BleSosBroadcaster` owns one heartbeat timer per Active session [87D §1.2; J88].
2. **Due time.** Armed at `nowElapsed + 300_000` on `start()` and **re-armed on every `update()`**. So the heartbeat
   fires 5 min after the **last** seq change: a profile change resets it, and no two seq bumps come seconds apart.
3. **On firing** (ticker reached the due time, or the §12.5 alarm woke the CPU after it):
   - send `SosEvent.Heartbeat` through the sink;
   - re-arm at `now + 300_000` at once, so a lost or ignored event cannot stop the cadence;
   - set `heartbeatOutstanding = (dueElapsed, firedElapsed)`.
   - The resulting `heartbeatUpdate()` re-arms it again and is logged with `hb: true` and
     `late = firedElapsed − dueElapsed` (§4.7). Only that update carries the label (R12): a `ProfileChanged` update
     that races it is logged `hb: false`.
4. **#4's part.** It increments seq (or rotates at 65535), persists (D3), then calls `heartbeatUpdate()` (D9;
   `SosEffect.BroadcastUpdate(heartbeat = true)`, R12).
5. **Independent of radio state.** The heartbeat keeps running while BT is off or a start is failing. Each
   heartbeat-caused `update()` is a K5 retry point for transient and permission errors (§4.6.2). The seq keeps
   increasing while nothing is on air. Receivers see a seq gap; #14 treats only a *repeated* (sid, seq) with
   different bytes as suspicious [87D §4.3].
6. **Restore.** `start()` in the new process arms a fresh 5-min heartbeat. The restore itself already bumped seq
   (D7), and the battery and duration in that packet are fresh.
7. **Stop.** `stop()` cancels the timer. A `Heartbeat` already sent after `StopSos` is ignored by the reducer
   outside SosActive.
8. **Doze / deep sleep.**
   - SosActive holds **no** long wake lock (D18: only Countdown). The FGS keeps the process alive, not the CPU
     awake. The only exceptions are the countdown lock until the first broadcast result and the broadcaster's
     ≤ 10 s lock while one Android operation is in flight (§3.3, R1); the heartbeat ticker itself never holds one.
   - The ticker fires at the first CPU wake after the due time. The BLE controller keeps advertising the frozen
     packet while the CPU sleeps **[verify]** (stack-level evidence in step 7: the same set, no error record
     through 30 min of forced deep idle; the radio was not scanned, K8).
   - Lateness is measured in §7.2 step 7 (`late` field). The fallback options are Q3.
   - **Q3 follow-up (user, 2026-12-07; §12.5).** Step 7 measured `late` up to 412 s, so the broadcaster now also
     sets one inexact `AlarmManager.setAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP)` alarm at
     `min(heartbeat due, phase due)`. When it is delivered, the broadcaster takes its ≤ 10 s lock and fires every
     timer that is due by `elapsedRealtime` exactly as the ticker would, then sets the alarm for the next due time.
     Android limits these alarms per app in Doze (docs: about once per 9 min, or "such as 15 minutes"
     **[verify on device]**), so in deep Doze the 5-min heartbeat becomes roughly a 9-min (or 15-min) cadence: the
     lateness is bounded by that limit instead of by the next unrelated CPU wake. Still no wake lock while waiting.
     *Correction 2026-12-07: device re-run, worst case 225 s late, no 9-min cadence (§12.5, "Device re-run").*
9. **Degraded packet.** If the K3 port timed out or failed for the current packet (§4.5.3), or the packet could not
   be built (R3), the next heartbeat is armed at `+30 s` instead of `+5 min` (the §12.5 alarm is set for it too;
   Android throttles it in Doze). The heartbeat is armed **before** the
   build (R2), so a build failure never leaves a session without a heartbeat. This gets a complete packet on air quickly without OSP-88 inventing a seq change:
   #4 still does the increment.

### 4.4 seq and sessionId (read-only for OSP-88)
- **Rotation exists.** `SeqPolicy.next` (`sos/standby/SeqPolicy.kt:17–22`): at `seq >= 65535` it returns a new
  `SecureRandom` non-zero sid with seq 0 and keeps `startedAtEpochMs`. The value 65535 itself is broadcast once
  (D11).
- **Reaching it.** At one heartbeat per 5 min, reaching 65535 takes about 227 days. In practice only a long run of
  profile changes could reach it. It is tested in #4 (§2.1).
- **OSP-88's part.**
  - It applies the new sid in place like any update (§4.1.4) and logs a `rotate` record.
  - It never generates or changes sid or seq.
  - "Fresh sessionId per activation" (AC) is `SosReducer.activate` (line 170).

### 4.5 Packet

#### 4.5.1 Field sources (`PacketBuilder.build`)
| `SosPacket` field | Source | Value / rule |
|---|---|---|
| `sessionId` | `active.sessionId` (#4) | 1..0xFFFFFFFF; guaranteed by #4 (`SosRestore.kt:84` rejects bad records) |
| `seqNum` | `active.seq` (#4) | 0..65535 |
| `ttl` / `hopCount` | defaults | `DEFAULT_TTL` = 5 / 0: the originator, never relayed |
| `headcount` | K3 port | 1..255; "no profile" = 1; clamped `coerceIn(1, 255)` |
| `batteryPct` | `BatteryReader.percent()` | §4.5.2 |
| `sosDurationMin` | `(nowWall − startedAtEpochMs) / 60_000` | `coerceIn(0, 65535)`. Wall clock by contract (C2 of OSP-87); a negative delta gives 0 |
| `baroPressureRaw` | constant | `BARO_NOT_AVAILABLE` (0xFFFF) |
| `activityState` | constant | `INCONCLUSIVE` |
| `baroCalibrated` | constant | false |
| `health` | K3 port | "no profile" = `HealthInfo.NONE` |
| `segIdx` / `segTotal` | constants | 0 / 1 (single packet) |
- Bytes = `SosCodec.encodeManufacturerData(packet)`: 20 bytes, "CN" + 18.
- `PacketBuilder` never lets a `SosPacket.require` throw. Every input is clamped first.
- If construction still throws (a programming error), the broadcaster logs `error`
  (`err = DATA_TOO_LARGE`, `op = build`), sends `AdvertisingFailed(DATA_TOO_LARGE)` and keeps the previous bytes on
  air, if any.

#### 4.5.2 Battery
- **Read order** in `AndroidBatteryReader.percent(): Int?`:
  1. `BatteryManager.getIntProperty(BATTERY_PROPERTY_CAPACITY)`; the constant is 4 [api37]. The value is used as is
     if it is in 0..100. "Unrounded" means it is not rounded to 5 % or 10 % steps.
  2. Otherwise (`Integer.MIN_VALUE`, 0 on some old HALs, or an exception), the sticky
     `registerReceiver(null, ACTION_BATTERY_CHANGED)`: `level * 100 / scale` when `scale > 0`.
  3. Otherwise `null`.
- **For the packet**, `null` → the last good value in this session, or **0** if there has never been one. See Q4: the
  protocol has no "unknown" value.
- **For the policy**, `null` stays unknown (§4.2.2 rule 4).
- **While charging** the value is simply reported. It can rise above 35 % and release the latch. This is correct:
  a charging phone can afford BALANCED.
- `adb shell dumpsys battery set level N` may change only the sticky intent and not `getIntProperty`
  **[verify, step 5]**.

#### 4.5.3 K3 packet-inputs port
```kotlin
data class PacketInputs(val headcount: Int, val health: HealthInfo) {
    companion object { val NO_PROFILE = PacketInputs(headcount = 1, health = HealthInfo.NONE) }
}
fun interface PacketInputsSource {
    /** Güncel profil girdileri; yoksa NO_PROFILE. Asla önbellekten eski sağlık verisi döndürmez. */
    suspend fun current(): PacketInputs
    companion object { val NO_PROFILE = PacketInputsSource { PacketInputs.NO_PROFILE } }
}
```
- **Today:** `StandbyModule` passes `PacketInputsSource.NO_PROFILE`. `createController` keeps its signature and
  `AppContainer` is unchanged.
- **Read rule.** The port is read for **every new (sid, seq)**: on `start()` and on every `update()`. It is never
  read for a re-send of cached bytes.
- **Fail-closed (AC-27).** A timeout (1 000 ms) or an exception gives:
  - `health = HealthInfo.NONE`, never the previous health;
  - `headcount` = the last value seen in this session, else 1. Headcount is not health data, and under-reporting
    people is worse than repeating a known count;
  - the degraded-heartbeat rule (§4.3 item 9).
- **K3 follow-up wiring (after OSP-91 merges; not done now).** The port is backed by Cansu's store:
  `PacketInputsSource { store.read()?.let { PacketInputs(it.headcount, it.toHealthInfo()) } ?: PacketInputs.NO_PROFILE }`.
  - This is one expression in `StandbyModule`, plus the store reaching `createController`. That is one new
    parameter with a `NO_PROFILE` default, and the existing `AppContainer` line 180 call passes
    `victimProfileStore`. It must be re-checked then (K3).
- **Known race for that follow-up (§10 C9).** On `origin/OSP-91`, `VictimProfileViewModel` launches `store.write()`
  and sends `ProfileChanged` at once, without waiting.
  - The seq + 1 → `update()` → `store.read()` chain can therefore read the profile **before** a consent withdrawal
    is written. The old health bits would then stay on air under the new seq for up to 5 min.
  - That breaks AC-27 "100 % of subsequent packets". The fix belongs in Cansu's ViewModel: send after the write
    completes. It must be agreed before the K3 wiring.

#### 4.5.4 Frozen bytes per (sid, seq)
- **Build once.** The bytes are built **once** per (sid, seq), when `start()` or `update()` delivers it, and kept in
  `Active.bytes`.
- **Every re-send uses the cached bytes:**
  - BT-on resume;
  - transient-error retry;
  - recreate after a failed op;
  - phase change.
  Nothing is rebuilt with a fresher battery or duration under the same (sid, seq).
- **Why.** The same (sid, seq) must never go on air with different content: #14 marks that as `suspicious_flag`
  [87D §4.3]. Test: `resumeAfterBtOnReusesCachedBytes`.
- **Process death.** The cache does not survive it, and does not need to: the restore always bumps seq (D7) before
  `start()`.

#### 4.5.5 Why unconsented fields are 0x00 (AC-21, AC-27)
- **Absent fields.** `HealthInfo` fields are nullable, and `null` means "no consent". `consentMask` is derived from
  non-null fields (`SosPacket.kt` `HealthInfo.consentMask`).
- **Codec.** `SosCodec.encodePayload` writes `out[15] = consentMask`. Bytes 16 and 17 use `?: 0` for every null field
  (`SosCodec.kt:43–47`), so an absent field is 0 bits by construction.
- **No profile.** `HealthInfo.NONE` gives `00 00 00`.
- **Withdrawal.** OSP-91's `withdrawConsents()` → all fields null → `ProfileChanged` → seq + 1 → new bytes with
  `00 00 00`.
- **Cache safety.** Because of §4.5.4 and the fail-closed rule, no cached or fallback path re-uses old health
  bytes under a new seq.
- **Remaining gap.** The old packet stays on air between the withdrawal and the in-place `setAdvertisingData`
  completing: milliseconds, plus the C9 race above.

### 4.6 K5: Bluetooth state, errors and retry

#### 4.6.1 Receiver (SosActive only)
- **Registration.** `AndroidBluetoothStateSource.observe(listener): AutoCloseable` registers a
  `BroadcastReceiver` for `BluetoothAdapter.ACTION_STATE_CHANGED`. It uses
  `ContextCompat.registerReceiver(appContext, r, filter, RECEIVER_NOT_EXPORTED)`, the same call as
  `ReadinessScreen`. On the S24+ that registration does receive `ACTION_STATE_CHANGED` (`docs/osp-86-report.md`
  line 168, device step 4: PASS). For the broadcaster it is re-checked in §7.2 step 8, where a failure shows as no
  `interrupted` record.
- **Payload.** `onReceive` reads `EXTRA_STATE` and calls `listener(radioStateOf(state))`.
- **Lifetime.**
  - Opened by the broadcaster on `start()` (Idle → Active) and closed on `stop()`. It is never open in
    Off/Standby/Countdown (K5).
  - After opening, the broadcaster reads the current state once with `BluetoothStateSource.current()`.
    `ACTION_STATE_CHANGED` is not sticky.
- **Shared STATE_* mapping (no copy).**
  - New file `readiness/system/BluetoothRadioStates.kt`:
    `internal fun radioStateOf(adapterState: Int): RadioState`, a `when` over `STATE_ON/OFF/TURNING_ON/TURNING_OFF`
    with `else → UNKNOWN`.
  - `AndroidReadinessProbe.radioState(adapter)` (line 148) becomes `try { radioStateOf(adapter.state) } catch … UNKNOWN`.
  - Both files are Eren's (OSP-86). The constants are inlined, so the function is JVM-testable.
- **Permission.** On Android 12+, receiving `ACTION_STATE_CHANGED` needs `BLUETOOTH_CONNECT`. It is declared, and it
  is a `USER_START` precondition. If it is missing, registration still succeeds but nothing is delivered
  **[verify]**. The initial `current()` read and the K5 heartbeat retry cover that case.

#### 4.6.2 Radio state reactions
| Radio event (Active session) | Action |
|---|---|
| `TURNING_OFF` or `OFF` | Mark the set dead: best-effort `stopAdvertisingSet(cb)` in `try/catch` (it may throw when off), drop the references, bump the generation, cancel the retry ladder and op watchdog. Send `AdvertisingFailed(BLUETOOTH_OFF)`. Log `interrupted` (`err: BLUETOOTH_OFF`). Heartbeat keeps running (§4.3 item 5) |
| `TURNING_ON` | Nothing |
| `ON` (after interruption or at start) | New set with the **cached bytes** (§4.5.4), the **same sid and seq**, and the phase from `decide(nowElapsed − anchor, battery, latch)`. On success: `AdvertisingStarted` + log `resumed` (or `on_air` for the first start). On failure: §4.6.3 with the ladder reset to step 1 |
| `ON` while Live | Nothing (duplicate broadcast) |
| `NO_ADAPTER` / `UNKNOWN` | Treated as not ON. No action until ON is seen |

- **`start()` while radio ≠ ON:** cache the bytes, send `AdvertisingFailed(BLUETOOTH_OFF)`, log `interrupted`, wait
  for ON.
- **Heartbeat while radio ≠ ON:** no radio call, because ON triggers the attempt. The `update` record is logged
  with `air: false`.

#### 4.6.3 Error mapping (every failure source)
| Source | Condition [api37 values] | `AdvertisingError` | Class |
|---|---|---|---|
| Packet build (broadcaster) | our size check: manufacturer AD (4 + data) > 31 bytes | `DATA_TOO_LARGE` | permanent (R4); no Android call; the set is torn down |
| Packet build (broadcaster) | any exception from `PacketBuilder`/`SosCodec` (programming error) | `INTERNAL_ERROR` event, only if no other error is shown; JSONL `error` `op:build` | not stored as the session error, no ladder; old bytes stay; the 30 s heartbeat rebuilds with a new seq; the next successful data op sends `AdvertisingStarted` (R3) |
| Before the call | `BluetoothManager.adapter == null` (no Bluetooth hardware) | `NOT_SUPPORTED` | permanent |
| Before the call | radio ≠ ON (`OFF`/`TURNING_*`); a radio read that fails (`UNKNOWN`) still attempts and the adapter decides (R5) | `BLUETOOTH_OFF` | wait for ON |
| Before the call | API ≥ 31 and `BLUETOOTH_ADVERTISE` not granted (`checkSelfPermission`) | `PERMISSION_MISSING` | permission |
| Before the call | `adapter.bluetoothLeAdvertiser == null` while radio ON; the radio is read again first, as in `AndroidReadinessProbe.kt:128–137` | `INTERNAL_ERROR` (Q5, §12.3); if the second read is not ON → `BLUETOOTH_OFF` | transient / wait |
| Synchronous throw from any SDK call | `SecurityException` | `PERMISSION_MISSING` | permission |
| Synchronous throw | `IllegalArgumentException` from `startAdvertisingSet`, `setAdvertisingData`, `setAdvertisingParameters` or enable (size, "callback already associated", OEM parameter rejection) | `INTERNAL_ERROR` | transient (R4) |
| Synchronous throw | `IllegalStateException` (adapter not on) | `BLUETOOTH_OFF`; `INTERNAL_ERROR` if the radio re-reads ON (R5) | wait for ON / transient |
| Synchronous throw | any other `RuntimeException` | `INTERNAL_ERROR` | transient |
| `onAdvertisingSetStarted(set, tx, status)` | `ADVERTISE_SUCCESS` (0) | — (send `AdvertisingStarted`) | — |
| same / `onAdvertisingDataSet` / `onAdvertisingParametersUpdated` / `onAdvertisingEnabled` status | `ADVERTISE_FAILED_DATA_TOO_LARGE` (1) | `DATA_TOO_LARGE` | permanent |
| same | `ADVERTISE_FAILED_TOO_MANY_ADVERTISERS` (2) | `TOO_MANY_ADVERTISERS` | transient |
| same | `ADVERTISE_FAILED_ALREADY_STARTED` (3); there is no `AdvertisingError` for it | `INTERNAL_ERROR` | transient; the retry uses a **new** callback object after `stopAdvertisingSet(old)` |
| same | `ADVERTISE_FAILED_INTERNAL_ERROR` (4) | `INTERNAL_ERROR` | transient |
| same | `ADVERTISE_FAILED_FEATURE_UNSUPPORTED` (5) | `NOT_SUPPORTED` | permanent |
| same | any other non-zero code | `INTERNAL_ERROR` | transient |
| Op watchdog | no callback within 5 s of an op | `INTERNAL_ERROR` | transient |
| `onAdvertisingSetStopped` not requested by us | radio ≠ ON → `BLUETOOTH_OFF`; else `INTERNAL_ERROR` | wait / transient |
| Any `BLUETOOTH_OFF` failure | the radio is re-read; if it is ON no ON broadcast will come | `INTERNAL_ERROR` | transient (R5) |

- **Failed op on a Live set.** Any non-success status from an op on a Live set (data, params or enable) tears the
  set down with `stopAdvertisingSet`, bumps the generation and follows the class. The next attempt is a new set with
  the cached bytes and the current phase.
- **Android-side mapping.** The adapter maps codes to a pure `BleStatus` enum with a `when` over the
  `AdvertisingSetCallback` constants. `RetryPolicy.classify(BleStatus | Throwable kind)` is pure and tested.
- **Callback `DATA_TOO_LARGE` stays permanent** (K5). Only the synchronous `IllegalArgumentException` became
  transient (R4).

#### 4.6.4 Retry schedule (K5)
| Class | Timer retries | Heartbeat retries | Other triggers | Gives up? |
|---|---|---|---|---|
| transient (`TOO_MANY_ADVERTISERS`, `INTERNAL_ERROR`) | 5 s, then 15 s, then 60 s after each consecutive failure (ladder steps 1–3) | yes, on every heartbeat-caused `update()` after the ladder ends | BT `ON` | never |
| permission (`PERMISSION_MISSING`) | none | yes, on every heartbeat-caused `update()` | BT `ON` | never |
| wait for ON (`BLUETOOTH_OFF`) | none | none (no radio call while off) | BT `ON` | never |
| permanent (`NOT_SUPPORTED`, `DATA_TOO_LARGE`) | none | none | none in this session, except a new SOS (`stop` + `start`). **Q5** concerns only our own `NOT_SUPPORTED` mappings (no adapter, null advertiser), not `FEATURE_UNSUPPORTED` | yes, shown + logged |

- **Ladder reset (R6, R7).**
  - The ladder resets to step 1 after a BT `ON`, an ensure (Q2 c), a heartbeat attempt after `BLUETOOTH_OFF`, a
    new session, or when a set that stayed on air for **≥ 60 s** is lost.
  - A success alone does **not** reset it. A stack that drops our set right after each start (OEM arbitration)
    therefore escalates 5 s → 15 s → 60 s → every heartbeat, instead of retrying every 5 s forever.
  - The consecutive-failure count is per error class: when the class changes, it restarts at 0 (for example the
    first transient error after a long `PERMISSION_MISSING` run starts at 5 s).
- **Pending retry on `stop()`.** The retry timer, op watchdog, heartbeat and phase timer are cancelled. The receiver
  is closed and the generation bumped.
  - A late callback of the old generation is dropped.
  - A late `onAdvertisingSetStarted(SUCCESS)` of an old generation gets `stopAdvertisingSet(thatCallback)` at once,
    so no orphan set stays on air.
- **Pending retry on a new SOS** (`start()` with a new `startedAtEpochMs`): the same full reset, then a fresh start.
- **Stop while Starting:** `stopAdvertisingSet(cb)` is called at once; the stray-success rule above covers a start
  that completes afterwards **[verify, step 3]**. AOSP is believed to give no callback at all in this case
  **[unverified]**, so the `stopped` record is written at once (R8, §4.7.4).

#### 4.6.5 Two writers of `advertisingError` (OSP-87 D8 interplay)
- **D8 sets the error.** When the FGS host cannot start in SosActive, #4 sets `PERMISSION_MISSING`
  (`SosReducer.kt:102`).
- **`AdvertisingStarted` clears any error** (`SosReducer.kt:66`). [87D §9] says "OSP-88 must not clear
  `PERMISSION_MISSING` while the host is down".
  - Example: the host is `NotAllowed` because of a background-start ban, but BLE advertising still succeeds.
    `AdvertisingStarted` would hide the host problem in the SOS screen. The `standby_health` notification still
    shows it.
- **`hostStarted` clears `PERMISSION_MISSING`** (line 113–115) even when OSP-88 set it, while the radio may still
  lack the permission. OSP-88 re-sends its current error on the next heartbeat-caused update while no set is on air
  (§3.4, error re-assert rule), so the screen is wrong for at most one heartbeat. The same rule covers D8
  overwriting a `BLUETOOTH_OFF` or permanent error.
- This needs a small change in OSP-87's reducer (our code). The options are in **Q2**.
- **R9 (§12.4).** While the host is not running, `PERMISSION_MISSING` is **kept** on any `AdvertisingFailed`, as it
  already was on `AdvertisingStarted`. Otherwise an intermediate `AdvertisingFailed(BLUETOOTH_OFF)` followed by
  `AdvertisingStarted` would clear it while the host is still down. While the host is down and BT is off the SOS
  screen therefore shows `PERMISSION_MISSING` (the more basic problem). When the host starts, `hostStarted` clears
  it and emits `BroadcastStart(active)` with the same sid/seq; the broadcaster's ensure re-asserts its real error
  (for example `BLUETOOTH_OFF`) at once.

### 4.7 K4: broadcast log (FR-V-13)

#### 4.7.1 K4 rationale (short form of [README])
- **Normal use never hits the cap.** One line is about 150 bytes, and the steady writer is the 5-min heartbeat, so
  about 45 KB/day. 1 MiB holds about 20+ days of continuous SOS, and with `.1` about 40+ days.
- **The cap exists for two abnormal cases:**
  - an error loop (BT toggling or a failing start retried again and again) that could fill an almost-full phone in
    a disaster and break the app's own writes: profile, OSP-87 state;
  - months of false alarms and tests that would keep "when this phone was in SOS" longer than needed (KVKK data
    minimisation).
- **Cost:** only the oldest lines are lost, and only after about 1 MiB of newer lines exist. The latest SOS is
  always complete.
- **Options considered:** (a) no cap; (b) size cap + one rotated file, **chosen**; (c) one file per SOS, deferred.

#### 4.7.2 File, cap and rotation
- **Files.** `context.filesDir/broadcast_log.jsonl` (current) and `broadcast_log.jsonl.1` (previous). These are
  app-private and excluded from backup and device transfer (`data_extraction_rules.xml`, file domain).
- **Cap and rotation.** `MAX_BYTES = 1_048_576`. Before an append, if `currentSize + line.size > MAX_BYTES`:
  1. delete `.1`;
  2. rename current → `.1`;
  3. start a new current file.
  So there are at most 2 files and at most about 2 MiB (K4). One line is never split across files.
- **Off the main thread.** All writes happen on `Dispatchers.IO.limitedParallelism(1)` (§3.3). The broadcaster only
  `trySend`s typed records. If the writer channel is full (256 records), the oldest record is dropped. This happens
  only in a pathological loop, and the cap logic still holds.
- **Write unit.** One record = one `ByteArray` (UTF-8 JSON + `\n`), written with a single `write()` on a
  `FileOutputStream(file, append = true)`, then `flush()`. There is no `fsync` per line; the cost is too high for
  the error-loop case. A crash of the *process* loses nothing already written; only a power loss can lose the tail.
- **Partial-line safety.**
  - When the writer opens a file that does not end with `\n` (a torn tail after power loss), it first writes `\n`.
    The next record therefore always starts on a new line.
  - Readers (tests, the report) skip lines that do not parse as JSON.
- **Failures.** Any `IOException` (disk full, rename failure) is caught. A debug `AppLogger` line is written, the
  record is dropped, and the next record tries again. **Logging never affects broadcasting.**

#### 4.7.3 Record schema (JSONL, one object per line, absent keys omitted)
| Key | Type | Meaning |
|---|---|---|
| `v` | int | Schema version, 1 |
| `ts` | string | Wall-clock UTC ISO-8601 with ms (`Instant.toString()`), for humans |
| `el` | long | `elapsedRealtime` ms, for gap measurements (AC-01, heartbeat lateness) |
| `ev` | string | Event, see §4.7.4 |
| `sid` | long | sessionId (broadcast in clear anyway) |
| `seq` | int | seqNum |
| `psid` | long | Previous sid (`rotate` only) |
| `ph` | string | Phase: `LOW_LATENCY` / `BALANCED` / `LOW_POWER` |
| `from` | string | Previous phase (`phase` only) |
| `iv` | int | Interval in ms (100 / 250 / 1000) |
| `tx` | int | TX power actually selected (from `onAdvertisingSetStarted`), dBm |
| `bat` | int | Battery % used for the decision or packet (device state, not health) |
| `air` | bool | false = recorded while no set is on air |
| `hb` | bool | This update was caused by our heartbeat |
| `late` | long | Heartbeat lateness: fired − due, ms |
| `err` | string | `AdvertisingError` name |
| `op` | string | `start` / `data` / `params` / `enable` / `build` / `watchdog` |
| `n` | int | Repeat count (`error` run summary) |

**Never logged:** health bits (bytes 15–17), the consent mask or which consents exist, headcount, raw payload or
manufacturer-data bytes (also not in `AppLogger` debug lines), device name and MAC address.
- **Why not the consent mask.** Even without values it reveals *which* health categories a person shares. That is
  health-adjacent, and FR-V-13 needs none of it.
- **Why battery and phase are logged.** They are needed to prove K2 (the interval transitions) from the log. The
  battery level is device state, not personal health data.
- [P:280] says "only sessionId, seqNum and event type". That is stricter than [J88] (only "no health bits") and
  conflicts with the "adaptive interval transitions … logged" acceptance criterion. The Jira text is followed
  (§10 C6).

Example (≈ 120–150 bytes):
`{"v":1,"ts":"2026-12-06T13:05:12.345Z","el":81234567,"ev":"update","sid":2940372823,"seq":3,"ph":"BALANCED","bat":71,"hb":true,"late":4200}`

#### 4.7.4 Events
| `ev` | When | Keys |
|---|---|---|
| `start` | `start()` received (new session or restore) | sid, seq, ph, iv, bat |
| `on_air` | first successful `onAdvertisingSetStarted` of the session | sid, seq, ph, iv, tx |
| `update` | a new (sid, seq) applied in place (`onAdvertisingDataSet` success), or cached while off (`air:false`) | sid, seq, ph, bat, hb?, late?, air? |
| `rotate` | an update whose sid differs from the previous one | sid, psid, seq |
| `phase` | phase change completed (`onAdvertisingEnabled(true)` after the 3 steps) | from, ph, iv, bat |
| `interrupted` | radio went `TURNING_OFF`/`OFF`, or a start with radio ≠ ON | sid, seq, err=`BLUETOOTH_OFF` |
| `error` | any failed attempt or op | sid, seq, err, op |
| `error` + `n` | end of a run of identical consecutive errors (same `err`, `op`, sid) | err, op, n = total in the run |
| `resumed` | set back on air after `interrupted` or `error` | sid, seq, ph, iv |
| `stop` | `stop()` received | sid, seq |
| `stopped` | exactly once per `stop`: on `onAdvertisingSetStopped` for our stop; immediately if no set existed or the set was still starting (no callback relied on, R8); otherwise at the latest 2 s after the stop (`STOP_CONFIRM_MS`; logcat adds `not confirmed by callback`). A new stop while an earlier one waits writes the earlier one first | sid |

**De-duplication (K5).**
- The first error of a run is written immediately.
- Identical consecutive errors only increment an in-memory counter.
- When the run ends (another event, or `stop`), one summary `error` record with `n` is written, if `n > 1`.
- A process crash loses only the count.
- Alternating `interrupted`/`resumed` pairs from BT toggling are *not* identical consecutive errors. The 1 MiB cap is
  the guard for that case ([README] case 1).

#### 4.7.5 Logger API (typed, no bytes)
`BroadcastLog` has one method per event, with primitive arguments only. Examples:
- `onAir(sid: Long, seq: Int, phase: AdvPhase, txDbm: Int)`;
- `error(sid: Long, seq: Int, err: AdvertisingError, op: Op)`.

There is **no** parameter of type `ByteArray`, `HealthInfo`, `SosPacket` or `PacketInputs`. A reflection test
enforces this (§7.1).

### 4.8 AC-01: ≤ 5 s start and ≤ 5 s stop
- **Start path.** Activation → reducer → persist (one DataStore write, D3) → `broadcaster.start()` →
  `trySend` → broadcaster actor:
  1. read the K3 port (instant today, 1 s cap later);
  2. read the battery;
  3. build the bytes;
  4. `startAdvertisingSet`;
  5. `onAdvertisingSetStarted(SUCCESS)`.
  There is no fixed delay anywhere on this path.
- **Wake locks on the start path (R1).** On countdown expiry the countdown lock is kept until the controller sees
  the first `AdvertisingStarted`/`AdvertisingFailed`. The broadcaster holds its own lock from the moment it handles
  `Start` until the start callback (or watchdog). So from expiry to "on air" there is no instant without a wake
  lock. `ControllerBroadcasterIntegrationTest` checks the lock state right after expiry (both held) and after
  on-air (both released); continuity in between holds by construction (the controller releases only on the
  broadcaster's result event).
- **Heartbeat round trip (re-review F1).** The heartbeat is a round trip: the broadcaster's tick sends
  `SosEvent.Heartbeat`, the controller reduces, persists the new seq (DataStore) and calls `heartbeatUpdate()`, and
  the broadcaster handles that `Update`. The broadcaster lock covers the whole hop: it is renewed at the tick
  (≤ 10 s) and kept until the `Update(heartbeat = true)` arrives and its operation ends, or `Stop` / the end of
  the session. If the update never comes, the lock expires by itself after 10 s and the next command clears the
  wait and takes its own lock (no leak, no stale "held" state). So the K5 heartbeat retry point (the only retry
  point after ladder exhaustion) is not delayed by a CPU suspend during the persist.
- **Limits (R1).** After a failed first attempt both locks are released (never held between operations), and the
  5 s / 15 s / 60 s ladder timer does not wake the CPU (it has no §12.5 alarm), so a retry on a locked phone can be
  late until the next CPU wake (§9, Q3); a due retry is still fired when the heartbeat/phase alarm wakes the CPU. `ManualSos` from Countdown (screen on, user present) and a SosActive restore after process
  death have no lock on the controller → broadcaster hop; the broadcaster's own lock starts when it handles
  `Start`. The BT-ON receiver → `trySend` → actor hop has no lock either (a very small window; the lock starts
  when the actor handles the radio command). The heartbeat hop is covered (see above).
- **Stop path.** `StopSos` (hold-to-stop, [87D C3]; `ImOk` only acts in Countdown) → reducer → persist →
  `broadcaster.stop()` → `stopAdvertisingSet(cb)` → `onAdvertisingSetStopped`.
- **Logcat markers** (tag `CONNECT`, debug only, D19):
  - `AC01 expire=<el>`: exists, `StandbySosController.kt:164`;
  - `AC01 broadcaster.start=<el>`: moved from `LoggingSosBroadcaster`;
  - `AC01 onair=<el>`: new, at the first success;
  - `AC01 broadcaster.stop=<el>` and `AC01 stopped=<el>`: new.
- **JSONL.** The `start`, `on_air`, `stop` and `stopped` records carry the same `el`.
- **Pass conditions:**
  - `onair − expire ≤ 5000 ms`, locked screen, 3 runs;
  - for `ManualSos` / `NeedHelp`: `onair −` the logcat time of `sos ManualSos: … -> SOS_ACTIVE` ≤ 5000;
  - `stopped −` the logcat time of `sos StopSos: SOS_ACTIVE -> …` ≤ 5000.
  - Logcat timestamps are wall-clock ms; the `el` values serve for the broadcaster-internal gaps.
- **"On air" means the stack reported success.** Radio packets within 5 s are confirmed only by a scanner: optional
  step 12, and K8 later. The report says this explicitly, as OSP-87 did for "broadcast requested".

---

## 5. Android specifics (compile/target 37, minSdk 26; S24+ SM-S926B, Android 16 / API 36)
| Topic | Rule | Handling |
|---|---|---|
| Permissions, API 31+ | `BLUETOOTH_ADVERTISE` for `startAdvertisingSet` and all `AdvertisingSet` methods; `BLUETOOTH_CONNECT` for adapter state and the state broadcast | Both declared; a pre-check gives `PERMISSION_MISSING`; every call in `try/catch (SecurityException)` |
| Permissions, API 26–30 | `BLUETOOTH` + `BLUETOOTH_ADMIN` (install-time, maxSdk 30) | Declared; nothing to request |
| Runtime revoke | Android kills the app process when a runtime permission is revoked | Restore path: D8 + K5 (§7.2 step 10) |
| `AdvertisingSet` API | Documented as API 26; `startAdvertisingSet(…, int duration, int maxEvents, callback, Handler)` exists [api37] | Used directly with a `Handler` on a dedicated `HandlerThread` (R13); no compat library; `lintDebug` NewApi checks minSdk 26 |
| Wake lock | `WAKE_LOCK` already declared (OSP-87) | `PARTIAL_WAKE_LOCK` `connect:sos-broadcast`, timed ≤ 10 s per acquire, reference counting off, only while one operation is in flight (R1 b) |
| `INTERVAL_*`, `TX_POWER_*` | 160/400/1600; HIGH = 1, MEDIUM = −7, LOW = −15, ULTRA_LOW = −21 dBm [api37] | §4.2.1, Q1 |
| `setAdvertisingParameters` while enabled | Believed to fail unless the set is disabled first | K1 sequence disables first; the status is checked |
| `setAdvertisingData` while enabled (legacy) | Believed allowed (in-place update) **[verify, step 6]** | A failure status → §4.6.3 |
| Flags AD for non-connectable | Believed absent → 24 bytes on air **[verify, step 12/13]** | §4.1.3 |
| Set cleanup on process death | The stack is believed to stop the sets of a dead app (binder death) **[verify, step 9]** | Otherwise a duplicate set would exist until BT is toggled; recorded as a risk |
| BT off with a live set | The stack tears the set down; `onAdvertisingSetStopped` may or may not arrive **[verify, step 8]** | The design does not depend on it (generation token) |
| OEM advertiser limit | Samsung services (Quick Share, SmartThings Find) also advertise; `TOO_MANY_ADVERTISERS` possible | Transient ladder; recorded (§9) |
| `dumpsys bluetooth_manager` | Expected to list active advertisers with interval and TX **[verify the output format, step 1]** | Primary single-phone check |

---

## 6. Contracts

### 6.1 New types (`com.connect.mobile.sos.broadcast` unless noted)
```kotlin
enum class AdvPhase(val interval: Int, val intervalMs: Int) {          // §4.2.1; units of 0.625 ms
    LOW_LATENCY(160, 100), BALANCED(400, 250), LOW_POWER(1600, 1000)
}
data class PhaseDecision(val phase: AdvPhase, val latchedLow: Boolean)
object IntervalPolicy {
    const val FIRST_PHASE_MS = 600_000L
    const val LOW_BATTERY_PCT = 30
    const val RECOVER_BATTERY_PCT = 35                                  // leave LOW_POWER only when > 35
    fun decide(sinceStartMs: Long, batteryPct: Int?, latchedLow: Boolean): PhaseDecision
}

enum class ErrorClass { TRANSIENT, PERMISSION, WAIT_FOR_RADIO, PERMANENT }
enum class BleStatus { SUCCESS, DATA_TOO_LARGE, TOO_MANY_ADVERTISERS, ALREADY_STARTED, INTERNAL_ERROR,
                       FEATURE_UNSUPPORTED, UNKNOWN }
sealed interface BleFailure {                                           // what can go wrong, pure
    data class Status(val status: BleStatus) : BleFailure
    data object NoAdapter : BleFailure
    data object NoAdvertiser : BleFailure
    data object RadioNotOn : BleFailure
    data object PermissionDenied : BleFailure                           // pre-check or SecurityException
    data object IllegalArgument : BleFailure
    data object IllegalState : BleFailure
    data object Watchdog : BleFailure
    data object Other : BleFailure
}
object RetryPolicy {
    val LADDER_MS = longArrayOf(5_000, 15_000, 60_000)
    fun map(f: BleFailure): AdvertisingError                            // §4.6.3
    fun classify(e: AdvertisingError): ErrorClass                       // §4.6.4
    /** Timer delay after the n-th consecutive failure (1-based), or null = wait for heartbeat/ON. */
    fun ladderDelayMs(cls: ErrorClass, consecutiveFailures: Int): Long?
}

data class PacketInputs(val headcount: Int, val health: HealthInfo) { companion object { val NO_PROFILE: PacketInputs } }
fun interface PacketInputsSource { suspend fun current(): PacketInputs; companion object { val NO_PROFILE: PacketInputsSource } }
fun interface BatteryReader { fun percent(): Int? }                    // 0..100 or null

data class BuiltPacket(val packet: SosPacket, val manufacturerData: ByteArray)   // equals by content
object PacketBuilder {
    fun build(active: SosState.SosActive, inputs: PacketInputs, batteryPct: Int, nowWallMs: Long): BuiltPacket
}

data class AdvParams(val phase: AdvPhase, val txPowerLevel: Int)      // legacy/non-connectable are fixed in the adapter
fun interface BluetoothStateSource {
    fun current(): RadioState
    fun observe(listener: (RadioState) -> Unit): AutoCloseable = AutoCloseable { }   // default for tests
}
/** Callbacks of one set; the adapter calls them on any thread, the broadcaster only enqueues. */
interface BleCallbacks {
    fun onStarted(generation: Int, status: BleStatus, txDbm: Int)
    fun onDataSet(generation: Int, status: BleStatus)
    fun onParamsUpdated(generation: Int, status: BleStatus)
    fun onEnabled(generation: Int, enabled: Boolean, status: BleStatus)
    fun onStopped(generation: Int)
}
/** Thin AdvertisingSet wrapper. Every method returns a synchronous failure or null (= requested; result via BleCallbacks). */
interface BleAdvertiserPort {
    fun start(generation: Int, params: AdvParams, manufacturerData: ByteArray, callbacks: BleCallbacks): BleFailure?
    fun setData(generation: Int, manufacturerData: ByteArray): BleFailure?
    fun setEnabled(generation: Int, enabled: Boolean): BleFailure?
    fun setParams(generation: Int, params: AdvParams): BleFailure?
    fun stop(generation: Int): BleFailure?                              // never throws; no-op if unknown
}

enum class LogOp { START, DATA, PARAMS, ENABLE, BUILD, WATCHDOG }
interface BroadcastLog {                                                // §4.7.4; primitives only (§4.7.5)
    fun start(sid: Long, seq: Int, phase: AdvPhase, bat: Int?)
    fun onAir(sid: Long, seq: Int, phase: AdvPhase, txDbm: Int)
    fun update(sid: Long, seq: Int, phase: AdvPhase, bat: Int?, onAir: Boolean, heartbeat: Boolean, lateMs: Long?)
    fun rotate(sid: Long, previousSid: Long, seq: Int)
    fun phase(from: AdvPhase, to: AdvPhase, bat: Int?)
    fun interrupted(sid: Long, seq: Int)
    fun error(sid: Long, seq: Int, err: AdvertisingError, op: LogOp)    // de-dup inside
    fun resumed(sid: Long, seq: Int, phase: AdvPhase)
    fun stop(sid: Long, seq: Int)
    fun stopped(sid: Long)
    companion object { val NONE: BroadcastLog }
}
/** Implementation: builds records with wall + elapsed time, de-dups errors, hands lines to the writer. */
class JsonlBroadcastLog(writer: LineWriter, wallClock: () -> Long, clock: MonotonicClock) : BroadcastLog
fun interface LineWriter { fun append(line: String) }                   // non-blocking enqueue
class JsonlBroadcastLogWriter(
    dir: File, scope: CoroutineScope /* IO.limitedParallelism(1) */, log: AppLogger,
    maxBytes: Long = MAX_BYTES,
) : LineWriter {
    companion object { const val FILE_NAME = "broadcast_log.jsonl"; const val MAX_BYTES = 1_048_576L }
}

class BleSosBroadcaster(
    scope: CoroutineScope,                       // Default.limitedParallelism(1) + SupervisorJob
    radio: BleAdvertiserPort,
    btState: BluetoothStateSource,
    battery: BatteryReader,
    inputs: PacketInputsSource,
    broadcastLog: BroadcastLog,
    clock: MonotonicClock,
    wallClock: () -> Long,
    log: AppLogger,
    wakeLock: BroadcastWakeLock,                 // R1 b
    txPowerLevel: Int = TX_POWER_HIGH_DBM,       // Q1
    buildPacket: (SosActive, PacketInputs, Int, Long) -> ByteArray = PacketBuilder…, // R3/R4 test seam
) : SosBroadcaster {
    /** §3.5: starts the actor; events go to [sink] (= controller::send). Idempotent. */
    fun attach(sink: (SosEvent) -> Unit)
    override fun start(active: SosState.SosActive)   // trySend only
    override fun update(active: SosState.SosActive)  // trySend only
    override fun heartbeatUpdate(active: SosState.SosActive)  // trySend only (R12)
    override fun stop()                              // trySend only
    companion object {
        const val HEARTBEAT_MS = 300_000L
        const val DEGRADED_HEARTBEAT_MS = 30_000L
        const val TICK_MS = 10_000L
        const val OP_TIMEOUT_MS = 5_000L
        const val INPUTS_TIMEOUT_MS = 1_000L
        const val TX_POWER_HIGH_DBM = 1          // = AdvertisingSetParameters.TX_POWER_HIGH, checked in a test
        const val WAKE_LOCK_MS = 10_000L         // R1 b, = BroadcastWakeLock.MAX_TIMEOUT_MS
        const val STOP_CONFIRM_MS = 2_000L       // R8
        const val LADDER_RESET_LIVE_MS = 60_000L // R7
    }
}

interface BroadcastWakeLock { fun acquire(timeoutMs: Long); fun release() }   // R1 b; MAX_TIMEOUT_MS = 10 000
object LegacyAdvertisement {                                                  // R4, R11
    fun parameters(params: AdvParams): LegacySetParameters  // legacy, !connectable, !scannable, !includeTxPower
    fun data(manufacturerData: ByteArray): LegacyAdvertiseData  // 0xFFFF only, no name, no TX power
    fun fits(manufacturerData: ByteArray): Boolean          // 4 + data ≤ 31
}
// sos/standby/Ports.kt (ours): SosBroadcaster gets a default method (R12)
//   fun heartbeatUpdate(active: SosState.SosActive) = update(active)
```

Android adapters (`sos/broadcast/system/`, `readiness/system/`):
```kotlin
class AndroidBleAdvertiser(context: Context, log: AppLogger) : BleAdvertiserPort   // one AdvertisingSetCallback per generation
class AndroidBluetoothStateSource(context: Context) : BluetoothStateSource
class AndroidBatteryReader(context: Context) : BatteryReader
class AndroidBroadcastWakeLock(context: Context) : BroadcastWakeLock               // R1 b
internal fun startPreflight(…): BleFailure?; internal fun bleFailureOf(e): BleFailure; internal class GenerationTable<T>  // R11
internal fun radioStateOf(adapterState: Int): RadioState                          // readiness/system/BluetoothRadioStates.kt
internal fun bleStatusOf(code: Int): BleStatus                                    // AndroidBleAdvertiser.kt, `when` over constants
```

### 6.2 Changes in our own files (Eren: OSP-86, OSP-87)
| File | Change |
|---|---|
| `sos/standby/StandbyModule.kt` | Build `BleSosBroadcaster` (with the Android adapters, `JsonlBroadcastLog(JsonlBroadcastLogWriter(appContext.filesDir, …))`, `PacketInputsSource.NO_PROFILE`) in place of `LoggingSosBroadcaster`. After the controller is constructed: `broadcaster.attach(controller::send)`. Imports updated. `createController` signature unchanged |
| `sos/broadcast/LoggingSosBroadcaster.kt` | Deleted |
| `sos/standby/Ports.kt:63` | KDoc only: "OSP-88'de BleSosBroadcaster uygular". **The `SosBroadcaster` interface is unchanged**: start/update/stop with `SosActive` is enough, and results flow back through `send()` (§3.4). *Amended by review fix R12 (§12.4): one default method `heartbeatUpdate(active) = update(active)`.* |
| `sos/standby/StandbySosController.kt:163` | Comment only: `LoggingSosBroadcaster` → `BleSosBroadcaster` |
| `readiness/system/AndroidReadinessProbe.kt:148–157` | `radioState(adapter)` body → `radioStateOf(adapter.state)` inside the existing `try/catch`. Behaviour unchanged (`AndroidReadinessProbe` has no JVM test; covered by the new `BluetoothRadioStatesTest` and existing readiness tests) |
| `readiness/system/BluetoothRadioStates.kt` | New (shared mapping) |
| `sos/standby/SosReducer.kt` (+ maybe `ReduceContext`, `StandbySosController.context()`) | **Only if Q2 is answered (b) or (c)** |
| `sos/standby/SosMachine.kt`, `SosReducer.kt`, `StandbySosController.kt` (review fixes, §12.4) | R1 a: new effect `DisarmCountdownKeepWakeLock` from `expireOrHelp` only; the controller keeps the countdown lock until the first broadcast result or leaving SosActive. R9: keep rule on `AdvertisingFailed`. R12: `BroadcastUpdate(active, heartbeat)` routed to `heartbeatUpdate` |
| `sos/standby/Ports.kt` (review fix R12) | `SosBroadcaster.heartbeatUpdate(active)` default method (= `update`). Implemented only by `BleSosBroadcaster` and our test `FakeBroadcaster` |
| `sos/standby/StandbyModule.kt` (review fix R1 b) | passes `AndroidBroadcastWakeLock(appContext)` to the broadcaster |
| Tests: `app/src/test/.../sos/standby/StandbyTestDoubles.kt` | Unchanged; `FakeBroadcaster` still serves controller tests |

### 6.3 Teammate files
| File | Owner (`git log --format=%an`) | Change |
|---|---|---|
| `sos/SosEvent.kt` | Kerem (+ Eren's D9 line) | **None**: `Heartbeat`, `AdvertisingStarted` and `AdvertisingFailed` exist |
| `sos/SosState.kt` | Kerem | **None**: `AdvertisingError` covers every mapping; `ALREADY_STARTED` → `INTERNAL_ERROR` |
| `sos/SosController.kt` | Kerem | **None** |
| `protocol/*` and `AdvertisementBudgetTest.kt` | Kerem | **None**. Note for Kerem: the budget test KDoc says Android "adds" Flags; for our non-connectable set it is believed not to (§10 C5). Leave it as the upper bound |
| `AndroidManifest.xml`, `gradle/libs.versions.toml`, `app/build.gradle.kts` | Kerem / Cansu / Eren / Sümeyye | **None** (§6.4) |
| `AppContainer.kt` | Shared | **None** now. The K3 follow-up will need one call-site change at line 180 (passing `victimProfileStore`); it is approved separately then |
| `ui/sos/*` (Cansu) | Cansu | **None**; `SosScreens` already renders `advertisingError` |
| `origin/OSP-91` files | Cansu | **None** from OSP-88. A follow-up request goes to Cansu (§10 C9) |
| `sos/service/VictimSosService.kt` | Mixed: Kerem's placeholder (OSP-84, c6d5e3f), body replaced by Eren in OSP-87 (approved then, [87D §6.2]) | **Proposed, needs approval:** only KDoc lines 44–45 (`TODO(#9): Eren — SosActive'de AdvertisingSet ile …` and the next line). `git blame` shows both are Eren's (80de4001, 2026-12-01); Kerem's lines 46–47 (`*/`, `class VictimSosService : Service() {`) are untouched. Change: delete the two lines, or replace them with one line `OSP-88: BLE yayını BleSosBroadcaster'dadır (SosBroadcaster üzerinden).` No code change. If not approved, the stale TODO stays and is listed in the report |

**Teammate-owned files that would change:** no file that only Kerem or Cansu wrote. One mixed-ownership file,
`VictimSosService.kt`, has a proposed comment-only edit of Eren's own lines 44–45, listed for approval.

### 6.4 Why no manifest, catalog or build change
- **Permissions and services.** Every permission is declared: `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT`, legacy BT,
  FGS `connectedDevice`. The FGS is already the host.
- **Not manifest components.** The receiver is registered at runtime, and `AlarmManager` is not used (Q3 (a)).
  Amended by §12.5: an inexact allow-while-idle alarm is used, with a second runtime-only receiver
  (`RECEIVER_NOT_EXPORTED`); it needs no permission and no manifest entry.
- **Libraries.** `kotlinx-serialization-json` (JSONL) and coroutines are already `implementation`. `java.time.Instant`
  is available from API 26.
- **Excluded:** Robolectric, Mockito, `SCHEDULE_EXACT_ALARM` (forbidden by `ManifestComponentsTest`).

---

## 7. Testing

### 7.1 JVM unit tests (JUnit 4, `runTest` + `StandardTestDispatcher`, fake `MonotonicClock`, no Robolectric)
Test doubles live in `app/src/test/java/com/connect/mobile/sos/broadcast/BroadcastTestDoubles.kt`:
- **`FakeBleAdvertiser`:** records every call with generation, params and bytes. Callbacks are delivered by the test
  (`completeStart(gen, status)` …). It can also return a scripted synchronous `BleFailure`.
- **Other fakes:** `FakeBtState` (settable state; `observe` captures the listener), `FakeBattery` (scripted
  values/null), `FakeInputs` (scripted, delayable, throwing), `RecordingBroadcastLog`, `RecordingSink`.
- **Clocks.** Virtual time drives both clocks. The fake `elapsedRealtime` follows `testScheduler.currentTime`, and
  the wall clock is offset and settable to simulate clock jumps.

| Test class | Named tests (Jira test AC in bold) |
|---|---|
| `IntervalPolicyTest` (**adaptive interval policy**) | `firstTenMinutesLowLatency`; `exactlyTenMinutesIsBalanced`; `batteryThirtyGivesLowPowerEvenInFirstTenMinutes`; `batteryThirtyOneIsTimePhase`; `latchHoldsAtThirtyFiveAndReleasesAtThirtySix`; `unknownBatteryNeverEntersLowPowerButKeepsLatch`; `phaseConstantsMatchAndroidJar` (160/400/1600 vs `AdvertisingSetParameters.INTERVAL_*`, `TX_POWER_HIGH == 1`) |
| `RetryPolicyTest` | One case per row of §4.6.3 (including `ALREADY_STARTED → INTERNAL_ERROR`, `IllegalArgument → INTERNAL_ERROR` (transient, R4), `NoAdvertiser → INTERNAL_ERROR` (transient, Q5)); `dataTooLargeStatusStaysPermanent`; `ladderIs5s15s60sThenNull`; `permissionHasNoLadder`; `permanentNeverRetries` |
| `PacketBuilderTest` | `manufacturerDataIsCnPlus18`; `fieldsComeFromSources` (sid, seq, ttl 5, hop 0, baro 0xFFFF, INCONCLUSIVE, seg 0/1); `batteryIsCopiedUnrounded` (37 → 37); `durationIsWholeMinutesFromStart`; `negativeWallDeltaGivesZeroDuration`; `durationClampsAt65535`; `headcountClamped`; **`noProfileGivesZeroHealthBytes`** (bytes 17–19 of the manufacturer data = 00 00 00); **`withdrawnConsentZeroesNextPacket`** (all consents → all null) |
| `BleSosBroadcasterTest` (virtual time) | `startEnqueuesWithoutBlocking` (no radio call before the actor runs); `startBeforeAttachIsBufferedAndRunsOnAttach`; `startRequestsLegacyNonConnectableSet` (phase LOW_LATENCY, TX 1 dBm, cached bytes = builder output); `startBroadcastsTheGivenSessionId`; `successSendsAdvertisingStartedOnce`; `updateUsesSetAdvertisingDataOnSameSet` (no stop/start, same generation); `updatesDuringPendingOpAreCoalesced`; `rotationIsAppliedInPlaceAndKeepsPhase`; `phaseSwitchesToBalancedAtTenMinutes`; `phaseChangeDisablesSetsParamsEnablesSameSet` (call order); `lowBatteryInFirstTenMinutesSwitchesToLowPower`; `restoreTwelveMinutesAfterStartBeginsInBalanced`; `wallClockJumpDuringSosDoesNotMovePhase`; **`heartbeatFiresFiveMinutesAfterLastSeqChange`**; **`heartbeatResetsOnProfileUpdate`**; **`heartbeatContinuesWhileBluetoothOff`**; `heartbeatCancelledOnStop`; `heartbeatLatenessIsLogged`; `inputsTimeoutFailsClosedAndShortensHeartbeat`; `inputsFailureFailsClosed` (health NONE, headcount last-known); `btOffSendsBluetoothOffAndLogsInterrupted`; `btOnCreatesNewSetWithSameSessionAndSeq`; **`resumeAfterBtOnReusesCachedBytes`** (frozen-bytes invariant); `startWhileRadioOffWaitsForOn`; `transientRetriesAt5s15s60sThenOnHeartbeat`; `permissionRetriesOnlyOnHeartbeat`; `permanentErrorNeverRetries`; `failedUpdateRecreatesSetWithCachedBytes`; `watchdogTurnsMissingCallbackIntoInternalError`; `stopCancelsPendingRetryAndTimers`; `staleCallbackAfterStopIsIgnored`; `lateStartSuccessAfterStopIsStoppedAtOnce`; `newSosAfterStopResetsEverything`; `failureEventSentOnEveryAttempt`; `receiverOpenOnlyWhileActive` (observe on start, close on stop); `errorReassertedOnHeartbeatWhileOffAir` (BT off, then a D8-style clear by #4: the next heartbeat re-sends `AdvertisingFailed(BLUETOOTH_OFF)`) |
| `BroadcastLogTest` (**broadcast logger**) | `recordsHaveSchemaV1AndBothClocks`; `identicalConsecutiveErrorsWrittenOnceWithCount`; `differentErrorEndsRun`; **`logNeverContainsHealthData`**: run a whole session with a profile that has **every** consent and value set and parse every line. Assert the key set ⊆ §4.7.3, no key `consent`/`health`/`headcount`, and no line contains the hex of payload bytes 15–17 or the full manufacturer data. Also `apiHasNoByteOrHealthParameters` (reflection over `BroadcastLog` methods) |
| `JsonlBroadcastLogWriterTest` (temp dir, **rotation**) | `appendsOneLinePerRecord`; `rotatesToDotOneWhenNextLineWouldExceedCap` (cap set to 1 KiB in the test); `secondRotationDeletesOldDotOne` (at most 2 files); `lineNeverSplitAcrossFiles`; `tornTailGetsNewlineBeforeNextRecord`; `ioErrorIsSwallowedAndNextRecordRetries` (read-only dir); `defaultCapIs1MiB` |
| `BluetoothRadioStatesTest` | the four `STATE_*` + unknown → `RadioState` |
| `BroadcastPurityTest` | `sos/broadcast/` (excluding `system/`) has no `android.*`/`androidx.*` imports; allowed app imports: `sos.`, `protocol.`, `readiness.RadioState`, `auth.grant.MonotonicClock`, `util.AppLogger` |
| Unchanged and still passing | `SosReducerTest`, `SosRestoreTest`, `StandbySosControllerTest` (uses `FakeBroadcaster`), `SosControllerContractTest`, `AdvertisementBudgetTest`, all readiness tests |
| Review fixes (§12.4) in `BleSosBroadcasterTest` | R2: `cancellationFromInputsIsAnInputFailureAndActorSurvives`, `nestedTimeoutInsideInputsIsAnInputFailureAndActorSurvives`, `buildExceptionAtStartReportsErrorKeepsHeartbeatAndRecovers`; R3: `buildFailureWhileLiveKeepsOldBytesAndIsNotPermanent`, `buildFailureIsClearedByTheNextSuccessfulDataOp`; R4: `oversizedPacketIsPermanentDataTooLargeWithoutAndroidCall`, `packetOfExactly31BytesIsSentToAndroid`, `illegalArgumentFrom{Start,ParamsDuringPhaseChange,SetData}…Transient`; R5: `illegalStateWhileRadioOnIsTransientNotBluetoothOff`, `unknownRadioReadAtStartStillAttempts`, `radioNotOnWhileReadIsUnknownWaitsForOn`; R6: `firstTransientErrorAfterLongPermissionRunStartsTheLadderAt5s`; R7: `setDroppedRightAfterEachStartEscalatesTheLadder`, `setLostAfterAMinuteOnAirRestartsTheLadder`; R8: `stopDuringStartLogsStoppedAtOnceWithoutCallback`, `stopOfLiveSetWithoutCallbackLogsStoppedAfterBoundedWait`, `stopCallbackBeforeTheBoundLogsOnceAndCancelsTheWait`, `stopDuringPhaseChangeLogsStoppedOnce`, `everyStopGetsItsOwnStoppedRecordEvenWhenTheyOverlap`; R12: `profileUpdateRacingTheHeartbeatIsNotLabelledAsHeartbeat`, `profileUpdateWhileOffAirIsNotARetryPoint`; R11: `stopDuringEachPhaseChangeStepStopsTheSameSetAndIgnoresLateCallbacks`, `watchdogFiresInEveryOpState`, `phaseTimerDuringStartIsAppliedAfterSuccess`, `phaseTimerDuringDataOpRunsAfterTheDataOp`, `phaseChangeAlwaysKeepsHighTxPower`, `syncFailureOfDisableTearsDownAndFollowsLadder`, `btOffDuringPhaseChangeThenOnRecreatesWithCurrentPhase`, `ensureWithDifferentSeq…`, `lowBatteryLatchHoldsBetween31And35Percent`, `lowBatteryLatchIsNotCarriedAcrossARestore` |
| `BroadcastWakeLockTest` (R1 b) | held while a start, each phase-change step, a data update, a retry or a recovery start is in flight, and while inputs are read; released on success, sync failure, callback failure, watchdog, stop, stale callback and BT off; held from the heartbeat tick to its `Update` and that update's op (F1), released on stop / a new session while waiting, and after 10 s with no update the next command acquires again; every acquire ≤ 10 s and no hold interval > 10 s (the fake lock expires like Android's timed lock); a throwing lock never stops broadcasting |
| `BroadcastWakeAlarmTest` (Q3 follow-up, §12.5) | the alarm is set at session start for `min(heartbeat, phase)` (both orders, no phase after 10 min, degraded 30 s heartbeat); re-set after each heartbeat and the phase change, and only when the due time changes; never for the retry ladder or the op watchdog; a delivery with the clock advanced but the ticker asleep fires the due heartbeat (logged `alarm wake late=`, JSONL `late`) and the phase once, not again when the ticker catches up, also when `TimerFired` is already queued or a stale delivery arrives after the ticker fired; a due retry is flushed too; cancelled on stop and on a superseding start, nothing left after stop; the lock is taken in `onReceive`, kept through the F1 round trip and released through `syncWake`, and an op ending before `AlarmWake` is handled does not drop it; a throwing alarm port never stops broadcasting |
| `LegacyAdvertisementTest` (R11, R4) | every phase: legacy, non-connectable, non-scannable, no TX field, `TX_POWER_HIGH`; data: 0xFFFF only, no name, no TX power; the real packet is 24 bytes; 31-byte boundary |
| `system/BleAdvertiserRulesTest` (R11) | preflight order and every Q5 / permission branch; SDK exception mapping; generation table pruning at 16 and same-callback removal |
| `ControllerBroadcasterIntegrationTest` (R11.4) | real `StandbySosController` + real `BleSosBroadcaster` wired like `StandbyModule`: countdown expiry goes on air with no instant without a wake lock (R1); the countdown lock is released on failure too; heartbeat round trip (persisted seq, in-place data, `hb` label); Q2 (c) + R9 BT toggle while the host is down; host start while off air; `StopSos` |
| `SosReducerTest`, `StandbySosControllerTest`, `JsonlBroadcastLogWriterTest` (review fixes) | R1 a: `expiryKeepsWakeLockUntilAdvertising{Started,Failed}`, `needHelpAlsoKeepsWakeLockUntilBroadcastResult`, `stopSosBeforeBroadcastResultReleasesWakeLock`, `manualSosFromCountdownStillReleasesAtOnce`; R9: `permissionMissingSurvivesBluetoothOffThenStartedWhileHostIsDown`, `permissionMissingSurvivesBluetoothToggleWhileHostIsDown`; R12: `heartbeatUpdateIsRoutedSeparatelyFromProfileUpdate`; R15: `failedRotationTruncatesCurrentFileAndLoggingContinues` |
| Residual gap (R11) | the Builder mapping itself, `stop()` with a null advertiser and the HandlerThread delivery need Android classes (no Robolectric/Mockito): device steps 1, 3, 8, 9 |

### 7.2 Physical phone (S24+, API 36, debug build of branch `OSP-88`; each step: do → expected)
Preparation: install the debug build, BT on, the three BT permissions and notifications granted.
Two terminals: `adb logcat -s CONNECT` and a shell for `dumpsys`.
Log file: `adb shell run-as com.connect.mobile cat files/broadcast_log.jsonl`.

1. **Manual SOS** (#7 button) →
   - logcat shows `AC01 broadcaster.start` and `AC01 onair`;
   - JSONL `start` and `on_air` lines with `ph:"LOW_LATENCY"`, `iv:100`, `tx` and `bat`;
   - `adb shell dumpsys bluetooth_manager` lists one advertiser for `com.connect.mobile`: legacy, non-connectable,
     interval 160 (100 ms). **[verify the dumpsys format; record what it shows]**
   - **Mandatory record (review R11.2):** copy the advertiser block from `dumpsys` into the report and mark each of
     legacy, connectable = false, scannable = false, include TX power = false, no device name, TX power level
     HIGH. These flags are set by the adapter's Builder mapping, which JVM tests cannot exercise. If `dumpsys`
     does not show a flag, step 12 or 13 becomes mandatory for that flag.
   - logcat `ble onAdvertisingSetStarted gen=… status=0` arrives (callbacks on the `connect-ble-callbacks`
     thread, R13).
   - The SOS screen shows the broadcast as on (no `advertisingError`).
2. **AC-01 start, screen locked, 3 runs (review R1):**
   - phone **unplugged**, screen **off** (power button) for the whole countdown; debug trigger, no answer;
   - pass if `onair − expire` ≤ 5000 ms each time;
   - logcat shows `sos countdown wake lock released: broadcast result` after `AC01 onair` (the countdown lock is
     kept until the first broadcast result, R1 a).
3. **AC-01 stop, 3 runs:**
   - hold-to-stop;
   - pass if `stopped −` the logcat time of `sos StopSos` ≤ 5 s;
   - `dumpsys` shows no advertiser of ours;
   - JSONL `stop` and `stopped` lines.
   - Once: stop **during** start (stop immediately after Manual SOS) → no advertiser remains (§4.6.4 stray-success
     rule). The JSONL `stopped` line and `AC01 stopped` come at once (R8: no callback is relied on). For a stop of a
     live set without `onAdvertisingSetStopped`, logcat shows `not confirmed by callback` and `stopped` at most
     2 s after `stop`: record whether that note ever appears.
4. **Phase switch:**
   - run (a): keep an SOS running for 11 min (screen on, plugged in, so no deep sleep);
   - JSONL `phase` with `from:"LOW_LATENCY"`, `ph:"BALANCED"`, `iv:250` at about 10 min;
   - `dumpsys` shows interval 400;
   - logcat shows the `onAdvertisingEnabled(false)` → `(true)` gap: record it (K1 gap; the `offair=` value).
   - run (b) (review R1 b): the same with the phone **unplugged**, screen **off**, and
     `adb shell dumpsys deviceidle force-idle` after the SOS starts (`adb shell dumpsys deviceidle unforce` at the
     end). Expect the `phase` record, no `error` with `op:"watchdog"`, and record the `offair=` gap. A gap far
     above run (a) or a watchdog error means the per-operation wake lock does not cover the 3-step change.
5. **Low battery (K2) (review R14).** `AndroidBatteryReader` reads `BATTERY_PROPERTY_CAPACITY`, which comes from
   healthd. `dumpsys battery set level N` is believed to change only the BatteryService view (the sticky intent),
   so it may **not** move K2 **[unverified]**. The JSONL `bat` value shows what the reader really got, so the step
   checks itself:
   - (a) Quick check: `adb shell dumpsys battery unplug; adb shell dumpsys battery set level 25` during SOS; wait
     ≤ 5 min (next heartbeat). If the `update` record shows `bat:25`: expect `phase` to `LOW_POWER`, `iv:1000`;
     `set level 33` → still LOW_POWER; `set level 40` → back to the time phase. Then `adb shell dumpsys battery
     reset`.
   - (b) If `bat` still shows the real level, (a) did not reach healthd; use the method that really drives K2:
     discharge the phone to about 33 % (unplugged, screen on), start an SOS and keep it running unplugged until the
     real level crosses 30 % → at the next heartbeat `phase` to `LOW_POWER` with `bat` ≤ 30. Then plug in: at
     31–35 % it stays LOW_POWER, at ≥ 36 % it returns to the time phase. Record the `bat` values and `phase` lines.
   - (c) If neither is possible in the session, record that and rely on `IntervalPolicyTest` and
     `BleSosBroadcasterTest` (`lowBatteryInFirstTenMinutesSwitchesToLowPower`,
     `lowBatteryLatchHoldsBetween31And35Percent`, `lowBatteryLatchIsNotCarriedAcrossARestore`).
6. **In-place update:**
   - during SOS wait for a heartbeat;
   - JSONL `update` (`hb:true`, `seq` + 1) with no `stop`/`on_air` in between;
   - logcat has no `onAdvertisingSetStopped`;
   - `dumpsys` still shows one advertiser (setAdvertisingData in place) **[verify]**.
7. **Heartbeat lateness (screen off, unplugged, 30 min, no battery exemption):**
   - `update` records about every 5 min;
   - record `late` for each.
   - If any `late` > 120 000 ms, report it for Q3.
   - **Re-run after the §12.5 alarm (2026-12-07 result before it: 74 / 14 / 122 / 412 s, phase 41 s late).** Same
     setup (forced deep idle is the worst case; also try natural Doze, and once with the battery exemption).
     Expected: every heartbeat arrives (no gap longer than the Android allow-while-idle limit), `late` bounded by
     that limit: about 4 min per beat with a 9-min limit, up to about 10 min with a 15-min limit, near 0 when
     the phone is awake. Not "on time": the alarm is inexact even outside Doze. The 10-min phase change can be
     minutes late when it queues behind a heartbeat alarm. *(Correction 2026-12-07: measured max 225 s, see the result
     below.)* Record per beat: JSONL `update` `late`, logcat
     `sos broadcast alarm wake late=…ms` (proves the runtime receiver gets the alarm) and `sos heartbeat late=…`,
     and `adb shell dumpsys alarm | grep -B2 -A6 ALARM_WAKE` (one pending `ELAPSED_WAKEUP` alarm of the app while
     SOS is active, none after stop).
   - **Device re-run result (2026-12-07, e8d655f, forced deep idle, unplugged, screen off):** 3 alarm deliveries
     confirmed (`sos broadcast alarm wake`); `late` of the beats woken by the alarm 225 / 127 / 225 s (other beats
     62 s and the phase change 56 s, woken by other CPU wakes); bounded by the inexact window (see §12.5).
   - Optional with a second phone: the beacon stays visible while the screen is off.
8. **BT off/on (K5):**
   - quick-settings BT off during SOS → logcat `AdvertisingFailed(BLUETOOTH_OFF)`, the SOS screen shows the error,
     JSONL `interrupted`;
   - wait for one heartbeat → `update` with `air:false`;
   - BT on → JSONL `resumed` with the **same sid**, the seq of the last update, and the phase by elapsed time;
     the error clears; `dumpsys` shows exactly one advertiser.
9. **Process kill in SosActive:**
   - `adb shell kill <pid>` → restart (about 1 s [87R §5 step 7]);
   - JSONL `start` with the same sid and seq + 1;
   - `dumpsys` shows **one** advertiser, not two **[verify set cleanup on death]**.
10. **Permission revoke:**
    - `adb shell pm revoke com.connect.mobile android.permission.BLUETOOTH_ADVERTISE` in SosActive → the process is
      killed and restarted;
    - D8 alert, SOS screen error `PERMISSION_MISSING`, JSONL `error` (`err:"PERMISSION_MISSING"`);
    - grant again and open the app → broadcast resumes at the next heartbeat (≤ 5 min), or at once if Q2 (c) is
      approved.
11. **Rapid BT toggle (5× in 30 s)** → no crash; one advertiser at the end; the JSONL lines are well-formed.
    `ls -l files/` shows the log size.
12. **Optional (second phone with nRF Connect).** Scan for the S24+:
    - raw data is `17 FF FF FF 43 4E 11 …` and **no** `02 01 06` → settles C5 (24 bytes);
    - no device name;
    - the advertising interval is about 100 ms in the first 10 min;
    - the seq bytes (offset 7–8 of the manufacturer data) change every 5 min.
    This is not the K8 test: no #10 decode.
13. **Optional (single phone, HCI snoop).** **[verify that it is available on the Samsung user build]**
    - Developer options → "Enable Bluetooth HCI snoop log", toggle BT, run steps 1, 4 and 6;
    - then `adb bugreport` and open `btsnoop_hci.log` in Wireshark;
    - look at LE Set Extended Advertising Parameters (interval, legacy properties) and LE Set Extended Advertising
      Data (the 24- or 27-byte payload). This settles C5 without a second phone.

---

## 8. Implementation plan
- **Commits.** One implementer, so no parallel checkpoints. Branch `OSP-88` from main (K6); rebase on main after
  OSP-91 merges. Commits have no Claude attribution (K7) and no teammate files.
- **Usage limit: safe stop points.** Every checkpoint ends with a green command and a commit. The app keeps running
  on `LoggingSosBroadcaster` until 88.5, so any stop before that leaves main behaviour intact.

Checkpoints (commands run in `connect-mobile/`):
- **88.1** Shared radio mapping.
  - `readiness/system/BluetoothRadioStates.kt` + `BluetoothRadioStatesTest`; the probe uses it.
  - `timeout 900 ./gradlew testDebugUnitTest --tests 'com.connect.mobile.readiness.*'`
- **88.2** Pure policy and packet.
  - `BroadcastPorts`, `IntervalPolicy`, `RetryPolicy`, `PacketBuilder` + their tests + `BroadcastPurityTest`.
  - `timeout 900 ./gradlew testDebugUnitTest --tests 'com.connect.mobile.sos.broadcast.*'`
- **88.3** Log.
  - `BroadcastLog`, `JsonlBroadcastLog`, `JsonlBroadcastLogWriter` + `BroadcastLogTest`, `JsonlBroadcastLogWriterTest`.
  - Same command as 88.2.
- **88.4** Broadcaster actor.
  - `BleSosBroadcaster` + `BroadcastTestDoubles` + `BleSosBroadcasterTest`.
  - Same command as 88.2.
- **88.5** Android adapters and swap.
  - `AndroidBleAdvertiser`, `AndroidBluetoothStateSource`, `AndroidBatteryReader`.
  - `StandbyModule` wiring + `attach`; delete `LoggingSosBroadcaster`; comment updates (§6.2).
  - `timeout 1500 ./gradlew assembleDebug testDebugUnitTest lintDebug`
- **88.6** Only if Q2 = (b)/(c): the reducer change + `SosReducerTest`/`StandbySosControllerTest` cases.
  - `timeout 900 ./gradlew testDebugUnitTest --tests 'com.connect.mobile.sos.*'`
- **88.7** Full verification.
  - `timeout 1500 ./gradlew assembleDebug testDebugUnitTest lintDebug --rerun-tasks`
  - `timeout 1800 ./gradlew assembleDebugAndroidTest assembleRelease`
- **88.8** Independent review → fixes (K7). Then the §7.2 list on the S24+, then `docs/osp-88-report.md` (results,
  AC-01 gaps, the [verify] answers, K8 still open) → PR.

---

## 9. Risks and known limits
- **No long wake lock in SosActive (D18).** Only the per-operation broadcaster lock (≤ 10 s, also across the
  heartbeat round trip, re-review F1) and the countdown lock until the first broadcast result exist (§12.4 R1).
  - Heartbeat, phase and retry timers can be late in deep sleep, so battery and duration refresh late.
  - The beacon itself is believed to continue, because the controller is offloaded **[verify]** (stack-level
    evidence in step 7 over 30 min of forced deep idle; radio not scanned, K8).
  - Measured in step 7 (late up to 412 s); Q3 follow-up (§12.5): heartbeat and phase now have an inexact
    allow-while-idle alarm, so their lateness is bounded by Android's per-app limit (about 9 or 15 min in Doze
    **[verify]**), not removed. The retry ladder and the op watchdog have no alarm (a due retry is fired when the
    alarm wakes the CPU).
    *Correction 2026-12-07: the device re-run measured at most 225 s late; the 9/15-min figure does not apply (§12.5, "Device re-run").*
- **Samsung background limits.**
  - Without the battery exemption, the OS or Samsung "sleeping apps" may kill the process. The sticky restart (about
    1 s on the S24+ [87R §5]) brings back SOS with seq + 1 and a new set.
  - Force stop ends everything [87D §9].
- **OEM advertiser limits.** Other advertisers on the phone can cause `TOO_MANY_ADVERTISERS`. The ladder retries
  forever, and the user sees the error.
- **Phase-change gap.** A short off-air gap at each phase change (K1). There are at most 2 or 3 per SOS in normal
  use, more when the battery hovers around 30–35 % (the hysteresis limits flapping).
- **Battery reading.**
  - Some HALs return `MIN_VALUE`, handled by the fallback.
  - While charging the value rises, which is correct.
  - An unknown value gives packet battery 0 (Q4).
- **Wall-clock start time.** A clock change before a restore shifts the phase anchor and `sosDurationMin`. This is
  bounded by clamps and harmless to safety.
- **Seq gaps while BT is off.** These are visible to rescuers as missing seq numbers, which is by design.
- **The K3 race on OSP-91** (C9) could break AC-27 after wiring, unless Cansu's ViewModel sends after the write.
- **Old-set cleanup after process death** is assumed from the stack **[verify step 9]**. If it is wrong, two sets
  could advertise different seqs of the same sid until BT is toggled.
- **No 2-phone decode yet** (K8). The Jira AC "decoded cleanly by Ömer Faruk's phone" remains open in this delivery.
- **API 37** runtime is not testable on the S24+ (API 36). It is covered by compile and lint only.

---

## 10. Contradictions and notes (Jira ↔ plan ↔ OSP-87 design ↔ code)
| # | Finding | Resolution |
|---|---|---|
| C1 | Brief/README: `BroadcastStarted` / `BroadcastFailed`; code: `SosEvent.AdvertisingStarted` / `AdvertisingFailed(error)` (`SosEvent.kt:51/54`) | Code names used; nothing renamed |
| C2 | [J88] "stops within ≤ 5 s of 'I am safe'/Cancel"; in code `ImOk` acts only in Countdown, and the SosActive stop is `StopSos` (hold-to-stop) | Code followed ([87D C3]); AC-01 stop measured from `StopSos` |
| C3 | [J88] puts `SecureRandom` sessionId generation in #9 | Resolved by D10: #4 generates (`SeqPolicy.newSessionId`), #9 reads. Jira wording follow-up already passed on [87R §7] |
| C4 | [J88] "Rotate sessionId if seqNum reaches 65535" vs D11 "65535 broadcast once, then rotate" | D11 followed; exists at `SeqPolicy.kt:17–22` |
| C5 | [J88]/[P] "27 / 31 bytes" and `AdvertisementBudgetTest` count the Flags AD; a non-connectable legacy set is believed to carry no Flags (24 bytes) | Claimed as "≤ 27 / 31". On-air size **[verify]** step 12/13. Budget test unchanged; note to Kerem |
| C6 | [P:280] log "only sessionId, seqNum and event type" vs [J88] "without logging health bits" + the interval-transition log AC | Jira followed: phase, interval, battery, error and the clocks are also logged; health, consent mask, headcount and payload are never logged (§4.7.3) |
| C7 | [J88] "CSV/JSONL" | K4: JSONL |
| C8 | [87D §9] "OSP-88 must not clear `PERMISSION_MISSING` while the host is down" vs `SosReducer.kt:66` (`AdvertisingStarted` clears any error) | Open: **Q2** |
| C9 | [J88] "update immediately on … consent/profile change" + AC-27 "100 % of subsequent packets" vs `origin/OSP-91` `VictimProfileViewModel` sending `ProfileChanged` before `store.write()` completes | Not in OSP-88 (no store wiring yet). Must be fixed in Cansu's ViewModel before the K3 wiring; the user tells Cansu |
| C10 | [J88] "generate non-zero 32-bit sessionId" under "Frozen packet + 5-min heartbeat (Jira-K2)" | Jira-K2 is the protocol rule, not user decision K2; see the naming note at the top |
| C11 | [J88] "AdvertisingSet (API 26+)" | Matches minSdk 26; no compat path needed |
| C12 | [J88] "first 10 min" does not say from what | From SOS start (`startedAtEpochMs`, §4.2.3); not reset by rotation, restore or BT resume |
| C13 | The brief says "check whether SeqPolicy already rotates" | Yes: `sos/standby/SeqPolicy.kt:17–22`, tested in `SosReducerTest:226/235`, `SosRestoreTest:135` |

---

## 11. Open questions for the user (only points K1–K8 do not answer)
- **Q1 TX power level.**
  - The options:
    - (a) `TX_POWER_HIGH` (1 dBm) in every phase;
    - (b) `TX_POWER_MEDIUM` (−7 dBm, the Android default) in every phase;
    - (c) HIGH in LOW_LATENCY/BALANCED and MEDIUM in LOW_POWER.
  - **Recommendation: (a).** Range is what a rescuer needs. The interval (K2) is the main battery lever, and TX
    power changes far less. Neither Jira nor K2 mentions TX.
- **Q2 `advertisingError` two writers (C8).** The options:
  - (a) No change. `AdvertisingStarted` clears any error, including D8's `PERMISSION_MISSING` while the FGS host is
    down; the `standby_health` notification still shows the host problem.
  - (b) Small reducer change in OSP-87 code. `ReduceContext` gets `hostRunning`, and `AdvertisingStarted` clears
    `PERMISSION_MISSING` only when the host is running; it clears every other error as today.
  - (c) (b) plus: when `hostStarted` clears `PERMISSION_MISSING` in SosActive, it also emits
    `BroadcastStart(active)`. The broadcaster treats that as "ensure on air" and retries at once, instead of
    waiting up to 5 min for the K5 heartbeat retry. This is an extra trigger on top of K5; it removes nothing.
  - **Recommendation: (c).** It keeps the OSP-87 promise and makes the permission fix take effect in seconds. The
    cost is about 10 lines + tests in our own reducer and controller.
- **Q3 Timers in deep sleep.** The options:
  - (a) An `elapsedRealtime` ticker only, with lateness measured in step 7. No new permission.
  - (b) Also an inexact `AlarmManager.setAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP)` nudge at each heartbeat due
    time. It needs no permission; its Doze frequency limit is **[verify]**.
  - (c) A `PARTIAL_WAKE_LOCK` for the whole SosActive. That is a large battery cost and against the D18 spirit.
  - **Recommendation: (a) now.** Add (b) in a follow-up only if step 7 shows `late` > 2 min.
- **Q4 Packet battery when unreadable** (the protocol has no "unknown"). The options:
  - (a) The last good value in this session, else 0;
  - (b) last good, else 100;
  - (c) last good, else 50.
  - **Recommendation: (a).** A rescuer then treats the phone as critical; under-estimating is the safer error. This
    never affects the interval policy: unknown never enters LOW_POWER.
- **Q5 Our own `NOT_SUPPORTED` mappings after a Bluetooth off→on cycle.**
  - K5 fixes the case it names: `FEATURE_UNSUPPORTED` → `NOT_SUPPORTED` and `DATA_TOO_LARGE` are never retried.
    That stays as is.
  - K5 does not name two pre-call sources that this design also maps to `NOT_SUPPORTED`:
    `adapter.bluetoothLeAdvertiser == null` while the radio reads ON, and no `BluetoothAdapter`.
  - The options for those two sources only:
    - (a) treat them like `FEATURE_UNSUPPORTED`: never retried in this session;
    - (b) one attempt on each BT `ON` event, because the advertiser may be null for a moment around a radio
      restart; no timers or heartbeat retries.
  - **Recommendation: (b)** for a null advertiser, (a) for no adapter. It is at most one attempt per user BT toggle.

---

## 12. Decisions

### 12.1 User decisions K1–K8 (2026-12-06, binding; from [README])
- **K1** Payload updates in place via `setAdvertisingData`. An interval-phase change is `enable(false)` →
  `setAdvertisingParameters` → `enable(true)` on the **same** set, with the sessionId unchanged. Explained in the
  report. → §4.1.4
- **K2** Battery ≤ 30 % → LOW_POWER always, even in the first 10 min. Hysteresis: back above only at > 35 %. → §4.2
- **K3** Packet inputs (headcount + `HealthInfo`) come through a small port. For now "no profile": headcount 1,
  health 0x00. After Cansu's OSP-91 (`VictimProfileStore` + `toHealthInfo`) merges, wire it and re-check. → §4.5.3
- **K4** (option b) The broadcast log is JSONL in app-private `filesDir`, capped at 1 MB. On overflow the current
  file becomes `.1` and the previous `.1` is deleted, so at most 2 files (about 2 MB). Rationale in [README] and
  §4.7.1. → §4.7
- **K5** (option A)
  - A small `BluetoothAdapter.ACTION_STATE_CHANGED` receiver inside the broadcaster, registered only while
    SosActive. No standby-mode detection. It reuses the probe's STATE_* mapping, with no copy.
  - BT off → `AdvertisingFailed(BLUETOOTH_OFF)` (the brief's "BroadcastFailed", C1) + log "interrupted". BT on →
    a new set, the same sessionId, the phase from the elapsed time since SOS start, then `AdvertisingStarted`.
  - Transient start errors (TOO_MANY_ADVERTISERS, INTERNAL_ERROR): retry at 5 s / 15 s / 60 s, then on every 5-min
    heartbeat, never giving up.
  - PERMISSION_MISSING → show the error and retry on every heartbeat.
  - Permanent errors (FEATURE_UNSUPPORTED → NOT_SUPPORTED, DATA_TOO_LARGE) → no retry; show + log.
  - Identical consecutive errors are logged once, with a repeat count.
  - → §4.6
- **K6** A new branch `OSP-88` from current main; rebase after OSP-91 merges. → §8
- **K7** The orchestrator flow: design → approval → code → independent review → fixes → S24+ device test → report +
  PR. No Claude attribution in commits or the PR. → §8
- **K8** The 2-phone live test with Ömer Faruk comes later, in person; it is not part of the first delivery.
  → §1.2, §9

### 12.2 Design choices made in this note (within K1–K8; the user may override)
- **E1** `SosBroadcaster` is unchanged (amended by §12.4 R12: one default method `heartbeatUpdate`). Results flow back via `controller.send()`, and the sink is attached after
  construction (§3.5).
- **E2** The broadcaster is its own single-writer actor with generation tokens and one op in flight per set (§3.3,
  §3.6).
- **E3** Bytes are frozen per (sid, seq); every re-send uses the cache (§4.5.4).
- **E4** The heartbeat is 5 min after the **last** seq change. It also runs while BT is off and is the K5 retry
  point. It drops to 30 s after a degraded packet (§4.3).
- **E5** The phase anchor is the wall-clock delta at `start()`, then `elapsedRealtime`. The latch is not persisted
  (§4.2.3).
- **E6** The K3 port is `suspend` with a 1 s timeout, and it fails closed to `HealthInfo.NONE` (§4.5.3).
- **E7** Log fields: §4.7.3. No consent mask, headcount or payload. Error de-dup via a run summary.
- **E8** `LoggingSosBroadcaster` is deleted; its `AC01` logcat line lives on in `BleSosBroadcaster`.

### 12.3 New decisions (user, 2026-12-06; override §11 and any conflicting text above)
- **Q1 TX power = (a):** `TX_POWER_HIGH` in every phase (LOW_LATENCY, BALANCED and LOW_POWER).
- **Q2 `advertisingError` writers = (c):** `ReduceContext` gets `hostRunning`; `AdvertisingStarted` clears
  `PERMISSION_MISSING` only while the host is running and clears every other error as today; when `hostStarted`
  clears `PERMISSION_MISSING` in SosActive it also emits `BroadcastStart(active)`, which the broadcaster treats as
  "ensure on air" and tries at once.
  - Constraint: this re-issued start must NOT change sessionId or seq. It re-sends the frozen bytes of the current
    (sid, seq); it is not a new activation (AC "fresh sessionId per activation" stays true).
  - It is an extra trigger on top of K5, never a replacement: if that attempt fails, the normal K5 ladder for the
    error type applies (transient: 5 s / 15 s / 60 s, then every heartbeat; permission: every heartbeat;
    permanent: none).
  - The user accepted (c) on the condition that it contradicts neither the OSP-87 nor the OSP-88 Jira text; the
    orchestrator checked both descriptions on 2026-12-06: no conflict (OSP-87 asks to alert while the service is
    stopped / a permission is revoked; OSP-88 asks to auto-resume).
- **Q3 Deep-sleep timers = (a):** `elapsedRealtime` ticker only; no alarm, no wake lock. Heartbeat lateness is
  measured in the device test (§7.2) and reported; an allow-while-idle alarm is a follow-up only if lateness > 2 min.
- **Q4 Unknown battery in the packet = (a):** the last good value read in this session, else 0. Unknown never
  enters LOW_POWER.
- **Q5 = modified by the user (neither §11 option as written):**
  - `adapter.bluetoothLeAdvertiser == null` while the radio reads ON → **transient**: the same ladder as other
    transient errors (5 s / 15 s / 60 s, then every heartbeat, never give up), mapped to `INTERNAL_ERROR` (not
    `NOT_SUPPORTED`), because the user's rule is "transient → retry; only a permanent case shows 'not supported'".
  - No `BluetoothAdapter` at all → **permanent**: never retried, `NOT_SUPPORTED` shown and logged.
  - `FEATURE_UNSUPPORTED` and `DATA_TOO_LARGE` stay permanent as in K5.
- **Comment edit approved:** `sos/service/VictimSosService.kt` KDoc lines 44–45 (Eren's `TODO(#9)` lines) may be
  removed or reworded. Nothing else in that file changes; Kerem's lines are untouched.
- **C9 (OSP-91 `ProfileChanged` sent before `store.write()`)**: the user tells Cansu; it must be fixed before the
  K3 wiring, not in OSP-88.

### 12.4 Review fixes (user, 2026-12-06; after the independent review R1–R15; override any conflicting text above)
- **R1 (High) — approved (a) + (b).** This narrowly amends D18 and §12.3 Q3 ("no wake lock"): there is still no
  wake lock for the whole SosActive and no timer ever holds one.
  - (a) Countdown expiry (`expireOrHelp`: `CountdownExpired`, the expire token, `NeedHelp`) emits the new effect
    `DisarmCountdownKeepWakeLock`: the timer is cancelled but the countdown lock is **not** released. The
    controller releases it on the first `AdvertisingStarted` or `AdvertisingFailed`, or when the state leaves
    SosActive (`StopSos`), whichever comes first. It stays bounded by its existing timed acquire (remaining +
    `WAKE_LOCK_MARGIN_MS` = 15 s); no longer lock is taken. `ManualSos` from Countdown and every other OSP-87
    transition are unchanged.
  - (b) New pure port `BroadcastWakeLock` and `system/AndroidBroadcastWakeLock` (`PARTIAL_WAKE_LOCK`
    `connect:sos-broadcast`, timed, reference counting off, ≤ 10 s per acquire). It covers every multi-step or
    asynchronous broadcaster operation: session start and recovery starts, each step of the K1 phase change, data
    updates and every retry attempt. It is released when the operation completes, fails, is superseded or stale,
    or on stop, and is never held between operations (§3.3).
  - **Re-review F1 (user, 2026-12-07) — approved.** The one exception to "never between operations" is the
    heartbeat round trip: the broadcaster lock is renewed at the heartbeat tick and kept until the controller's
    `Update(heartbeat = true)` and its operation end, or `Stop` / end of session, at most 10 s per acquire; with no
    update it expires by itself and the next command clears the wait (§3.3, §4.8). The BT-ON receiver hop stays
    unlocked (not approved).
- **R2 (Medium).** The actor never dies: a `CancellationException` is rethrown only when the actor's own scope is
  no longer active (otherwise it is a command or input failure, fail closed). The packet build catches every
  `Exception`. The heartbeat is armed before the build. A failed build reports `AdvertisingFailed(INTERNAL_ERROR)`
  (if no other error is shown) and a JSONL `error` with `op:build` instead of leaving a silent session.
- **R3.** A build failure is not a permanent session error (no `s.error`, no ladder); old bytes stay; the 30 s
  heartbeat rebuilds; the next successful data op sends `AdvertisingStarted`.
- **R4 — fix.** Own size check before Android (manufacturer AD 4 + data > 31 bytes → `DATA_TOO_LARGE`,
  permanent; Flags not counted). Every `IllegalArgumentException` thrown by Android (`startAdvertisingSet`,
  `setAdvertisingData`, `setAdvertisingParameters`, enable) is transient `INTERNAL_ERROR` (5 s / 15 s / 60 s, then
  every heartbeat). The callback status `ADVERTISE_FAILED_DATA_TOO_LARGE` stays permanent (K5).
- **R5.** `BLUETOOTH_OFF` only when the radio is really off: a re-read that says ON makes it transient
  `INTERNAL_ERROR`; an unreadable radio (`UNKNOWN`) still attempts (the adapter checks the radio itself).
- **R6.** The consecutive-failure count is per error class.
- **R7.** A success does not reset the ladder; losing a set that was on air for ≥ 60 s does (§4.6.4).
- **R8.** `stopped` + `AC01 stopped` on every stop path: at once with no set or a set still starting, otherwise on
  the callback or after 2 s (§4.7.4).
- **R9 — fix.** While the host is not running, `PERMISSION_MISSING` is kept on any `AdvertisingFailed` (and, as
  before, on `AdvertisingStarted`). Q2 (c) is unchanged: `hostStarted` clears it and emits `BroadcastStart(active)`
  with the same sessionId/seq (§4.6.5).
- **R10 — not touched.** `FakeSosController.kt` (Kerem) still clears every error on `AdvertisingStarted` and has no
  `hostStarted` ensure; aligning it needs Kerem's approval. Recorded as a note for Kerem.
- **R11.** Tests added (§7.1): the pure set spec (legacy, non-connectable, non-scannable, no name, no TX field,
  `TX_POWER_HIGH`), adapter rules, phase-change edge cases and a real controller + broadcaster integration test.
  §7.2 step 1 now records the `dumpsys` flags (mandatory).
- **R12.** `SosBroadcaster.heartbeatUpdate()` (default = `update`) and `BroadcastUpdate(heartbeat)`; only the
  heartbeat's own update is logged `hb`/`late` and is the K5 heartbeat retry point. This amends E1
  ("`SosBroadcaster` is unchanged") by one default method.
- **R13.** Callbacks on a dedicated `HandlerThread` through the `Handler` overload (§3.3, §4.1.1).
- **R14.** §7.2 step 5 checks itself through the JSONL `bat` value and has a real-discharge method.
- **R15.** A failed log rotation truncates the current file, so logging does not stop for the rest of the process.

### 12.5 Q3 follow-up: allow-while-idle alarm (user, 2026-12-07; amends §12.3 Q3 (a), which stays as history)
- **Evidence (S24+ device test, forced deep idle, unplugged, screen off, no battery exemption, 30 min).** Heartbeats
  due 12:08:09 … 12:33:09 arrived as 4 coalesced updates with `late` = 73 977 / 14 464 / 121 822 / 412 193 ms; the
  10-min phase change was 41 s late. Two values exceed the 2-min threshold of §12.3 Q3. `dumpsys power` showed no
  `connect:*` wake lock events during the forced idle (partial wake locks of non-allowlisted apps are ignored in
  Doze: the Doze page lists wake locks as ignored [docs-D]). The beacon itself never stopped.
- **Decision (user):** §11 Q3 option (b), an inexact allow-while-idle alarm. No exact alarm, no new permission, no
  long wake lock (D18 and R1 unchanged).
- **Design.**
  - Port `BroadcastWakeAlarm { schedule(atElapsedMs, onWake); cancel() }` in `BroadcastPorts.kt`, one pending alarm,
    `schedule` replaces. `onWake` is supplied by the broadcaster, so the lock-and-nudge logic is pure and JVM-tested.
  - Adapter `system/AndroidBroadcastWakeAlarm`: `setAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP, at, pi)`;
    `pi = PendingIntent.getBroadcast(…, Intent(private action).setPackage(packageName),
    FLAG_IMMUTABLE | FLAG_UPDATE_CURRENT)`; the receiver is registered at runtime with
    `ContextCompat.registerReceiver(…, RECEIVER_NOT_EXPORTED)` on the first `schedule` and unregistered on
    `cancel`; every exception is swallowed and logged. `onReceive` (main thread) only calls `onWake`.
  - `onWake` sets an `alarmWakePending` flag, acquires the existing `BroadcastWakeLock` (≤ 10 s) and sends
    `Cmd.AlarmWake`. While the flag is set the actor does not release the lock, which narrows the window in which
    a command that ends between `onReceive` and `AlarmWake` could let the CPU sleep before the alarm is handled
    (the flag read and the release are not atomic, so a very small residual window remains).
  - Actor: one `syncAlarm()` at the end of every command (before `syncWake()`) and in `endSession`: the alarm is
    the earliest due time of the armed HEARTBEAT and PHASE timers; none (no session) → cancel; Android is called
    only when that time changes. `AlarmWake` takes a fresh lock, logs `sos broadcast alarm wake late=<ms>`, and
    fires every timer whose due time ≤ `elapsedRealtime` (in due order) through `onTimer` with its current
    token, cancelling its ticker job; a ticker that catches up later, or a `TimerFired` already queued, has a
    stale token and is dropped. The lock is released by `syncWake` (or kept for the F1 heartbeat round trip).
  - The degraded 30 s heartbeat also gets the alarm; Android throttles it in Doze.
  - Wiring: `StandbyModule` passes `AndroidBroadcastWakeAlarm(appContext, log)`.
- **Android facts used.**
  - [docs-A] `AlarmManager.setAndAllowWhileIdle`: "not more than about every minute" in normal operation; in
    low-power idle "such as 15 minutes"; after dispatch the app is added to the temporary power exemption list
    for about 10 s so it can take wake locks — verified in the docs (developer.android.com/reference/android/app/AlarmManager,
    read 2026-12-07). The 10 s matches the broadcaster's ≤ 10 s lock.
  - [docs-D] Doze page: allow-while-idle alarms fire "once per nine minutes, per app" at most; wake locks are
    ignored in Doze — docs (developer.android.com/training/monitoring-device-state/doze-standby). The two pages give
    9 vs 15 min; which applies on Android 16 / One UI is **[verify on device, step 7 re-run]**.
  - [docs-S] Schedule-alarms page: `setAndAllowWhileIdle` never fires before the trigger time; it is always
    batchable (docs-A), so it is not "on time" outside Doze either.
  - No permission: `SCHEDULE_EXACT_ALARM` applies only to exact alarms (docs-A) — docs. `set*` with the same
    PendingIntent replaces the earlier alarm (filterEquals), `cancel(pi)` removes it (docs-A).
  - **[unverified]** The per-app quota constants in current AOSP `AlarmManagerService`, whether other
    allow-while-idle alarms of the app (e.g. inside WorkManager) share the quota, and whether apps with the
    battery exemption get a much shorter limit (older AOSP used a short limit for power-save-allowlisted apps).
  - **[unverified]** A PendingIntent broadcast sent by AlarmManager reaches a `RECEIVER_NOT_EXPORTED` runtime
    receiver (it is sent with the app's own identity). Device check: the `alarm wake late=` logcat line. On
    API 26–32 `ContextCompat` emulates `RECEIVER_NOT_EXPORTED` with a signature permission; the S24+ (API 36)
    cannot exercise that path **[unverified]**.
- **Not covered.** The K5 retry ladder (5 s / 15 s / 60 s), the op watchdog and the stop-confirm wait have no
  alarm; they still fire at the next CPU wake (a due retry or watchdog is also fired when an `AlarmWake` arrives).
  After process death a pending alarm may still be delivered, but there is no receiver (runtime-only), so it is
  dropped; the restore's `start()` sets a new one with the same PendingIntent, which replaces it. Force stop and
  reboot clear alarms.
- **Expected effect.** In deep Doze the heartbeat cadence becomes the Android limit (about 9 min, or 15 min)
  instead of "next unrelated CPU wake": `late` about 4 min (or 10 min) per beat rather than unbounded; the phase
  change can wait behind a heartbeat alarm. Re-measure in §7.2 step 7.
- **K7 / scope.** No manifest, permission, catalog or build change: the alarm is inexact (no
  `SCHEDULE_EXACT_ALARM`, which `ManifestComponentsTest` forbids) and the receiver is runtime-only. Files:
  `BroadcastPorts.kt`, `BleSosBroadcaster.kt`, `system/AndroidBroadcastWakeAlarm.kt` (new), `StandbyModule.kt`,
  tests `BroadcastTestDoubles.kt`, `BroadcastWakeAlarmTest.kt` (new); all Eren's.

**Device re-run (2026-12-07).** Step 7 was repeated on the S24+ (SM-S926B, Android 16 / API 36) with build e8d655f:
forced deep idle, unplugged, screen off, about 30 min.
- The alarm was delivered 3 times (`dumpsys alarm` ALARM_WAKE at 18:23:33, 18:30:40, 18:45:27, each with
  `sos broadcast alarm wake` in logcat), so the runtime `RECEIVER_NOT_EXPORTED` receiver does get it (the
  [unverified] item above is now verified on API 36; API 26–32 is still unverified).
- Measured lateness: 225 / 127 / 225 s for the alarm-woken heartbeats (62 s and the 10-min phase change at 56 s were
  woken by other CPU wakes). It equals 0.75 x the delay, the inexact-alarm window (`dumpsys alarm`: window +3m44s
  for a 5-min alarm). The worst case for a 5-min heartbeat is 225 s. Before the alarm: 74 / 14 / 122 / 412 s.
- **Correction (the earlier text is kept as history):** the "about 9 min in Doze" (or 15 min) expectation in §4.3,
  §7.2 step 7, §9 and above does not apply to this app. The device reports `allow_while_idle_quota=72` per hour for
  this targetSdk (a 7 per hour compat limit applies only to old targetSdk), so the quota is not the limit. The
  lateness is the inexact window.
- **User decision 2026-12-07: accepted, no further fix; the 2-min threshold of Q3 is superseded.** An earlier-aim
  alarm (now + (due - now) / 1.75) was considered and rejected.
