# OSP-102 Design Note: RelayEngine and RelayService (scan → validate → re-advertise in a foreground service)

Jira: OSP-102 (Sprint 6 story S6-3, FR-RL-03/04/05/06, epic OSP-98 "E4: Multi-Hop BLE Relay", labels RSCH-2-2, TEST-2,
4 SP, assignee Eren). Depends on S6-1 (OSP-100, merged), S6-2 (OSP-101, merged), S6-8 (OSP-107, **merged**).
Blocks S6-4 (OSP-103), S6-9 (OSP-108), S6-6.
Base: main 8e1a413 (= OSP-100 + OSP-101 + OSP-104 + OSP-106 + OSP-107 merged). Work branch: `OSP-102`.

**Status.** Approved by the story owner (2026-12-15; D2 on 2026-12-17). The decisions are in §11. Every
teammate-owned file the design touches is in §5.4, with the exact change. 102.1–102.3 are implemented.

**Source tags**
- **[J102]**: the OSP-102 Jira description (source of truth). "item n" = Implementation details n.
- **[J103]**: OSP-103 (S6-4), read only for what it expects from S6-3. **[J107]**: OSP-107 (S6-8). **[J98]**: the
  epic (K2, K3, K4, K6, K8, K10, K14, K15/K17).
- **[V6]**: the Sprint 6 document v6 (`documents/OSP_Sprint6_Jira_Storyleri_v6(1).docx`: S6-3, S6-9, §6.1–6.7,
  K1–K19). Where Jira and v6 differ, the Jira text wins; v6 extras are added (§11 D-V6).
- **Code**: a path relative to `app/src/main/java/com/connect/mobile/` unless another root is given. Line numbers
  are from main c93d71a for `relay/` and `sos/` (unchanged at 8e1a413) and from 8e1a413 for `ble/scan/`,
  `rescuer/` and `AppContainer.kt`.
- **[api37]**: constant checked with `javap` in `~/Android/Sdk/platforms/android-37.0/android.jar`.
- **UNVERIFIED**: an Android behaviour or a fact that is not settled from the code on disk. Each one names where it is
  checked.
- The relay log schema (§6.4 of [V6]) is owned by S6-4. This story only makes sure the engine events carry every
  field S6-4 needs (§3.2).

**Comment language.** Same as OSP-100/101/88: KDoc and comments in new Kotlin files in Turkish, identifiers in English.
Log strings, this document and commit messages in English. No Claude attribution in commits or the PR.

---

## 1. Summary and scope

### 1.1 Summary
The working relay pipeline, run in its own foreground service (K10):

```
ble.scan AndroidBleScanner (hardware ScanFilter 0xFFFF + "CN")   ← AppContainer.bleScanThrottle (S6-8, one instance)
   │ onFrame(companyId, data, rssi)   [binder/main thread]
   ▼
Channel<Frame>(256, DROP_OLDEST)
   ▼  (one processing coroutine)
RelayHeaderParser.parse → relayAccepts(hop) [S6-9 seam] → RelayDedupCache.firstSeen → RelayRules.decide
   → RelayRules.rewrite → RelayScheduler.offer
   ▼  (one advertising coroutine, one slot, K8)
RelayScheduler.due → BleAdvertiserPort.start(gen) → txWindowMs → stop(gen) → RelayScheduler.onTransmitted
```

### 1.2 In scope ([J102])
1. `relay/RelayEngine.kt` (pure Kotlin) + `relay/RelayEngineEvent.kt`.
2. Advertising with one slot (K8), the victim's legacy packet shape, the victim's TX power level.
3. Reuse of `AndroidBleAdvertiser` + `LegacyAdvertisement` (a **second instance**, §6.3).
4. Filtered scanning through `ble.scan.BleScannerPort` and the app-wide `AppContainer.bleScanThrottle` (S6-8).
5. `relay/system/RelayService.kt`: `connectedDevice` FGS, notification 9103 on channel `relay_service`.
6. `relay/RelayServiceLauncher` (interface) + Android implementation; AppContainer wiring.
7. Manifest service entry; `ManifestComponentsTest` update. No new permission.
8. No self-filter (K4 + dedup cover own packets/echoes).
9. This design adds one pure helper, `relay/RelayRunner.kt`. It owns the engine job so that S6-4 can await a stop
   (§3.6, Q3).

### 1.3 Out of scope ([J102] "Out of scope")
- When to start or stop (battery, SOS, Bluetooth, permission) and `relay_log.jsonl`: S6-4. The UI: S6-5.
- Multiple advertising slots (K8: config only, 1 slot). Boot auto-start (not in the SOW).
- The `ble/scan` package itself: S6-8 (Ömer Faruk, merged). This story only consumes it (§5).
- The S6-9 experiment hooks (`experiment/ExperimentHooks`, `DropReason.EXP_FILTER`): S6-9 (OSP-108). This story
  only provides the `relayAccepts(hop)` seam (§4.3).
- Replacing `FakeRelayController` with the real controller: S6-4.

---

## 2. Verified facts from the code

### 2.1 Relay core (OSP-100/101, Kerem; OSP-104, Cansu)
| # | Fact | Where |
|---|---|---|
| F1 | `RelayHeaderParser.parse(companyId: Int, manufacturerData: ByteArray?): RelayParseResult`. It is a stateless `object` and thread-safe. It never throws. | `relay/RelayHeaderParser.kt:48`, `:25` |
| F2 | `sealed interface RelayParseResult { data class Ok(val header: RelayHeader); data class Rejected(val reason: RejectReason) }`. `RejectReason` is `protocol.RejectReason`. | `relay/RelayHeaderParser.kt:7-11` |
| F3 | The parser reads only indices 0..9 (`LAST_HEADER_INDEX = ROUTING_INDEX = 9`). It rejects with `HOPS_EXCEEDED` when hop > `MAX_HOPS` (5) and with `ROUTING_ZERO` when ttl = hop = 0. | `relay/RelayHeaderParser.kt:39-42`, `:77-78` |
| F4 | `RelayHeader(version, segIdx, segTotal, sessionId: Long, seq, ttl, hop)`; `key: RelayKey(sessionId, seq, segIdx)`; hop is **not** in the key. | `relay/RelayHeader.kt:16-33` |
| F5 | `RelayRules.decide(header, config): RelayDecision`. `RelayDecision.Forward(ttl, hop)` holds the **new** values (ttl−1, hop+1). `RelayDecision.Drop(why: DropReason)`. TTL is checked before the hop limit. | `relay/RelayRules.kt:6-11`, `:52-56` |
| F6 | `RelayRules.rewrite(manufacturerData, newTtl, newHop): ByteArray` returns a new array; only index 9 changes. It throws `IllegalArgumentException` for size ≠ 20, ttl ∉ 0..15, hop ∉ 1..5. After `Forward` these preconditions always hold. | `relay/RelayRules.kt:66-75` |
| F7 | `enum class DropReason { TTL_EXHAUSTED, HOP_LIMIT, RATE, STALE, QUEUE_FULL, PARSE }`. The scheduler never produces `RATE`. | `relay/RelayRules.kt:19-37`; `relay/RelayScheduler.kt:52-53` |
| F8 | `RelayDedupCache(capacity, expiryMs).firstSeen(key, nowMs): Boolean` (true = first time, recorded). Not thread-safe ("motor tek bir coroutine'den çağırır"). The clock must be elapsedRealtime-based. | `relay/RelayDedupCache.kt:21`, `:36`, `:16` |
| F9 | `RelayScheduler(config, random: kotlin.random.Random)` is **pull-based with explicit time**. There is no `next()` (see M1). API: `offer(item: RelayItem, nowMs): OfferResult`, `due(nowMs): RelayTx?`, `onTransmitted(tx, nowMs)`, `nextWakeAtMs(): Long?`, `pendingCount()`, `clear()`. No coroutines and no clock inside. | `relay/RelayScheduler.kt:83`, `:115`, `:141`, `:162`, `:179`, `:185`, `:191` |
| F10 | `OfferResult = Accepted \| Replaced(oldSeq) \| Dropped(why: DropReason)` (STALE or QUEUE_FULL). | `relay/RelayScheduler.kt:19-28` |
| F11 | `RelayItem(key, ttl, hop, data)` and `RelayTx(key, attempt, data)`. `onTransmitted` matches by identity (`===`). `due` returns null while one tx is in flight (one slot). The first tx is at accept + jitter. Each next tx is at the previous **end** + jitter. | `relay/RelayScheduler.kt:13`, `:36`, `:46-49`, `:141-152`, `:162-171` |
| F12 | The scheduler is not thread-safe; "motor bütün çağrıları tek bir coroutine'den yapar". | `relay/RelayScheduler.kt:60-61` |
| F13 | A run cancelled inside a tx window cannot call `onTransmitted`. Reusing the same scheduler without `clear()` leaves the slot full forever. Scheduler and dedup must both be cleared or both recreated. | `relay/RelayScheduler.kt:76-79` |
| F14 | `RelayConfig` fields and defaults: `hopLimit = SosProtocol.MAX_HOPS (5)`, `retransmissions = 3`, `txWindowMs = 2_000`, `jitterMinMs = 100`, `jitterMaxMs = 1_000`, `perSessionMinIntervalMs = 5_000`, `maxPending = 32`, `dedupCapacity = 1_024`, `dedupExpiryMs = 1_800_000`, `advPhase = AdvPhase.LOW_LATENCY`, `scanMode = RelayScanMode.BALANCED`, `batteryPollMs = 60_000`. `RelayConfig.DEFAULT`. They match K6 [J98]. `hopLimit` range is 3..5. | `relay/RelayConfig.kt:36-49`, `:89`, `:51` |
| F15 | `enum class RelayScanMode { LOW_POWER, BALANCED, LOW_LATENCY }`. KDoc: the mapping to `ScanSettings.SCAN_MODE_*` "S6-3'te relay/system/ altında yapılır". | `relay/RelayConfig.kt:6-14` |
| F16 | `RelayState.Active(forwardedCycles, duplicates, dropped)`; `SuspendReason.ADVERTISER_ERROR`, `SCANNER_ERROR` already exist (for S6-4). | `relay/RelayController.kt:35`, `:46-67` |
| F17 | `RelayPurityTest` lets `relay/` (except `relay/system/`) import from the app only: `relay.*`, `protocol.*`, and exactly `sos.SosState`, `mode.AppMode`, `sos.broadcast.AdvPhase`. **Importing `BleAdvertiserPort` or `ble.scan.BleScannerPort` from `relay/` fails this test today** (M6). | `test/.../relay/RelayPurityTest.kt:24-34`, `:42-56` |
| F18 | Test helpers: `FixedRandom(vararg values)` (FixedRandom(100) = always 100) and `ManualClock` (does **not** advance with `delay`, so it is unusable for engine tests in `runTest`). Both are `internal`, in the test source set. | `test/.../relay/RelayTestDoubles.kt:65`, `:81` |
| F19 | `AppContainer.relayController = FakeRelayController()` (S6-4 replaces it). `relayConsentStore` is a `private val`. | `AppContainer.kt:163`, `:167` |

### 2.2 Victim advertiser (OSP-88, Eren's own code)
| # | Fact | Where |
|---|---|---|
| F20 | `BleAdvertiserPort.start(generation: Int, params: AdvParams, manufacturerData: ByteArray, callbacks: BleCallbacks): BleFailure?`. null means "requested, the result comes through callbacks". `stop(generation): BleFailure?` never throws and does nothing for an unknown generation. It also has `setData`, `setEnabled`, `setParams` (unused by the relay). | `sos/broadcast/BroadcastPorts.kt:72-80` |
| F21 | `BleCallbacks { onStarted(gen, status: BleStatus, txDbm); onDataSet; onParamsUpdated; onEnabled; onStopped(gen) }`. "Herhangi bir iş parçacığından" (any thread). | `sos/broadcast/BroadcastPorts.kt:60-66` |
| F22 | `AdvParams(phase: AdvPhase, txPowerLevel: Int)`. | `sos/broadcast/BroadcastPorts.kt:13` |
| F23 | `BleStatus { SUCCESS, DATA_TOO_LARGE, TOO_MANY_ADVERTISERS, ALREADY_STARTED, INTERNAL_ERROR, FEATURE_UNSUPPORTED, UNKNOWN }`. | `sos/broadcast/BroadcastPorts.kt:16-24` |
| F24 | `sealed interface BleFailure { Status(status), NoAdapter, NoAdvertiser, RadioNotOn, PermissionDenied, IllegalArgument, IllegalState, Watchdog, Other }`. An `onStarted` error status can therefore be carried as `BleFailure.Status(status)`, and a missing callback as `BleFailure.Watchdog`. | `sos/broadcast/BroadcastPorts.kt:27-54` |
| F25 | TX power: `BleSosBroadcaster.TX_POWER_HIGH_DBM = 1`, a public `const` in a public companion. It is the `txPowerLevel` default and is used as `AdvParams(s.phase, txPowerLevel)`. Its value equals `AdvertisingSetParameters.TX_POWER_HIGH = 1` [api37]. The name says "DBM", but it is a **level constant**, not dBm (M3). | `sos/broadcast/BleSosBroadcaster.kt:1005`, `:64`, `:526` |
| F26 | `AndroidBleAdvertiser(context: Context, log: AppLogger)`. It is **not** coupled to the victim notification, the wake lock or `BleSosBroadcaster` state. Its only state is a per-instance `GenerationTable` and a lazy per-instance `HandlerThread` "connect-ble-callbacks". The set is always legacy, non-connectable, non-scannable, with no name and no TX field (`LegacyAdvertisement`). | `sos/broadcast/system/AndroidBleAdvertiser.kt:38-45`, `:79-120`, `:194-213` |
| F27 | `GenerationTable` is keyed by generation **per instance**. `put` overwrites the same key and prunes keys older than `gen − 16`. `stop(gen)` keeps the entry until `onAdvertisingSetStopped`, so a late success can be stopped again. **Sharing one instance between victim and relay would make their generation numbers collide** (both counters start at 1): `stop(1)` from one side could stop the other side's set. A second instance is required (§6.3). | `sos/broadcast/system/BleAdvertiserRules.kt:56-77`; `AndroidBleAdvertiser.kt:97`, `:158-169` |
| F28 | On a synchronous start failure the table entry is removed, so a following `stop(gen)` is a no-op returning null. | `AndroidBleAdvertiser.kt:118` |
| F29 | `BleSosBroadcaster` stops a stray late `onStarted(SUCCESS)` of an old generation with `radio.stop(gen)`. It uses a 5 s op watchdog (`OP_TIMEOUT_MS`) and waits up to `STOP_CONFIRM_MS = 2_000` for `onStopped`. The relay copies the stray-stop rule (§4.5). | `BleSosBroadcaster.kt:535-546`, `:992`, `:996` |
| F30 | `StandbyModule` creates the victim's `AndroidBleAdvertiser(appContext, log)`. The KDoc at `AndroidBleAdvertiser.kt:42` says "tek örnek, StandbyModule". That comment becomes inaccurate with a relay instance (own file; one comment line fix). | `sos/standby/StandbyModule.kt:62` |
| F31 | `AdvPhase.LOW_LATENCY(interval 160, 100 ms)`. Over a 2 s window that is about 20 advertising events. | `sos/broadcast/IntervalPolicy.kt:7-11` |
| F32 | Test fake `FakeBleAdvertiser` (public, `test/.../sos/broadcast/BroadcastTestDoubles.kt:27`) records `starts` (gen, params, data) and `stops`. `startFailures` is a queue of synchronous results. It does **not** deliver `onStarted` by itself (`completeStart()` is manual, `:87`) and records **no timestamps**. | `BroadcastTestDoubles.kt:27-98` |

### 2.3 Shared scanner (OSP-89 + OSP-107, Ömer Faruk; merged in 8e1a413)
| # | Fact | Where |
|---|---|---|
| F33 | `interface BleScannerPort { fun start(onFrame: (companyId: Int, manufacturerData: ByteArray?, rssi: Int) -> Unit, onError: (errorCode: Int) -> Unit): Boolean; fun stop() }`. It has **no scan request parameter**: no filter and no scan mode (M4). | `ble/scan/BleScannerPort.kt:8-15` |
| F34 | `AndroidBleScanner(context, logger = AppLogger.NONE, scanMode: Int = ScanSettings.SCAN_MODE_BALANCED)`; `init` rejects an invalid mode. The `ScanFilter` is built **inside** `start` (`setManufacturerData(SosProtocol.COMPANY_ID, SosProtocol.magic(), SosProtocol.magicMask())`), with `CALLBACK_TYPE_ALL_MATCHES`, `MATCH_MODE_AGGRESSIVE`, report delay 0. `start()` first calls `stop()`. It returns false if the adapter is missing or disabled, or on `SecurityException`/`IllegalStateException`. The data is copied (`copyOf()`). `onScanFailed(code)` → `onError(code)`. | `ble/scan/system/AndroidBleScanner.kt` |
| F35 | `AndroidBleScanner` has no throttle. **The throttle is applied by the caller**: `RescuerScanController` takes `throttle: ScanStartThrottle` and calls `tryAcquire` before every `scanner.start` (M5). | `rescuer/scan/RescuerScanController.kt:55`, `:240-241` |
| F36 | `ScanStartThrottle(maxStarts = 5, windowMs = 30_000)` (defaults now in its own companion): `tryAcquire(now): Boolean`, `nextAllowedDelayMs(now): Long`, `remainingStarts(now): Int`, `reset()`. Thread-safe: every method is `synchronized(lock)` (M7). If the newest timestamp is later than `now` (clock went back), it clears all entries. | `ble/scan/ScanStartThrottle.kt` |
| F37 | `ScanRestartPolicy(restartIntervalMs = 20 min, retryBackoffMs = 5_000, maxRetryBackoffMs = 60_000)`: `nextPeriodicDelayMs(throttleDelay)`, `nextFailureRetryDelayMs(consecutiveFailures, throttleDelay)` (5, 10, 20, 40, 60 s). | `ble/scan/ScanRestartPolicy.kt` |
| F38 | `AppContainer.bleScanThrottle: ScanStartThrottle` is **one app-wide public instance** (AC-S6-8.4) and is already passed to `RescuerScanController(throttle = bleScanThrottle)`. Its KDoc says the relay scanner shares it from S6-3 on. The rescuer builds its own inline `AndroidBleScanner(appContext, log)`. The rescuer clock is `monotonicClock::elapsedRealtimeMillis`. | `AppContainer.kt:305`, `:310-321` |
| F39 | The frame channel pattern is `Channel<RawFrame>(capacity = 256, onBufferOverflow = DROP_OLDEST)`, fed by `trySend` from the scanner callback and drained by one consumer coroutine. | `RescuerScanController.kt:131` |
| F40 | Test `FakeScanner` exists but is `private` inside `RescuerScanControllerTest`. The relay needs its own fake. | `test/.../rescuer/scan/RescuerScanControllerTest.kt:62` |
| F41 | `ScanSettings.SCAN_MODE_LOW_POWER = 0`, `BALANCED = 1`, `LOW_LATENCY = 2`. `ScanCallback.SCAN_FAILED_*` = 1..6 (2 = APPLICATION_REGISTRATION_FAILED). [api37] | android.jar |

### 2.4 Services, notifications, manifest, strings
| # | Fact | Where |
|---|---|---|
| F42 | Notification IDs in use: 9101 `standby_service`, 9102 `standby_health`, 9201 `sos_alerts`, 9301 `rescuer_scan`. **9103 and `relay_service` are free.** | `sos/standby/system/StandbyNotifications.kt:145-148`; `ui/sos/SosAlertNotifier.kt:87-88`; `rescuer/scan/system/RescuerScanNotifications.kt:95-96` |
| F43 | FGS pattern (OSP-87 L2, OSP-89). Run the gate first. If blocked: below API 34, `startForeground` and then stop; on 34+, stop **without** `startForeground` (otherwise `SecurityException`). `ServiceCompat.startForeground(..., FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)` is wrapped in try/catch for `IllegalStateException` (API 31+ `ForegroundServiceStartNotAllowedException`) and `SecurityException`. The FGS type is passed only on API 29+. | `rescuer/scan/RescuerScanService.kt:78-91`, `:131-156`; `sos/service/VictimSosService.kt:70-85`, `:127-140` |
| F44 | Notification builder pattern: `IMPORTANCE_LOW` channel, `setOngoing`, `setOnlyAlertOnce`, `FOREGROUND_SERVICE_IMMEDIATE`, content intent `PendingIntent.getActivity(MainActivity, FLAG_UPDATE_CURRENT \| FLAG_IMMUTABLE)`. | `RescuerScanNotifications.kt:28-92` |
| F45 | Strings that already exist (EN + TR): `relay_channel_name`, `relay_notification_title`, `relay_notification_text`, `relay_notification_suspended` (the last one is for S6-4). `RelayStringsParityTest.s63NotificationKeysExist` already asserts them. No channel-description string exists (the rescuer channel has one). | `res/values/strings_relay.xml:4-7`; `test/.../security/RelayStringsParityTest.kt:37-45` |
| F46 | `R.drawable.ic_relay` exists (24dp vector, solid `#FF000000` fill, so it is usable as an alpha-only notification small icon; checked visually in T-3.13). | `res/drawable/ic_relay.xml` |
| F47 | Manifest: FGS entries `VictimSosService` and `RescuerScanService` (`exported=false`, `connectedDevice`), lines by Kerem (OSP-84). All needed permissions are declared: BLUETOOTH_SCAN (neverForLocation), ADVERTISE, CONNECT, FINE_LOCATION (maxSdk 30), FOREGROUND_SERVICE(_CONNECTED_DEVICE), POST_NOTIFICATIONS, WAKE_LOCK. | `app/src/main/AndroidManifest.xml:17-42`, `:104-114` |
| F48 | `ManifestComponentsTest` parses **`src/main/AndroidManifest.xml`** (the source manifest, not the merged one, M9). FGS assertion: `foregroundServicesArePrivateConnectedDeviceServices` iterates a hard-coded list. The forbidden list includes `ACCESS_COARSE_LOCATION`, `SCHEDULE_EXACT_ALARM`. Only `.MainActivity` may be exported. | `test/.../security/ManifestComponentsTest.kt:22`, `:50-58`, `:72-78`, `:103-106` |
| F49 | SDK levels: compileSdk 37, targetSdk 37, minSdk 26. `unitTests.isReturnDefaultValues = false`, so Android constants work in JVM tests only when they are compile-time inlined (precedent: `BleStatusMappingTest`). androidTest deps: `androidx.test.ext:junit`, `androidx.test:runner`, compose-ui-test. No `androidx.test:rules`. | `app/build.gradle.kts:32-39`, `:78`, `:137-147` |
| F50 | Debug-only code precedent: `src/debug/.../DebugSosTriggerButton.kt` with a no-op twin in `src/release/`. There is no `src/debug/AndroidManifest.xml` yet. applicationId is `com.connect.mobile` (no debug suffix). | `app/src/debug`, `app/src/release`; `app/build.gradle.kts:37` |
| F51 | `MainActivity` has no route or extra that opens the relay screen directly. The mode is chosen on every launch (OSP-108). A notification tap therefore lands on mode selection (or Victim home), not on `RelayRoute` (M10). | `MainActivity.kt:55-80`; `AppContainer.kt:286-287` |
| F52 | SOS countdown is 30–60 s (`ctx.countdownMs`). This matters for the K4 stop budget (§3.6). | `sos/standby/SosReducer.kt:33-34` |
| F53 | `ReadinessPermissions.BLUETOOTH_RUNTIME = [ADVERTISE, SCAN, CONNECT]`, `SDK_S = 31`. `ui/victim/relay/RelayPermissions.required(sdk)` = BT runtime (31+) or FINE_LOCATION (≤30), + POST_NOTIFICATIONS (33+). | `readiness/ReadinessPermissions.kt:15`, `:24`; `ui/victim/relay/RelayPermissions.kt:14-21` |
| F54 | `SosCodec.decode(companyId, data)` and `SosCodec.decodePayload(payload)` exist. No relay main file references `SosCodec` in code today; only KDoc comments in `RelayHeaderParser.kt` mention it, so a T-3.6 check must ignore comments. | `protocol/SosCodec.kt:63`, `:82`; `relay/RelayHeaderParser.kt:17-23` |

### 2.5 Jira ↔ code mismatches (important)
| ID | Jira text | Code reality | Resolution in this design |
|---|---|---|---|
| M1 | Item 2 "for each RelayTx"; the brief mentions `scheduler.offer/next` | No `next`. It is `due(nowMs)` (pull, null while a tx is in flight), `onTransmitted(tx, nowMs)`, `nextWakeAtMs()` (F9) | The engine drives the scheduler with `clock()` and sleeps until `nextWakeAtMs()` or a wake signal (§4.4) |
| M2 | Item 1 frame path ends at "Forward → rewrite → scheduler.offer" | `offer` can return `Dropped(STALE\|QUEUE_FULL)` or `Replaced(oldSeq)` (F10) | `Dropped(why)` for STALE and QUEUE_FULL; `Forwarded` + `Replaced(sid, seg, oldSeq, newSeq)` for Replaced (§3.2) |
| M3 | Item 2 "txPower … verify constant" | It is `BleSosBroadcaster.TX_POWER_HIGH_DBM = 1`, a TX **level** (= `TX_POWER_HIGH`), not dBm; the field is `AdvParams.txPowerLevel` (F25) | `RelayEngine.TX_POWER_LEVEL = 1` plus a test that asserts it equals `BleSosBroadcaster.TX_POWER_HIGH_DBM`, so `relay/` does not import `BleSosBroadcaster` (§3.1) |
| M4 | T-3.5 "fake scanner records the scan request → filter …, scan mode = config.scanMode" | `BleScannerPort.start` has no filter or mode parameter; the filter and `BALANCED` are fixed inside `AndroidBleScanner` (F33, F34) | The engine cannot observe them. T-3.5 is split (§7, Q6) |
| M5 | Item 1 constructor has no throttle; item 4 "Must use the app-wide ScanStartThrottle" | The throttle is not in the scanner. The caller applies it (F35) | The engine gets `scanThrottle: ScanStartThrottle` (+ `ScanRestartPolicy`) (§3.1, Q14) |
| M6 | Item 1 "relay/RelayEngine.kt (pure)" using `BleScannerPort` and `BleAdvertiserPort` | `RelayPurityTest` forbids those imports in `relay/` (F17) | Allowlist 8 exact class names in Kerem's `RelayPurityTest` (approved, §5.4) |
| M7 | [J107] item 3 "Throttle must be thread-safe" | Done in S6-8 (F36) | Nothing to do |
| M9 | T-3.12 "merged manifest" | `ManifestComponentsTest` reads the source manifest (F48) | Assert on the source manifest (same thing for `src/main`). A debug-only manifest (Q5) is outside that test by construction |
| M10 | Item 5 "tap opens MainActivity (victim relay screen)" | There is no deep link to the relay screen. The mode is chosen per launch (F51) | Open `MainActivity` only (like 9101/9301). A relay-screen deep link is a follow-up (Q11) |
| M11 | Item 1 `log: RelayLog = RelayLog.NONE` | `RelayLog` does not exist. [J103] item 4 says S6-4 creates `relay/RelayLog.kt` (interface + NONE) with the [V6] §6.4 schema | No `RelayLog` in S6-3; the event stream is the single output and carries every §6.4 field (Q4, §3.2) |
| M12 | Event list `AdvertiserFailed(BleFailure)` and `ScannerFailed(code)`; "fatal = true" only in prose | [J103] needs fatal for both advertiser and scanner (`SCANNER_ERROR`) | `AdvertiserFailed(failure, fatal)`, `ScannerFailed(code, fatal)` (§3.2, Q8) |
| M13 | T-3.2 "same instance emitted 100 times as hop 0, then as hop 1 and hop 2 → … 1 Forwarded and 102 Duplicate" | 100 + 1 + 1 = 102 frames give 1 Forwarded + **101** Duplicate | Q10 (b): 1 + 100 hop-0 frames, then hop 1 and hop 2 |
| M14 | T-3.1 "FakeScanner, FakeBleAdvertiser from BroadcastTestDoubles … each stop after exactly 2000 ms" | No reusable FakeScanner (F40); `FakeBleAdvertiser` has no timestamps and no automatic `onStarted` (F32) | New `FakeRelayScanner`; small extension of `FakeBleAdvertiser` (own file) (§7.1) |
| M15 | Item 5 "Runs RelayEngine.run() in a service scope; stops engine in onDestroy" | [J103] needs "engine.stop() runs synchronously first … stopService alone is not enough because onDestroy is asynchronous" | `RelayRunner` holds the job (launched in the service scope) and offers `suspend stop()` (§3.6, Q3) |
| M16 | T-3.3 emits "hop 3 / ttl 2" then "hop 2 / ttl 0" | Dedup runs **before** decide (item 1, F8). If both frames have the same key, the second one is `Duplicate`, not `TTL_EXHAUSTED` | The test uses distinct (sessionId, seq) per frame (§7.2) |
| M17 | [V6] T-3.3 also holds "bad magic; session 0 → Dropped(PARSE)×2" and [V6] T-3.4 is "two sessions at t=0 → 6 starts, never overlapping, FIFO" | Jira T-3.4 is the PARSE case | Jira numbering kept; the [V6] T-3.4 case is the extra test E8 (§7.2) |
| M18 | [V6] S6-9: "relay engine (S6-3) calls relayAccepts(header.hop) after parse, before dedup; rejected → Dropped … why=exp_filter (… in DropReason)" | `DropReason` (Kerem) has no `EXP_FILTER`; `ExperimentHooks` does not exist (S6-9 creates it) | The engine takes `relayAccepts: (hop: Int) -> Boolean = { true }`; a rejection is `Dropped(why = null, local = HOP_FILTER, …)` (§3.2). S6-9 adds `EXP_FILTER` and may replace it |
| M19 | AC-S6-3.4 ([V6] and Jira): no engine code path reads manufacturerData indices **≥ 10** or decodes the body | — | The engine never indexes the bytes. Only the parser (0..9) and `rewrite` (index 9) touch them (§4.3); T-3.6 guards the decode side |

---

## 3. Contracts

### 3.1 `relay/RelayEngine.kt`
```kotlin
package com.connect.mobile.relay

class RelayEngine(
    private val config: RelayConfig,
    private val scanner: BleScannerPort,              // com.connect.mobile.ble.scan (S6-8)
    private val advertiser: BleAdvertiserPort,
    private val dedup: RelayDedupCache,
    private val scheduler: RelayScheduler,
    private val clock: () -> Long,                    // elapsedRealtime base; MUST be the throttle's clock base
    private val scanThrottle: ScanStartThrottle,      // NEW vs Jira (M5): AppContainer.bleScanThrottle
    private val scanRestart: ScanRestartPolicy = ScanRestartPolicy(),   // NEW: 20-min restart + backoff (F37)
    private val nextGeneration: () -> Int = localGenerationCounter(),   // NEW: process-wide in production (§4.5)
    private val relayAccepts: (hop: Int) -> Boolean = { true },         // NEW: S6-9 seam (M18), default accept-all
    private val listener: (RelayEngineEvent) -> Unit,
) {
    /** Tek kullanımlık: ikinci çağrı IllegalStateException. İptal edilebilir; finally'de tarayıcı ve yayın durur. */
    suspend fun run()

    /** Canlı (onStarted SUCCESS gelmiş, onStopped gelmemiş) setler bitene ya da [timeoutMs] dolana kadar bekler. */
    suspend fun awaitAdvertiserIdle(timeoutMs: Long): Boolean

    /** Tarayıcıdan gelen (kanala yazılan) çerçeve sayısı; T-3.11. */
    val receivedFrames: Long
    /** İşlenen çerçeve sayısı (= rx düzeyindeki Forwarded + Duplicate + Dropped olayları); T-3.11. */
    val processedFrames: Long

    companion object {
        const val FRAME_CHANNEL_CAPACITY = 256        // = RescuerScanController (F39)
        const val FATAL_FAILURE_THRESHOLD = 3         // [J102] item 2
        const val TX_POWER_LEVEL = 1                  // = BleSosBroadcaster.TX_POWER_HIGH_DBM (test-asserted, M3)
        const val SCAN_START_FAILED_CODE = -1         // scanner.start() returned false (no Android code)
    }
}
```
- `RelayLog` is **not** a parameter (Q4 (a), approved).
- `listener` is called from the engine's coroutines, never while a lock is held. It must be fast and non-blocking.
  The engine catches any non-cancellation exception from it (§4.7).
- Engine instances are **single-use**. This follows from F13: after a mid-window cancel the scheduler's slot stays
  full. `RelayRunner` makes a fresh engine (fresh dedup + scheduler) per start (§3.6).
- `relayAccepts` is the only S6-9 seam. S6-9 passes `ExperimentHooksProvider.hooks::relayAccepts` in its own
  wiring. S6-3 creates no `experiment/` code.

### 3.2 `relay/RelayEngineEvent.kt`
The events are the single output of the engine. S6-4 writes `relay_log.jsonl` ([V6] §6.4) and the
`RelayState.Active` counters from them, so every §6.4 field is carried. **No event carries payload bytes 8–17**
(NFR-SEC-07): only header fields, rssi, reasons and counters.
```kotlin
sealed interface RelayEngineEvent {
    // --- rx level: exactly one of these three per processed frame ---
    /** rx act=fwd: ilk kez görülen örnek kuyruğa alındı (Accepted ya da Replaced). hop/ttl = GELEN değerler. */
    data class Forwarded(val key: RelayKey, val hop: Int, val ttl: Int, val rssi: Int) : RelayEngineEvent
    /** dedup.firstSeen false. hop = bu kopyanınki (S6-4 dup satırı: anahtar başına n + sıralı farklı hop'lar). */
    data class Duplicate(val key: RelayKey, val hop: Int, val ttl: Int, val rssi: Int) : RelayEngineEvent
    /**
     * rx act=drop. why: PARSE (key/hop/ttl null, reject dolu), TTL_EXHAUSTED/HOP_LIMIT (decide), STALE/QUEUE_FULL
     * (offer). why == null ⇔ local dolu: HOP_FILTER (relayAccepts reddetti, S6-9 exp_filter; DropReason'da henüz
     * EXP_FILTER yok) ya da INTERNAL_ERROR (çerçeve işlenirken beklenmeyen istisna, review R6).
     */
    data class Dropped(
        val why: DropReason?, val key: RelayKey?, val hop: Int?, val ttl: Int?, val rssi: Int,
        val reject: RejectReason? = null, val local: LocalDropReason? = null,
    ) : RelayEngineEvent

    // --- cycle level ---
    /** replaced: bekleyen (başlamamış) döngünün seq'i daha yenisiyle değişti (K7). Forwarded'dan hemen sonra gelir. */
    data class Replaced(val sessionId: Long, val segIdx: Int, val oldSeq: Int, val newSeq: Int) : RelayEngineEvent
    /** cycle: döngünün 1. yayını zamanlayıcıdan alındı. hop/ttl = GİDEN değerler. */
    data class CycleStarted(val key: RelayKey, val hop: Int, val ttl: Int) : RelayEngineEvent
    /** tx: bir yayın penceresi bitti (başarısız deneme dahil). attempt 1..retransmissions; onAir = onStarted(SUCCESS) görüldü. */
    data class Transmitted(val key: RelayKey, val attempt: Int, val generation: Int, val onAir: Boolean) : RelayEngineEvent

    // --- failures ---
    /** start → BleFailure; onStarted hata → BleFailure.Status; pencere içinde onStarted yok → BleFailure.Watchdog (Q7). */
    data class AdvertiserFailed(val failure: BleFailure, val fatal: Boolean, val key: RelayKey, val attempt: Int) : RelayEngineEvent
    /** onScanFailed(code) ya da start() false (code = SCAN_START_FAILED_CODE). */
    data class ScannerFailed(val code: Int, val fatal: Boolean) : RelayEngineEvent
}
```
Mapping to [V6] §6.4 (done by S6-4):

| §6.4 `ev` | Event | Notes |
|---|---|---|
| `rx` act=fwd | `Forwarded` | sid = `key.sessionId`, seq, seg = `key.segIdx`, hop, ttl, rssi (received values) |
| `rx` act=drop | `Dropped` | why: `TTL_EXHAUSTED`→ttl, `HOP_LIMIT`→hop_limit, `STALE`→stale, `QUEUE_FULL`→queue_full, `PARSE`→`parse:<reject>`, `local = HOP_FILTER`→exp_filter (debug only), `local = INTERNAL_ERROR`→internal_error (new value for S6-4; never expected). `rate` is never produced (F7). S6-4 aggregates parse rejects per 60 s |
| `dup` | `Duplicate` | S6-4 aggregates per key: n + sorted distinct `hop` values |
| `cycle` | `CycleStarted` | outgoing hop/ttl. Emitted when the first transmission is taken from the scheduler (the scheduler's definition of a cycle start, `RelayScheduler.kt` KDoc), so a `replaced` always comes before the `cycle` of the new seq |
| `tx` | `Transmitted` | n = attempt, air = onAir |
| `replaced` | `Replaced` | old/new seq |
| `suspend` why=adv_error / scan_error | `AdvertiserFailed` / `ScannerFailed` with fatal = true | S6-4 policy |

- `AdvertiserFailed.failure` is non-null. `BleFailure.Status(status)` and `BleFailure.Watchdog` already exist (F24).
- `RelayKey` holds only header fields. `RejectReason` comes from `protocol` (purity-allowed).
- The rx-level invariant gives S6-4 the counters for `RelayState.Active(forwardedCycles, duplicates, dropped)` (F16).
- `Advertised` (draft) is folded into `Transmitted.onAir`.

### 3.3 `relay/RelayServiceLauncher.kt` (interface)
```kotlin
interface RelayServiceLauncher {
    /** Servisi başlatır. İzin yoksa ya da sistem FGS başlatmayı reddederse false (çökme yok). */
    fun start(): Boolean
    /** Motoru EŞZAMANLI durdurur (tarayıcı + yayın stop çağrıları yapılmış, onStopped en çok 2 sn beklenmiş), sonra servisi. */
    suspend fun stop()
}
```
`stop()` is `suspend` (Q3). S6-4 can then satisfy K4 with one call: `launcher.stop()` returns only after the
scanner and advertiser are stopped. The victim broadcast may start after that.

### 3.4 `relay/system/RelayService.kt` intent actions
- `RelayService.ACTION_START = "com.connect.mobile.relay.action.START"`
- `RelayService.ACTION_STOP = "com.connect.mobile.relay.action.STOP"`
- Both are delivered only by explicit intents (the service is `exported=false`).

### 3.5 RelayLog (Q4 (a), approved)
- S6-3 defines no `RelayLog`. The engine's single output is `RelayEngineEvent`. S6-4 creates `relay/RelayLog.kt` +
  `JsonlRelayLog` ([J103] item 4) and feeds it from `RelayRunner.events` (§3.2 mapping table).
- Before S6-4, `RelayService` logs each event as one header-only debug line through `AppLogger`. This is the
  "logcat before" evidence in T-3.14. Example: `relay fwd sid=… seq=… hop=0 ttl=5 rssi=-60`. It never contains bytes.

### 3.6 Ownership and the awaitable stop: `relay/RelayRunner.kt` (pure)
```kotlin
class RelayRunner(
    private val engineFactory: (listener: (RelayEngineEvent) -> Unit, nextGeneration: () -> Int) -> RelayEngine,
    private val stopConfirmMs: Long = STOP_CONFIRM_MS,           // 2_000 = BleSosBroadcaster.STOP_CONFIRM_MS (F29)
) {
    val running: StateFlow<Boolean>                              // S6-4: Starting → Active when true
    val events: SharedFlow<RelayEngineEvent>                     // extraBufferCapacity 256, DROP_OLDEST
    fun want()                                                   // launcher.start, before startForegroundService
    fun isWanted(): Boolean
    fun attach(serviceScope: CoroutineScope): Boolean            // service, after startForeground; false if !wanted
    suspend fun stop()                                           // wanted=false; cancelAndJoin; awaitAdvertiserIdle
    fun detach()                                                 // service onDestroy / ACTION_STOP: wanted=false; cancel, no join
    // stop() also works after detach(): the last job/engine is kept, so stop() still joins it and waits.
    companion object { const val STOP_CONFIRM_MS = 2_000L }
}
```
- **Why.** [J102] item 5 says the service runs `run()` in a service scope and stops it in `onDestroy`. [J103] says
  that is not enough for K4, because `onDestroy` is asynchronous (M15). The runner keeps the Jira shape: the job is
  launched **in the service scope**, the same way `RescuerScanController.onServiceStarted(serviceScope)` does
  (`RescuerScanController.kt:125-183`). It also keeps the `Job` reference, so `stop()` can `cancelAndJoin` it.
- **`want` / `attach`.** This is the `desiredActive` pattern (`RescuerScanController.kt:66`, `:94`, `:126`). A
  `stop()` that arrives between `launcher.start()` and `onStartCommand` makes `attach` return false, and the service
  stops itself. After process death a new runner has `wanted = false`, so a sticky restart (null intent) also gets
  `attach == false` and stops. That is the [J102] "until S6-4, it stops itself" behaviour with no special case. S6-4
  adds the controller query there.
- **Generations.** The runner owns `AtomicInteger generations`. It passes `{ generations.incrementAndGet() }` to
  every engine it creates. Generations are then monotonic for the whole process on the single relay
  `AndroidBleAdvertiser` instance (§4.5).
- **Bounded `onStopped` wait.** `stop()` = `cancelAndJoin()` (the `finally` blocks have called `advertiser.stop(gen)`
  and `scanner.stop()`), then `engine.awaitAdvertiserIdle(2_000)`. The second step makes it likely that the relay's
  set is really released before the victim set starts, which avoids `TOO_MANY_ADVERTISERS` on chips with few sets.
  The SOS countdown is 30–60 s (F52), so up to 2 s is invisible to the user. This is Q3 (c), approved.
- **Robustness.** The runner catches any non-cancellation exception escaping `engine.run()` (none is expected), so a
  bug cannot reach the service scope's uncaught-exception handler.

### 3.7 `relay/system` Android types
```kotlin
class AndroidRelayServiceLauncher(context: Context, private val runner: RelayRunner) : RelayServiceLauncher
internal object RelayServiceGate { fun bluetoothGranted(context: Context): Boolean }   // §6.1
class RelayNotifications(context: Context) { fun ensureChannel(); fun foreground(): Notification;
    companion object { const val CHANNEL_ID = "relay_service"; const val NOTIFICATION_ID = 9103 } }
internal fun RelayScanMode.toAndroidScanMode(): Int      // LOW_POWER→0, BALANCED→1, LOW_LATENCY→2 (F41)
internal fun RelayEngineEvent.logLine(): String          // header-only logcat line until S6-4 (§3.5)
```

---

## 4. Engine algorithm

### 4.1 Concurrency model
```
run() = try { coroutineScope {
    launch { processFrames() }      // child 1: channel → parse/dedup/decide/rewrite/offer
    launch { advertiseLoop() }      // child 2: due → start → window → stop → onTransmitted
    scanLoop()                      // body: throttle → scanner.start → wait error/restart → scanner.stop
} } finally { scanner.stop(); frames.close() }
```
- **Threads.** Scanner callbacks arrive on the main/binder thread (F34; the platform default, UNVERIFIED for every
  OEM, but irrelevant to correctness). They only do `received++` (AtomicLong) and `frames.trySend(Frame(companyId, data))`. Advertiser callbacks arrive on the advertiser's `HandlerThread` (F26). They only complete a
  `CompletableDeferred` or update an atomic (§4.5).
- **Frames during a tx window.** Children 1 and 2 are separate coroutines. Child 2 suspends in
  `withTimeoutOrNull`/`delay` for the whole 2 s window, and child 1 keeps draining the channel meanwhile. The
  256-slot channel therefore never fills because of a window. Test E3 (§7.2) proves it.
- **Shared state.** `dedup` and `scheduler` are not thread-safe (F8, F12). Both children touch the scheduler, and in
  production they may run on different threads. Every dedup/scheduler call is made inside
  `synchronized(lock) { … }`. The sections are short and never suspend. Listener calls happen **after** the lock is
  released. In `runTest` (one thread) the lock is uncontended. The service scope additionally uses
  `Dispatchers.Default.limitedParallelism(1)` (§6.1), so in practice the engine is single-threaded in production
  too. The lock is kept so the engine does not depend on its caller's dispatcher.
- **Wake signal.** `wake = Channel<Unit>(Channel.CONFLATED)`. Child 1 sends after `OfferResult.Accepted`, because a
  new cycle can be due earlier than the current wake time. `Replaced` keeps the old time (F11), so it needs no
  signal (a signal would be harmless).

### 4.2 Time
- One clock: `clock: () -> Long`. Production: `monotonicClock::elapsedRealtimeMillis`, the same base as the
  rescuer's throttle calls (F38). This is mandatory. `ScanStartThrottle` wipes its history when time goes backwards
  (F36), so two clock bases sharing one throttle would erase each other's entries.
- Waiting uses `delay` / `withTimeoutOrNull`. In tests both are virtual, and the clock is
  `{ testScheduler.currentTime }`, so they agree exactly. `ManualClock` must not be used here (F18).
- T-3.1 worked through with defaults and FixedRandom(100). The frame arrives at t = 0; offer gives startAt = 100.
  - tx1: start 100, stop 2 100. tx2: start 2 200, stop 4 200. tx3: start 4 300, stop 6 300.
  - "advance 20 s" → exactly 3 starts, and every stop is 2 000 ms after its start.

### 4.3 Frame path (child 1)
```kotlin
for (frame in frames) {
    val handled = try { synchronized(lock) { handle(frame) } } catch (e: RuntimeException) { null }
    processed.incrementAndGet()
    handled?.events?.forEach(::emit)                 // rx event, then Replaced if any
    if (handled?.accepted == true) wake.trySend(Unit)
}

private fun handle(f: Frame): Handled {                    // under lock
    val parsed = RelayHeaderParser.parse(f.companyId, f.data)
    if (parsed is RelayParseResult.Rejected) return Handled(Dropped(PARSE, null, null, null, f.rssi, parsed.reason))
    val h = (parsed as RelayParseResult.Ok).header
    if (!relayAccepts(h.hop)) return Handled(Dropped(null, h.key, h.hop, h.ttl, f.rssi, local = HOP_FILTER))  // S6-9 seam
    val now = clock()
    if (!dedup.firstSeen(h.key, now)) return Handled(Duplicate(h.key, h.hop, h.ttl, f.rssi))
    return when (val d = RelayRules.decide(h, config)) {
        is RelayDecision.Drop -> Handled(Dropped(d.why, h.key, h.hop, h.ttl, f.rssi))
        is RelayDecision.Forward -> {
            val bytes = RelayRules.rewrite(f.data!!, d.ttl, d.hop)        // Ok ⇒ data is 20 bytes (F1, F6)
            when (val r = scheduler.offer(RelayItem(h.key, d.ttl, d.hop, bytes), now)) {
                OfferResult.Accepted -> Handled(Forwarded(h.key, h.hop, h.ttl, f.rssi), accepted = true)
                is OfferResult.Replaced -> Handled(Forwarded(…), Replaced(h.sessionId, h.segIdx, r.oldSeq, h.seq))
                is OfferResult.Dropped -> Handled(Dropped(r.why, h.key, h.hop, h.ttl, f.rssi))
            }
        }
    }
}
```
- The order is exactly [J102] item 1 plus the [V6] S6-9 seam: parse → relayAccepts → dedup → decide → rewrite →
  offer. A hop-filtered frame is **not** recorded in dedup, so the same instance at an accepted hop still forwards.
- As a known consequence (already in the scheduler KDoc), a key that was first seen and dropped by a rule, or
  dropped with QUEUE_FULL, is not retried until `dedupExpiryMs` (`RelayScheduler.kt:73-75`).
- The engine never indexes `manufacturerData` itself. Only the parser (indices 0..9) and `rewrite` (index 9) touch
  it (AC-S6-3.4, M19). The outgoing hop/ttl for `CycleStarted` come from a small engine map filled at offer time,
  not from the bytes (§4.5).

### 4.4 Advertising loop (child 2)
```kotlin
while (true) {
    val tx = synchronized(lock) { scheduler.due(clock()) }
    if (tx != null) { transmit(tx); continue }
    val wakeAt = synchronized(lock) { scheduler.nextWakeAtMs() }
    if (wakeAt == null) wake.receive()
    else { val wait = wakeAt - clock(); if (wait > 0) withTimeoutOrNull(wait) { wake.receive() } }
}
```
- At the top of the loop nothing is in flight (only child 2 calls `due`/`onTransmitted`). So if `nextWakeAtMs() ≤
  now`, `due` would have returned it. A cycle offered between the two calls costs at most one extra iteration. There
  is no busy loop: `wait ≤ 0` only when a cycle is really due.

### 4.5 `transmit(tx)`, generations and failures
```kotlin
private suspend fun transmit(tx: RelayTx) {
    if (tx.attempt == 1) outgoing.remove(tx.key)?.let { emit(CycleStarted(tx.key, it.hop, it.ttl)) }
    val gen = nextGeneration()
    val pending = Pending(gen, CompletableDeferred<BleStatus>())
    inFlight.set(pending)                                   // BEFORE start: onStarted may come synchronously
    val t0 = clock()
    var failure: BleFailure? = null
    var onAir = false
    try {
        failure = advertiser.start(gen, AdvParams(config.advPhase, TX_POWER_LEVEL), tx.data, callbacks)
        if (failure == null) {
            val status = withTimeoutOrNull(config.txWindowMs) { pending.started.await() }
            failure = when (status) { null -> BleFailure.Watchdog; BleStatus.SUCCESS -> null; else -> BleFailure.Status(status) }
            if (failure == null) {
                onAir = true
                consecutiveAdvFailures = 0
                val rest = config.txWindowMs - (clock() - t0)
                if (rest > 0) delay(rest)                    // stop exactly txWindowMs after start (T-3.1)
            }
        }
    } finally {
        inFlight.set(null)
        advertiser.stop(gen)                                 // ALWAYS, also on cancellation (AC-S6-3.6, T-3.10)
    }
    if (failure != null) {
        consecutiveAdvFailures++
        emit(AdvertiserFailed(failure, fatal = consecutiveAdvFailures >= FATAL_FAILURE_THRESHOLD, tx.key, tx.attempt))
    }
    synchronized(lock) { scheduler.onTransmitted(tx, clock()) }   // the attempt counts even on failure ([J102] item 2)
    emit(Transmitted(tx.key, tx.attempt, gen, onAir))
}
```
- **Outgoing values.** `outgoing: HashMap<RelayKey, Outgoing(hop, ttl)>` is written under the lock when `offer`
  returns `Accepted` (key) or `Replaced` (old key removed, new key added) and read once at attempt 1. Its size is
  bounded by the scheduler's pending count (≤ `maxPending`).
- **Callbacks object** (one per engine):
  - `onStarted(g, status, _)`: on SUCCESS add `g` to `liveGens`. If `inFlight.get()?.gen == g`, complete its
    deferred with `status`. Otherwise, if `status == SUCCESS`, call `advertiser.stop(g)`. That is a stray or late
    set (e.g. success after the watchdog); it must never stay on air (copies `BleSosBroadcaster.kt:535-546`).
  - `onStopped(g)`: remove `g` from `liveGens` (`MutableStateFlow<Set<Int>>`, used by `awaitAdvertiserIdle`).
  - The other three callbacks are no-ops.
- **Invariant.** Every `start(gen)` is followed by exactly one `stop(gen)` from `transmit`. A stray-success stop
  may add one more. On a synchronous start failure `stop(gen)` is a harmless no-op (F28).
- **Generation.** A monotonic `Int`, strictly increasing for the whole process (runner-owned `AtomicInteger`,
  §3.6). A per-engine counter restarting at 1 would collide in the advertiser's `GenerationTable` (F27). Example:
  a late `onStarted(SUCCESS)` of an old run's gen 5 makes the old callbacks object call `stop(5)`, and that stops the
  **new** run's gen 5. The constructor default (`localGenerationCounter()`) exists only for tests.
- **Consecutive-failure counter** (advertiser):
  - What counts: `start` returning a `BleFailure`; `onStarted` with a non-SUCCESS status; no `onStarted` within
    `txWindowMs` (Watchdog, Q7).
  - What resets it: an `onStarted(SUCCESS)` for the current generation. Nothing else resets it, including a new
    cycle, a new key or time passing.
  - `fatal = counter >= 3`. Every failure at or above 3 is fatal, and S6-4 handles repeats idempotently.
  - The engine itself **does not stop** on fatal. S6-4 decides ([J103]: Suspended(ADVERTISER_ERROR), one retry
    after 60 s). Before S6-4 the service just logs it.
- **Error case timing.** After an `onStarted` error the set is stopped at once (no point holding a failed window),
  and the attempt still counts.
- **Watchdog (Q7 (a), approved).** No `onStarted` within `txWindowMs` is `BleFailure.Watchdog` and counts.
- **T-3.7 worked through** (start always fails): attempts at 100, 200, 300 → 3 `AdvertiserFailed`, the third with
  `fatal = true`, and 3 `Transmitted(onAir = false)`. The cycle is complete and `run()` is still running.
- **BT off / permission (Q9 (a), approved).** `RadioNotOn`, `PermissionDenied`, `NoAdapter` count like any other
  failure. S6-4 checks Bluetooth/permission before mapping a fatal event to `ADVERTISER_ERROR` (KDoc note).

### 4.6 Scan loop (body of `run()`)
```kotlin
var consecutiveScanFailures = 0
while (true) {
    val now = clock()
    if (!scanThrottle.tryAcquire(now)) { delay(scanThrottle.nextAllowedDelayMs(now)); continue }
    val error = CompletableDeferred<Int>()
    val framesBefore = received.get()
    val started = scanner.start(onFrame = { c, d, _ -> received.incrementAndGet(); frames.trySend(Frame(c, d)) },
                                onError = { code -> error.complete(code) })
    val code: Int? = if (!started) SCAN_START_FAILED_CODE
                     else withTimeoutOrNull(scanRestart.restartIntervalMs) { error.await() }
    scanner.stop()
    if (code == null) { consecutiveScanFailures = 0; continue }                 // healthy period → periodic restart
    if (received.get() > framesBefore) consecutiveScanFailures = 0               // it did deliver frames (Q8)
    consecutiveScanFailures++
    emit(ScannerFailed(code, fatal = consecutiveScanFailures >= FATAL_FAILURE_THRESHOLD))
    delay(scanRestart.nextFailureRetryDelayMs(consecutiveScanFailures, scanThrottle.nextAllowedDelayMs(clock())))
}
```
- This mirrors `RescuerScanController.runScanLoop` (`:207-287`) without the gate/probe part (S6-4 owns
  permission/BT). Every start attempt goes through the shared throttle, including retries.
- T-3.9 worked through: `onError(2)` → `ScannerFailed(2, fatal = false)` → stop → 5 s backoff → restart; the engine
  keeps running.

### 4.7 Cancellation, `finally` order, robustness
- On `job.cancel()`:
  1. Child 2 is resumed with `CancellationException` inside `withTimeoutOrNull`/`delay`, and its `finally` runs
     `advertiser.stop(gen)`.
  2. Child 1 leaves its `for` loop.
  3. The body leaves `withTimeoutOrNull`/`delay`, and the outer `finally` runs `scanner.stop()` and
     `frames.close()`.
  4. `coroutineScope` completes only after both children finished. So when `cancelAndJoin()` returns, both stop
     calls have happened ("within the same call", AC-S6-3.6).
- All stop calls are plain non-suspending functions, so no `NonCancellable` is needed in `finally`.
- `awaitAdvertiserIdle` runs **after** join, from `RelayRunner.stop()`, not inside `finally`.
- Robustness (AC-S6-3.5, "never crashes"):
  - Per-frame exceptions are caught (CancellationException is rethrown).
  - Listener exceptions are caught in `emit`.
  - The ports never throw by contract (F20, F34: `AndroidBleScanner` catches Security/IllegalState).
- `run()` is single-use: `check(started.compareAndSet(false, true))`.

### 4.8 Processed-count reporting (T-3.11)
- `receivedFrames` (incremented in the scanner callback) and `processedFrames` (incremented in child 1) are
  `AtomicLong` getters. The channel-overflow loss is `received − processed − (still buffered)`.
- In `runTest` the fake scanner emits 10 000 frames synchronously, so child 1 does not run during the loop. The
  channel then holds the last 256 frames. Child 1 was already suspended in `receive`, so the first frame is handed
  to it directly and is not in the buffer. After `runCurrent()`: `received == 10_000` and `processed == 257`
  (≤ 10 000, [V6] T-3.11). The test asserts `processed ≤ 10_000` and `processed ≤ 256 + 1` (bounded memory).
- S6-4 may surface these numbers in `relay_log`.

---

## 5. Shared scanner (OSP-107 / S6-8, merged)

### 5.1 What S6-8 delivered and how the relay uses it
- `com.connect.mobile.ble.scan`: `BleScannerPort`, `ScanStartThrottle`, `ScanRestartPolicy`, `BoundedLruCache`;
  `ble.scan.system.AndroidBleScanner(context, logger, scanMode: Int = SCAN_MODE_BALANCED)` (F33–F37).
- `AppContainer.bleScanThrottle` is the one app-wide throttle, already passed to `RescuerScanController` (F38).
- The relay imports only `ble.scan.*` types. The engine gets `AppContainer.bleScanThrottle` (§6.5). **No line in
  Ömer's rescuer or `ble/scan` code is touched.**
- `BleScannerPort.start(onFrame(companyId, manufacturerData, rssi), onError(code)): Boolean` has no filter or mode
  parameter, so T-3.5 stays split (Q6 (a), §7.2).
- **D2 (decided):** the relay builds its **own** `AndroidBleScanner(appContext, log,
  relayConfig.scanMode.toAndroidScanMode())`, a fresh one per engine run (inside the `RelayRunner` engine factory),
  never the rescuer's instance (§6.5, §11 D2).

### 5.4 Teammate-owned files this design touches (each needs explicit per-line approval)
| # | File | Owner (git log/blame) | Exact change |
|---|---|---|---|
| 1 | `app/src/test/java/com/connect/mobile/relay/RelayPurityTest.kt` | Kerem (OSP-100) | (i) Add to `allowedAppClasses` (lines 24-28): `com.connect.mobile.sos.broadcast.AdvParams`, `.BleAdvertiserPort`, `.BleCallbacks`, `.BleFailure`, `.BleStatus`, `com.connect.mobile.ble.scan.BleScannerPort`, `.ScanStartThrottle`, `.ScanRestartPolicy`. Exact names, not package prefixes, so `AndroidBleScanner` and `BleSosBroadcaster` stay forbidden. (ii) T-3.6 [J102]: new test `relayNeverDecodesBody()` + its self-check (§7.2). New functions only; no existing line edited except the set literal |
| 2 | `app/src/test/java/com/connect/mobile/security/ManifestComponentsTest.kt` | Kerem (OSP-84) | Line 73: `listOf(".sos.service.VictimSosService", ".rescuer.scan.RescuerScanService")` → add `".relay.system.RelayService"`. Nothing else (the existing forbidden-permission and "only MainActivity exported" tests already cover T-3.12) |
| 3 | `app/src/main/AndroidManifest.xml` | Kerem (OSP-84, services block) | Insert after line 114 only: a comment line + `<service android:name=".relay.system.RelayService" android:exported="false" android:foregroundServiceType="connectedDevice" />`. No permission line |
| 4 | `app/src/main/java/com/connect/mobile/AppContainer.kt` | Shared: Cansu (relay lines 160-178), Ömer (rescuer/scan 296-326) | New lines only, after line 178 (§6.5). They use the existing `bleScanThrottle`; no existing line changes |
| 5 | (only if Q5 (b)) `ui/victim/relay/RelayScreen.kt` | Cansu (OSP-104) | 1–3 lines calling a debug composable. **Not** in the recommended option |

**Not touched:**
- `rescuer/*` and `ble/scan/*` (Ömer).
- Every existing `relay/*` main file (Kerem/Cansu), `RelayTestDoubles.kt` (Kerem). New relay test doubles go in a
  new file.
- `strings_relay.xml` EN/TR (no new string is needed, F45).
- `ui/*` (Cansu).
- Own files (Eren, OSP-88) that change: `test/.../sos/broadcast/BroadcastTestDoubles.kt` (`FakeBleAdvertiser`
  extension, §7.1) and the KDoc line `AndroidBleAdvertiser.kt:42` ("tek örnek" → "örnek başına kuşak tablosu;
  aktarıcı ayrı örnek kullanır").

---

## 6. Android parts

### 6.1 `relay/system/RelayService.kt`
```kotlin
class RelayService : Service() {
    private var scope: CoroutineScope? = null          // SupervisorJob() + Dispatchers.Default.limitedParallelism(1)
    private var eventLog: Job? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); alive = true; scope = CoroutineScope(...) }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as ConnectApplication).container
        val runner = container.relayRunner
        val notifications = RelayNotifications(this).also { it.ensureChannel() }
        if (intent?.action == ACTION_STOP) { runner.detach(); removeForeground(); stopSelf(); return START_NOT_STICKY }
        if (!RelayServiceGate.bluetoothGranted(this)) {                       // F43 L2 pattern
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) enterForeground(notifications.foreground())
            runner.detach(); stopSelf(); return START_NOT_STICKY
        }
        if (!enterForeground(notifications.foreground())) { runner.detach(); stopSelf(); return START_NOT_STICKY }
        // Sticky restart (intent == null) or a start that was cancelled before it arrived: attach == false.
        // S6-4 (OSP-103) will ask the controller here whether to run.
        if (!runner.attach(scope!!)) { stopSelf(); return START_NOT_STICKY }
        if (eventLog == null) eventLog = scope!!.launch { runner.events.collect { container.log.debug(it.logLine()) } }
        return START_STICKY
    }
    override fun onDestroy() { runner?.detach(); scope?.cancel(); scope = null; eventLog = null; removeForeground(); alive = false; super.onDestroy() }
    companion object {
        const val ACTION_START = "com.connect.mobile.relay.action.START"
        const val ACTION_STOP = "com.connect.mobile.relay.action.STOP"
        @Volatile @VisibleForTesting var alive = false; private set           // T-3.13 "service destroyed"
    }
}
```
- **FGS type** `connectedDevice`: `ServiceCompat.startForeground(this, 9103, n, FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)`
  on API 29+, 0 below (copy of `RescuerScanService.kt:131-156`). Catch `IllegalStateException` (API 31+
  `ForegroundServiceStartNotAllowedException`) and `SecurityException` and return false.
- **startForeground timing.** It is called in the first `onStartCommand`, before any suspend work, well inside the
  system's foreground deadline after `startForegroundService`. The 5 s figure for API 26-30 and the 10 s figure for
  31+ are platform knowledge, UNVERIFIED for API 37; they are irrelevant here because the call is synchronous.
- **Missing BT permission.** `RelayServiceGate.bluetoothGranted` checks `ReadinessPermissions.BLUETOOTH_RUNTIME`
  on 31+ and `ACCESS_FINE_LOCATION` on ≤ 30 (the same set as `RelayPermissions.required` without
  POST_NOTIFICATIONS, F53). It uses `readiness` constants and does not import `ui`.
  - On 34+, `startForeground(connectedDevice)` without a BT runtime permission throws `SecurityException`. The
    service therefore stops without it (F43; behaviour verified on device for OSP-87/89).
  - `AndroidRelayServiceLauncher.start()` runs the same check **before** `startForegroundService`, so this path is
    normally not reached.
- **POST_NOTIFICATIONS missing (33+).** The service still runs. The notification is not shown in the shade (platform
  rule, UNVERIFIED on API 37). S6-5 already shows "notification permission needed" (`relay_status_notification_permission`).
- **START_STICKY** on the running path ([J102] item 5). START_NOT_STICKY on every self-stop path (like
  `RescuerScanService`).
- **ACTION_STOP** must be delivered with plain `startService` (the service is running, so the app counts as having
  an FGS). Never use `startForegroundService` for it, because that would demand a `startForeground`. The launcher's
  `stop()` uses `stopService` instead (§6.2). `ACTION_STOP` exists for T-3.13 and future notification actions.
- **Notification removed on stop** (AC-S6-3.6): `ServiceCompat.stopForeground(this, STOP_FOREGROUND_REMOVE)` on
  `ACTION_STOP` and in `onDestroy`. The system also removes it when the service dies.
- **Dispatcher.** `Dispatchers.Default.limitedParallelism(1)`, not `Main.immediate` as the rescuer uses: the engine
  is CPU work and must not run on the UI thread.

### 6.2 `AndroidRelayServiceLauncher`
```kotlin
override fun start(): Boolean {
    if (!RelayServiceGate.bluetoothGranted(appContext)) return false
    runner.want()
    return try { ContextCompat.startForegroundService(appContext, intent(ACTION_START)); true }
    catch (_: IllegalStateException) { runner.detach(); false }      // API 31+ background FGS start denied
    catch (_: SecurityException) { runner.detach(); false }
}
override suspend fun stop() {
    runner.stop()                                                     // K4: awaited engine stop
    try { appContext.stopService(Intent(appContext, RelayService::class.java)) } catch (_: RuntimeException) {}
}
```
- **Background start** (S6-4 resumes after SOS ends or battery ≥ 20 % while the app is in the background).
  - On Android 12+ a background `startForegroundService` may be refused. The launcher returns false and S6-4 stays
    Suspended.
  - Whether the running `VictimSosService` FGS gives the process an exemption is **UNVERIFIED**. It is checked in
    T-3.14 step 6 (§7.4) and is a risk for S6-4 (§9 R3).

### 6.3 Advertiser reuse: a second `AndroidBleAdvertiser` instance
- There is no new advertiser class ([J102] item 3). `AndroidBleAdvertiser` is not coupled to the victim
  notification or wake lock (F26). But **one shared instance is not safe**: both users number generations from 1,
  and the generation table is per instance (F27). The relay therefore uses its own instance.
- The victim behaviour is unchanged (`StandbyModule.kt:62` untouched).
- Cost: a second lazy `HandlerThread` with the same name "connect-ble-callbacks". It is created on the first relay
  start and lives for the process.

### 6.4 Scan mode mapping
- `relay/system/RelayScanModes.kt`: `RelayScanMode.toAndroidScanMode()` maps to `ScanSettings.SCAN_MODE_LOW_POWER /
  BALANCED / LOW_LATENCY` (0/1/2, F41). It has a JVM test (inlined constants, as in `BleStatusMappingTest`).
- It is passed as `AndroidBleScanner(scanMode = …)` (S6-8 parameter, F34) to the relay's own scanner (D2).

### 6.5 AppContainer wiring (new lines after line 178, plus new import lines)
```kotlin
// OSP-102 (S6-3): … (Turkish comment in code)
private val relayConfig = RelayConfig.DEFAULT
private val relayAdvertiser: AndroidBleAdvertiser by lazy { AndroidBleAdvertiser(appContext, log) }  // §6.3
val relayRunner: RelayRunner by lazy {
    RelayRunner(engineFactory = { listener, nextGeneration ->
        RelayEngine(
            config = relayConfig,
            scanner = AndroidBleScanner(appContext, log, relayConfig.scanMode.toAndroidScanMode()),  // D2: own, per run
            advertiser = relayAdvertiser,
            dedup = RelayDedupCache(relayConfig.dedupCapacity, relayConfig.dedupExpiryMs),
            scheduler = RelayScheduler(relayConfig, Random.Default),
            clock = monotonicClock::elapsedRealtimeMillis,   // same base as the rescuer's throttle calls (§4.2)
            scanThrottle = bleScanThrottle,                  // the one app-wide instance (F38, AC-S6-8.4)
            nextGeneration = nextGeneration,
            listener = listener,
        )
    })
}
val relayServiceLauncher: RelayServiceLauncher by lazy { AndroidRelayServiceLauncher(appContext, relayRunner) }
```
- The advertiser is one relay instance for the process (generations are process-wide, §3.6). The scanner is new
  per run: it holds no state worth keeping, and a fresh instance cannot carry a stale callback from an old run.
- `bleScanThrottle` is declared later in the class (line 305). `relayRunner` is `lazy`, so it is read only after
  construction; no existing line moves.
- `relayController` stays `FakeRelayController` (S6-4 replaces it and injects `relayServiceLauncher` +
  `relayRunner`).
- Nothing starts the relay in production in S6-3. The only trigger is the debug one (Q5).

### 6.6 Manifest and strings
- The manifest gets the service entry only (§5.4 row 3). No new permission. COARSE location and
  SCHEDULE_EXACT_ALARM stay absent (already asserted).
- Strings: the channel name is `relay_channel_name`; the title and text are `relay_notification_title` and
  `relay_notification_text` (F45). No new string. The channel gets no description (optional, and it would touch the
  Kerem/Cansu string files).
- Small icon `R.drawable.ic_relay` (F46). Content intent: `MainActivity` with `FLAG_ACTIVITY_NEW_TASK |
  SINGLE_TOP`, request code 9103, `FLAG_IMMUTABLE` (F44; Q11).

---

## 7. Test plan

### 7.1 Fakes and helpers
| Fake | File | Status |
|---|---|---|
| `FakeBleAdvertiser` | `test/.../sos/broadcast/BroadcastTestDoubles.kt` (own, OSP-88) | **Extend, defaults unchanged:** `var now: () -> Long = { 0L }`; `val startTimes`, `val stopTimes: MutableList<Pair<Int, Long>>`; `var autoStartStatus: BleStatus? = null` and `val autoStartStatuses = ArrayDeque<BleStatus>()`. When `start` returns null and an auto status exists, it calls `completeStart(gen, status)` synchronously. Existing OSP-88 tests are unaffected |
| `FakeRelayScanner : BleScannerPort` (`ble.scan`) | new `test/.../relay/RelayEngineTestDoubles.kt` | `starts`, `stops` counters; `startResults: ArrayDeque<Boolean>` (default true); `emit(data, companyId = 0xFFFF, rssi = -60)`; `fail(code)` calls the stored `onError` |
| Shared throttle | real `ScanStartThrottle()` | "counted 1" = `remainingStarts(clock()) == 4` (no fake needed: final class, already pure) |
| Clock | `{ testScheduler.currentTime }` | Not `ManualClock` (F18) |
| Random | `FixedRandom(100)` from `RelayTestDoubles.kt` | Reused |
| Packets | `distinctivePacket(ttl, hop, sessionId, seq).bytes()` from `RelayTestDoubles.kt` | Reused |
| Engine builder | `engine(config = RelayConfig.DEFAULT, …)` helper in `RelayEngineTestDoubles.kt` | New; collects events into a list |

### 7.2 JVM tests (`runTest` + `StandardTestDispatcher`)
| Test | Class / file | What exactly |
|---|---|---|
| T-3.1 | `relay/RelayEngineTest` | defaults, FixedRandom(100), auto SUCCESS. Emit `distinctivePacket(ttl 5, hop 0)`; `advanceTimeBy(20_000)`. Expect 3 starts. Each `data` equals the input except `[9] == 0x41`. Each start has a stop for the same gen with `stopTime − startTime == 2_000`. Gens strictly increasing. `params == AdvParams(LOW_LATENCY, 1)` |
| T-3.2 | `RelayEngineTest` | Same key: hop 0 × (1 + 100), then hop 1, then hop 2 (Q10 (b)) → exactly 3 starts, 1 `Forwarded`, 102 `Duplicate`; the duplicate hops seen are {0, 1, 2} |
| T-3.3 | `RelayEngineTest` | `RelayConfig(hopLimit = 3)`. Frame A (sid 1): hop 3/ttl 2 → `Dropped(HOP_LIMIT)`. Frame B (**sid 2**, M16): hop 2/ttl 0 → `Dropped(TTL_EXHAUSTED)`. 0 starts after 20 s |
| T-3.4 | `RelayEngineTest` | Bad magic → `Dropped(PARSE, reject = MAGIC)`; session 0 → `Dropped(PARSE, reject = SESSION_ZERO)`; 0 starts (Jira numbering, M17) |
| T-3.5 (split, Q6 (a)) | `RelayEngineTest` (102.1) + `relay/system/RelayScanModesTest` + `relay/RelayScanFilterContractTest` (102.3) | (i) Engine start → `scanner.starts == 1` and `throttle.remainingStarts == 4`. (ii) Throttle pre-filled with 5 starts → no `scanner.start` until 30 000 ms, then 1. (iii) Mapping 0/1/2 for the three modes. (iv) Static source check: `ble/scan/system/AndroidBleScanner.kt` contains `setManufacturerData(SosProtocol.COMPANY_ID, SosProtocol.magic(), SosProtocol.magicMask())` and `startScan(listOf(filter)`. Reads Ömer's file, does not change it |
| T-3.6 | `RelayPurityTest` (Kerem's file, approval) | `relayNeverDecodesBody()`: every `.kt` under `relay/` **including** `system/`, code lines only (existing `codeOnly`), must not match `SosCodec\s*\.\s*decode\b`, `\bdecodePayload\b`, or an import of `com.connect.mobile.protocol.SosCodec`. Self-check: the regexes catch `SosCodec.decode(c, d)` and `SosCodec.decodePayload(p)` and ignore a KDoc line |
| T-3.7 | `RelayEngineTest` | `startFailures` = 3 × `BleFailure.Other` → 3 starts, 3 `AdvertiserFailed`, fatal = [false, false, true]; `run()` still active; no exception |
| T-3.8 | `RelayEngineTest` | `autoStartStatuses = [INTERNAL_ERROR, SUCCESS, SUCCESS]` → 1 `AdvertiserFailed(Status(INTERNAL_ERROR), fatal = false)`. Then a second key with `[ERROR, ERROR]` → both non-fatal (proves the reset) |
| T-3.9 | `RelayEngineTest` | `scanner.fail(2)` → `ScannerFailed(2, false)`; after 60 s `job.isActive` and `scanner.starts ≥ 2` |
| T-3.10 | `RelayEngineTest` | Advance to t = 1 000 (tx1 in its window). `job.cancel(); runCurrent()` → `stops` contains the gen, `scanner.stops` +1. Advance 60 s → no more starts |
| T-3.11 | `RelayEngineTest` | 10 000 frames with distinct sessions in one synchronous loop; `runCurrent()` → no crash; `receivedFrames == 10_000`; `processedFrames ≤ 10_000` and ≤ 256 + 1 (§4.8); `scheduler.pendingCount() ≤ 32`; `dedup.size() ≤ 1_024` |
| T-3.12 | `security/ManifestComponentsTest` (Kerem's file, approval) | The list gains `.relay.system.RelayService`; existing forbidden and exported tests unchanged and green |
| Extra E1 | `RelayEngineTest` | Watchdog: no auto status → `AdvertiserFailed(Watchdog)` and stop at exactly +2 000 (Q7) |
| Extra E2 | `RelayEngineTest` | Stray success: after tx1 ends, `completeStart(oldGen, SUCCESS)` → `stop(oldGen)` called again |
| Extra E3 | `RelayEngineTest` | During tx1's window (t = 1 000) emit a frame of another session → `Forwarded` emitted at t = 1 000, not after the window |
| Extra E4 | `RelayEngineTest` | `maxPending = 1`, two sessions → second `Dropped(QUEUE_FULL)`; same (sid, seg) with an older seq → `Dropped(STALE)`; newer seq while waiting → `Forwarded` + `Replaced(old, new)` |
| Extra E5 | `RelayEngineTest` | Listener that throws → engine keeps running; `run()` called twice → `IllegalStateException` |
| Extra E6 | `RelayEngineTest` | `TX_POWER_LEVEL == BleSosBroadcaster.TX_POWER_HIGH_DBM` (M3) |
| Extra E7 | `RelayEngineTest` | Scanner `start` returns false 3 times → `ScannerFailed(-1)` fatal on the third; backoff 5/10/20 s |
| Extra E8 ([V6] T-3.4) | `RelayEngineTest` | Two sessions arrive at t = 0 → 6 starts after advancing; every start is after the previous stop (never overlapping); FIFO: the first session's attempt 1 precedes the second's |
| Extra E9 (§6.4 events) | `RelayEngineTest` | One forwarded instance → `CycleStarted` once with the outgoing hop/ttl (1/4); 3 `Transmitted` with attempt 1..3 and `onAir = true`; a replaced pending seq → `Replaced(sid, seg, old, new)` and the `CycleStarted` carries the new seq; rx events carry `rssi`. No event class has a `ByteArray` field (checked with Java reflection over the sealed subclasses) |
| Extra E10 (S6-9 seam) | `RelayEngineTest` | `relayAccepts = { it == 1 }`; frames hop 0, 1, 2 of different instances → only hop 1 is `Forwarded`; hop 0 and 2 → `Dropped(why = null, local = HOP_FILTER, hop = …)`; a filtered instance is not recorded in dedup (the same key at hop 1 later still forwards). Default accepts all |
| Runner R1–R7 | `relay/RelayRunnerTest` | R1 `attach` without `want` → false, no engine made. R2 `want`+`attach` → `running == true`. R3 `stop()` returns only after `advertiser.stop(gen)` and `scanner.stop()` were recorded (the K4 precondition for S6-4). R4 with `stopCallsBack = true` → `stop()` returns at once; without → it returns after 2 000 ms virtual. R5 two consecutive runs → gens strictly increasing across runs. R6 engine events reach `RelayRunner.events`. R7 `stop()` after `detach()` still joins and waits |
| System helpers | `relay/system/RelayServiceGateTest`, `relay/system/RelayEventLogLineTest` | Required permissions per SDK (31+ BT runtime, ≤ 30 fine location); one header-only log line per event type |

### 7.3 T-3.13 androidTest `relay/system/RelayServiceTest`
- **Setup.**
  - Grant `BLUETOOTH_CONNECT/SCAN/ADVERTISE` and `POST_NOTIFICATIONS` with
    `InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(...)` (no `androidx.test:rules`
    needed, F49).
  - Launch `MainActivity` first (`ActivityScenario`, from `androidx.test:core`, which comes in through ext-junit;
    it compiles), so the FGS start is a foreground start.
- **Command** (one connected device): `timeout 1500 ./gradlew connectedDebugAndroidTest
  -Pandroid.testInstrumentationRunnerArguments.class=com.connect.mobile.relay.system.RelayServiceTest`.
- **Steps.**
  1. `container.relayServiceLauncher.start()` → poll `NotificationManager.activeNotifications` (≤ 5 s) for id 9103
     with `channelId == "relay_service"`.
  2. Send `ACTION_STOP` by `startService`. Poll until the notification is gone and `RelayService.alive == false`.
  3. Repeat with `runBlocking { launcher.stop() }`.
- On an emulator without BLE the engine only reports `ScannerFailed`/`AdvertiserFailed`. That is fine; the test
  checks only the notification and lifecycle ([J102] T-3.13).
- **Evidence.** A screenshot of the shade with the 9103 notification goes in the PR.

### 7.4 T-3.14 manual, 3 phones (procedure in `docs/osp-102-phone-test.md`)
**Debug trigger (102.4, debug builds only).** The receiver needs the sender to hold `android.permission.DUMP`,
which adb shell has and other apps do not. Keep the app in the foreground when starting (Android 12+ may refuse a
background FGS start; the result is then `data="started=false"`):
```
adb shell am broadcast -a com.connect.mobile.debug.RELAY_START -n com.connect.mobile/.relay.debug.RelayDebugReceiver
adb shell am broadcast -a com.connect.mobile.debug.RELAY_STOP -n com.connect.mobile/.relay.debug.RelayDebugReceiver
adb logcat -s CONNECT | grep "relay "
```
The receiver does **not** check consent: the consent store is a private `AppContainer` field (Cansu's line) and a
second DataStore on the same file is not allowed. The tester gives consent on the relay screen first (step 2).
**Scheduling.** The story owner has one phone (Samsung S24+). T-3.14 runs later, when the owner meets the
teammates (possibly inside the S6-6 four-phone session). Until then 102.4 is verified with T-3.13 on one device, and
the PR states that T-3.14 evidence follows.

1. Phone A: victim, SOS active (the existing `DebugSosTriggerButton` starts the countdown).
2. Phone B: debug build, victim mode, relay consent given in the S6-5 screen. Then the debug trigger (Q5):
   `adb shell am broadcast -a com.connect.mobile.debug.RELAY_START -n com.connect.mobile/.relay.debug.RelayDebugReceiver`.
   The app is kept in the foreground. Notification 9103 must appear.
3. Phone C: nRF Connect, filter manufacturer 0xFFFF; or the rescuer if its hop filter is off.
4. A and B 2 m apart, C next to B; observe 2 min.
   - Expected: on C, a "CN" frame with `[9] = 0x41` and all other bytes identical to A's frame.
   - Duplicate behaviour: B forwards one cycle (3 × 2 s) per (sid, seq). A's heartbeat (5 min) does not trigger B
     again within 30 min dedup expiry unless seq changes.
5. Evidence: nRF Connect screenshot/export + B's logcat filtered on `relay ` lines (before S6-4).
6. Extra (UNVERIFIED items):
   - Send `RELAY_START` with B in the background while VictimSosService is running. This answers R3 (background FGS
     start) for S6-4.
   - With the screen off for 2 min, record whether forwarding continues (R5).

---

## 8. Implementation checkpoints
Each checkpoint ends green on its verification command before the next starts. Commits: English messages,
`OSP-102: …`, global git identity, no co-author line.

| CP | Deliverables | Files (owner) | Verification |
|---|---|---|---|
| 102.0 | Decisions recorded (§11). Doc updated for merged OSP-107 and [V6] | this doc | — |
| 102.1 | `RelayEngineEvent.kt`, `RelayEngine.kt` (frame path incl. `relayAccepts` seam, advertise loop, scan loop through the shared throttle + restart policy, cancellation). `FakeBleAdvertiser` extension. `RelayEngineTestDoubles.kt`. `RelayEngineTest` T-3.1–3.4, 3.5 (i, ii), 3.7–3.11, E1–E10. `RelayPurityTest` allowlist (approved lines) | new relay files (Eren); `BroadcastTestDoubles.kt` (Eren); `RelayPurityTest.kt` (Kerem, approved) | `timeout 1500 ./gradlew testDebugUnitTest --tests 'com.connect.mobile.relay.*' --tests 'com.connect.mobile.sos.broadcast.*'`, then `timeout 1500 ./gradlew testDebugUnitTest lintDebug` |
| 102.2 | `RelayRunner.kt`, `RelayServiceLauncher.kt`, `RelayRunnerTest` R1–R7. T-3.6 test in `RelayPurityTest` | new (Eren); `RelayPurityTest.kt` (Kerem, approved) | `timeout 1500 ./gradlew testDebugUnitTest lintDebug` |
| 102.3 | `relay/system/`: `RelayService`, `RelayNotifications`, `RelayServiceGate` (+ test), `AndroidRelayServiceLauncher`, `RelayEventLogLine` (+ test), `RelayScanModes` + `RelayScanModesTest`. `RelayScanFilterContractTest` (T-3.5 iii, iv). Manifest entry. `ManifestComponentsTest` line. AppContainer new lines (existing `bleScanThrottle`, own scanner per run, D2). KDoc fix `AndroidBleAdvertiser.kt:42` | new (Eren); manifest/test/AppContainer (approved lines) | `timeout 1500 ./gradlew testDebugUnitTest lintDebug assembleDebug` |
| 102.4 | Debug trigger per Q5 (a): `src/debug/AndroidManifest.xml` + `src/debug/.../relay/debug/RelayDebugReceiver.kt`. No release stub: nothing in `src/main` references the receiver, so a stub would only put a class of that name into the release APK. androidTest `RelayServiceTest` (T-3.13) | new (Eren) | `timeout 1500 ./gradlew assembleDebug assembleRelease lintDebug` (release must not contain the receiver: `aapt2 dump xmltree` or `apkanalyzer manifest print` shows no `RelayDebugReceiver`). Then `timeout 1500 ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.connect.mobile.relay.system.RelayServiceTest` on the S24+. Screenshot |
| 102.5 | Independent review; fixes; PR (T-3.13 screenshot in PR). T-3.14 three-phone session when the teammates meet (§7.4), then `docs/osp-102-phone-test.md` with evidence attached to Jira | docs (Eren) | Full `timeout 1500 ./gradlew testDebugUnitTest lintDebug assembleDebug` on the final head |

---

## 9. Risks
| ID | Scenario | Likelihood | Impact | Mitigation |
|---|---|---|---|---|
| R1 | T-3.14 needs three phones; the owner has one | Certain | Medium (AC-S6-3.8 evidence comes late) | T-3.14 runs when the team meets (§7.4); T-3.13 on the S24+ covers service/notification meanwhile |
| R2 | Generation collision in `AndroidBleAdvertiser`'s table, and a stray stop kills the wrong set | Low with this design, high if one instance were shared | High (relay or victim silently off air) | Second instance (§6.3) + process-wide monotonic gens (§3.6) + test R5 |
| R3 | S6-4 resumes the relay from the background (SOS ended, battery back to 20 %) and Android 12+ refuses the FGS start | Medium (UNVERIFIED whether VictimSosService's FGS exempts the process) | Medium: the relay stays off until the app is opened | The launcher returns false (no crash). T-3.14 step 6 measures it; S6-4 retries on app foreground |
| R4 | The victim set starts while the relay set is not yet released → `TOO_MANY_ADVERTISERS` on chips with 1–2 sets | Low–medium | Low: the victim's retry ladder retries after 5 s; within a 30–60 s countdown it is invisible | Bounded `onStopped` wait in `RelayRunner.stop()` (Q3 c) |
| R5 | Deep sleep (screen off): `delay` stretches, so a tx window stays on air longer or a start is late | Medium | Low: longer airtime costs battery; a late start only delays forwarding. Hardware-filtered scan results wake the CPU while a victim is near | Measured in T-3.14 step 6; Q12 (wake lock) left for S6-6 if needed |
| R6 | `onAdvertisingSetStarted` arrives later than 2 s on some chipsets → false Watchdog failures → fatal → S6-4 suspends | Low | Medium | Q7. Logged as `Watchdog`, so S6-6 can see it. Option (b) of Q7 removes the risk |
| R7 | BT off or permission revoked shows up first as `RadioNotOn`/`PermissionDenied` failures, and 3 of them give a fatal event before S6-4 sees the BT event → wrong reason `ADVERTISER_ERROR` | Medium | Low–medium (wrong reason; no 60 s auto retry) | Q9 |
| R8 | Dense scene: the 256-frame channel drops the oldest frames | Low | Low: the victim repeats every 100–1 000 ms; drops are counted (`received − processed`) | By design ([J102] item 1) |
| R9 | Own advertisements echoed back to own scanner | Low (Android usually does not deliver own adverts, UNVERIFIED) | None: dedup makes them `Duplicate`; hop limit bounds them | [J102] item 8 |
| R10 | Throttle starvation: frequent BT toggles plus the relay's retries use up 5 starts/30 s, and the rescuer start is delayed after a mode switch | Low (K3: never concurrent) | Low | Shared throttle (AC-S6-8.4); retry backoff ≥ 5 s |
| R11 | The debug trigger bypasses consent and battery rules | Debug builds only | Low | Only adb (DUMP) can send it; never in release (checked at 102.4); the T-3.14 procedure gives consent first. No consent check in the receiver (§7.4) |
| R12 | `TX_POWER_HIGH_DBM` renamed or changed in OSP-88 code | Low | Low | Test E6 fails loudly |
| R13 | The `ManifestComponentsTest` "only MainActivity exported" rule vs. a debug exported receiver | — | — | The test reads `src/main` only (F48); the receiver lives in `src/debug` and is permission-guarded (Q5) |
| R14 | Review R7: a scan start that returns false (BT off, no adapter) still uses one slot of the shared 5-per-30-s throttle, because `tryAcquire` runs before `scanner.start` | Medium (BT toggles) | Low: the failure backoff (5, 10, 20 s…) spaces the attempts, so at most a few slots are used; the rescuer and relay never scan at the same time (K3) | Documented only (user decision 2026-12-17); same order as `RescuerScanController` |

---

## 10. Open questions for the story owner
None. All questions (Q1–Q14 of the draft, D2) are decided; see §11.

---

## 11. Decisions
Recorded 2026-12-15 by the story owner (Eren) unless noted. Q2 (OSP-107 strategy) is obsolete: S6-8 merged.

| ID | Decision | Effect in this design |
|---|---|---|
| K1 | The relay keeps Manufacturer Specific Data (company 0xFFFF + "CN" magic/mask) with a **hardware ScanFilter** and scans **continuously** while active (20-min restart, F37). The deviation from the SOW's "service-data-filtered scanning" goes into the SOW change note ([V6] K1) | §4.6; the draft's duty-cycle question (old Q1) is dropped |
| S6-8 | OSP-107 merged: `ble.scan.*` imports everywhere; the engine uses `AppContainer.bleScanThrottle`; no line in `rescuer/*` or `ble/scan/*` is touched; the draft's §5.2 options and checkpoint 102.6 are deleted | §5, §6.5, §8 |
| D2 | (2026-12-17) The relay creates its **own** `ble.scan.system.AndroidBleScanner` for each engine run, with the relay's scan mode (`RelayScanMode` → `ScanSettings.SCAN_MODE_*`), never the rescuer's instance. `AppContainer.bleScanThrottle` stays the single shared throttle and is passed to the relay. Why: `AndroidBleScanner` keeps one active scan per instance, and its `start()`/`stop()` stop whatever that instance is running. With a shared instance a late rescuer `stop()` would silently kill the relay's scan (no `onError`, so the relay stays deaf until the 20-min restart). The scan mode is also fixed per instance, so `config.scanMode` (and S6-9's `relayConfig` override) could not apply | §5.1, §6.4, §6.5 |
| Q3 | (c) Awaitable stop: `RelayRunner.stop()` = `cancelAndJoin` + wait ≤ 2 s for `onStopped` of the live set(s); `RelayServiceLauncher.stop()` is `suspend` | §3.3, §3.6 |
| Q4 | (a) No `RelayLog` in S6-3; events only. Events carry every [V6] §6.4 field (D-V6 d) | §3.2, §3.5 |
| Q5 | (a) Debug-only adb broadcast receiver in `src/debug`; no teammate UI file. No release stub is needed (nothing references it) | §7.4, §8 102.4 |
| Q6 | (a) T-3.5 split: engine throttle assertions + scan-mode mapping test + static filter contract test | §7.2 |
| Q7 | (a) No `onStarted` within the window = `BleFailure.Watchdog`, counts as a failure | §4.5 |
| Q8 | (a) `ScannerFailed(code, fatal)`; `start() == false` and `onScanFailed` both count; fatal at 3 consecutive | §4.6 |
| Q9 | (a) BT-off / permission failures count like any other; KDoc note for S6-4 | §4.5 |
| Q10 | (b) T-3.2 sends 1 + 100 hop-0 frames, then hop 1 and hop 2 → 1 Forwarded + 102 Duplicate (both Jira numbers hold) | §7.2 |
| Q11 | (a) Notification tap opens `MainActivity` only | §6.6 |
| Q12 | (a) No wake lock in S6-3; screen-off behaviour is measured in T-3.14 | §7.4, R5 |
| Q13 | §5.4 rows 1–3 approved; row 4 (AppContainer) approved as new lines only | §5.4 |
| Q14 | (a) Extra constructor parameters: `scanThrottle`, `scanRestart`, `nextGeneration` (and the S6-9 seam `relayAccepts`) | §3.1 |
| D-V6 | Sprint 6 document v6 is the current plan document. Jira text wins where they differ; v6 extras are added: (a) AC-3.4 = no engine path reads indices **≥ 10** or decodes the body (M19); (b) v6 T-3.4 "two sessions at t = 0 → 6 non-overlapping starts, FIFO" becomes extra test E8 (Jira T-3.4 stays the PARSE case, M17); (c) T-3.11 asserts processed ≤ 10 000 and bounded memory (channel 256, DROP_OLDEST); (d) events carry the §6.4 `rx`/`dup`/`cycle`/`tx`/`replaced` data, never payload bytes 8–17 (§3.2); (e) S6-9 seam `relayAccepts(hop)` after parse, before dedup, default accept-all; a rejection is `Dropped(why = null, local = HOP_FILTER)` because `DropReason` has no `EXP_FILTER` yet (S6-9 owns `ExperimentHooks` and that enum value; Kerem's `RelayRules.kt` is not edited) (M18); (f) T-3.14 runs later with the teammates (§7.4) | §3.1, §3.2, §4.3, §7 |

---

## 12. Independent review (2026-12-17): findings and fixes
The user approved fixing R1–R6; R7 is documented only (§9 R14). Every fix has a JVM test that fails without it
(checked by temporarily reverting each fix).

| ID | Finding | Fix | Test (fails without the fix) |
|---|---|---|---|
| R1 (major) | `launcher.stop()` always called `stopService`, also right after `startForegroundService` before the service reached `startForeground` → Android crashes the app (same as OSP-87 L2) | New pure `relay/RelayServiceLifecycle` (owned by `RelayRunner.serviceLifecycle`, so no AppContainer line). It counts pending starts (`requestStart` +1, START `onStartCommand` −1). `requestStop` calls `stopService` only when nothing is pending; the service then calls `startForeground`, sees "not wanted" and stops itself | `RelayServiceLifecycleTest.reviewR1_stopWhileStartIsPendingDoesNotCallStopService` |
| R2 (major) | `RelayService.onDestroy` called `runner.detach()` (wanted = false). After stop + immediate start, the old instance's late `onDestroy` erased the new start; a start during the 2 s stop wait was killed by the trailing `stopService` (same as OSP-87 N9) | `onDestroy` only cancels its own scope (its own engine job) and clears its own instance id. Only `requestStop`, ACTION_STOP and the permission / `startForeground` failure paths clear "wanted". `requestStop` calls `stopService` only if no new start arrived (`!wanted`) — decision and Android call under one lock. The service stops with `stopSelf(startId)`, so a newer queued START keeps it | `reviewR2_lateOnDestroyOfTheOldInstanceDoesNotCancelANewStart`, `reviewR2_startDuringTheStopConfirmWaitKeepsTheService` |
| R3 (minor) | A refused repeat start (`IllegalStateException` / `SecurityException`) called `runner.detach()` and cancelled a running engine | `requestStart` undoes only its own `want()` (`RelayRunner.withdrawWant()`, no cancel) and only if nothing was wanted before | `reviewR3_refusedRepeatStartNeverCancelsARunningEngine`, `reviewR3_refusedFirstStartWithdrawsOnlyItsOwnWant` |
| R4 (minor) | `attach` treated a cancelling-but-unfinished job as gone, so two engines could overlap, and `stop()` joined only the newest job | `RelayRunner` keeps every run not yet awaited. A new engine first joins the unfinished old jobs; `stop()` cancels and joins all of them, then waits ≤ 2 s in total for their live sets | `RelayRunnerTest.reviewR4_newEngineWaitsForTheCancelledOneAndStopWaitsForBoth` (old job finishes on a manually drained dispatcher) |
| R5 (nit) | `onStartCommand` called `startForeground` before checking "wanted" → notification flash on a sticky restart | `onStartCommand` decision table: null intent (sticky) and not wanted → stop **without** `startForeground` (no FGS contract for a restart); START (came from `startForegroundService`) and not wanted → `startForeground` **then** stop (the contract requires it; this is the R1 path); ACTION_STOP → stop without it; no BT permission → `startForeground` then stop only for START below API 34, otherwise stop without it (OSP-87 L2) | `reviewR5_foregroundOnlyWhenTheStartContractRequiresIt` |
| R6 (nit) | A frame whose handling threw was counted as processed but produced no rx event | The catch emits `Dropped(why = null, local = INTERNAL_ERROR, rssi)`; the new `LocalDropReason` enum (ours) also carries `HOP_FILTER` | `RelayEngineTest.reviewR6_frameWhoseHandlingThrowsStillGivesExactlyOneRxEvent` |
| R7 (doc) | Throttle slot used by a failed scan start | Documented (§9 R14) | — |

