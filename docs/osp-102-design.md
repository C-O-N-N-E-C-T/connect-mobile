# OSP-102 Design Note: RelayEngine and RelayService (scan → validate → re-advertise in a foreground service)

Jira: OSP-102 (Sprint 6 story S6-3, FR-RL-03/04/05/06, epic OSP-98 "E4: Multi-Hop BLE Relay", labels RSCH-2-2, TEST-2,
4 SP, assignee Eren). Depends on S6-1 (OSP-100, merged), S6-2 (OSP-101, merged), S6-8 (OSP-107, **not started**).
Blocks S6-4 (OSP-103), S6-9, S6-6.
Base: main c93d71a (= OSP-100 + OSP-101 + OSP-104 merged). Work branch: `OSP-102` (= main c93d71a).

**Status.** Draft for the story owner. Nothing here is approved yet. Every point that needs a user decision is in
§10 (Q1–Q14). Every teammate-owned file the design touches is in §5.4, with the exact change.

**Source tags**
- **[J102]**: the OSP-102 Jira description (source of truth). "item n" = Implementation details n.
- **[J103]**: OSP-103 (S6-4), read only for what it expects from S6-3. **[J107]**: OSP-107 (S6-8). **[J98]**: the
  epic (K2, K3, K4, K6, K8, K10, K14, K15/K17).
- **Code**: a path relative to `app/src/main/java/com/connect/mobile/` unless another root is given. Line numbers
  are from main c93d71a.
- **[api37]**: constant checked with `javap` in `~/Android/Sdk/platforms/android-37.0/android.jar`.
- **UNVERIFIED**: an Android behaviour or a fact that is not settled from the code on disk. Each one names where it is
  checked.
- The "Sprint 6 document" (full K1–K19, Ek A, §6.4) is **not available**. Nothing here assumes its content. Where
  Jira cites it, that is said explicitly.

**Comment language.** Same as OSP-100/101/88: KDoc and comments in new Kotlin files in Turkish, identifiers in English.
Log strings, this document and commit messages in English. No Claude attribution in commits or the PR.

---

## 1. Summary and scope

### 1.1 Summary
The working relay pipeline, run in its own foreground service (K10):

```
AndroidBleScanner (hardware ScanFilter 0xFFFF + "CN")      ← shared ScanStartThrottle (S6-8)
   │ onFrame(companyId, data, rssi)   [binder/main thread]
   ▼
Channel<Frame>(256, DROP_OLDEST)
   ▼  (one processing coroutine)
RelayHeaderParser.parse → RelayDedupCache.firstSeen → RelayRules.decide → RelayRules.rewrite → RelayScheduler.offer
   ▼  (one advertising coroutine, one slot, K8)
RelayScheduler.due → BleAdvertiserPort.start(gen) → txWindowMs → stop(gen) → RelayScheduler.onTransmitted
```

### 1.2 In scope ([J102])
1. `relay/RelayEngine.kt` (pure Kotlin) + `relay/RelayEngineEvent.kt`.
2. Advertising with one slot (K8), the victim's legacy packet shape, the victim's TX power level.
3. Reuse of `AndroidBleAdvertiser` + `LegacyAdvertisement` (a **second instance**, §6.3).
4. Filtered scanning through the scanner port and the app-wide `ScanStartThrottle`.
5. `relay/system/RelayService.kt`: `connectedDevice` FGS, notification 9103 on channel `relay_service`.
6. `relay/RelayServiceLauncher` (interface) + Android implementation; AppContainer wiring.
7. Manifest service entry; `ManifestComponentsTest` update. No new permission.
8. No self-filter (K4 + dedup cover own packets/echoes).
9. This design adds one pure helper, `relay/RelayRunner.kt`. It owns the engine job so that S6-4 can await a stop
   (§3.6, Q3).

### 1.3 Out of scope ([J102] "Out of scope")
- When to start or stop (battery, SOS, Bluetooth, permission) and `relay_log.jsonl`: S6-4. The UI: S6-5.
- Multiple advertising slots (K8: config only, 1 slot). Boot auto-start (not in the SOW).
- The `ble/scan` move itself: S6-8 (Ömer Faruk). This story only consumes it (§5).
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
| F17 | `RelayPurityTest` lets `relay/` (except `relay/system/`) import from the app only: `relay.*`, `protocol.*`, and exactly `sos.SosState`, `mode.AppMode`, `sos.broadcast.AdvPhase`. **Importing `BleAdvertiserPort` or `BleScannerPort` from `relay/` fails this test today** (M6). | `test/.../relay/RelayPurityTest.kt:24-34`, `:42-56` |
| F18 | Test helpers: `FixedRandom(vararg values)` (FixedRandom(100) = always 100) and `ManualClock` (does **not** advance with `delay`, so it is unusable for engine tests in `runTest`). Both are `internal`, in the test source set. | `test/.../relay/RelayTestDoubles.kt:65`, `:81` |
| F19 | `AppContainer.relayController = FakeRelayController()` (S6-4 replaces it). `relayConsentStore` is a `private val`. | `AppContainer.kt:162`, `:166` |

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

### 2.3 Rescuer scanning (OSP-89, Ömer Faruk)
| # | Fact | Where |
|---|---|---|
| F33 | `interface BleScannerPort { fun start(onFrame: (companyId: Int, manufacturerData: ByteArray?, rssi: Int) -> Unit, onError: (errorCode: Int) -> Unit): Boolean; fun stop() }`. It has **no scan request parameter**: no filter and no scan mode (M4). | `rescuer/scan/BleScannerPort.kt:8-15` |
| F34 | The `ScanFilter` is built **inside** `AndroidBleScanner.start` (`setManufacturerData(SosProtocol.COMPANY_ID, SosProtocol.magic(), SosProtocol.magicMask())`). The scan mode is hard-coded `SCAN_MODE_BALANCED`, with `CALLBACK_TYPE_ALL_MATCHES`, `MATCH_MODE_AGGRESSIVE`, report delay 0. `start()` first calls `stop()`. It returns false if the adapter is missing or disabled, or on `SecurityException`/`IllegalStateException`. The data is copied (`copyOf()`). `onScanFailed(code)` → `onError(code)`. | `rescuer/scan/system/AndroidBleScanner.kt:23`, `:34-107`, `:55-61`, `:64`, `:73`, `:84-87`, `:110` |
| F35 | `AndroidBleScanner(context, logger)` has no throttle. **The throttle is applied by the caller**: `RescuerScanController` takes `throttle: ScanStartThrottle = ScanStartThrottle()` and calls `tryAcquire` before every `scanner.start` (M5). | `RescuerScanController.kt:52`, `:236-244`, `:248` |
| F36 | `ScanStartThrottle(maxStarts = 5, windowMs = 30_000)`: `tryAcquire(now): Boolean`, `nextAllowedDelayMs(now): Long`, `remainingStarts(now): Int`, `reset()`. **Already thread-safe**: every method is `synchronized(lock)` (M7). If the newest timestamp is later than `now` (clock went back), it clears all entries. Its defaults come from `RescuerScanDefaults` (rescuer package, M8). | `rescuer/scan/ScanStartThrottle.kt:8-10`, `:17-41`, `:46-48`; `RescuerScanModels.kt:63-69` |
| F37 | `ScanRestartPolicy(restartIntervalMs = 20 min, retryBackoffMs = 5_000, maxRetryBackoffMs = 60_000)`: `nextPeriodicDelayMs(throttleDelay)`, `nextFailureRetryDelayMs(consecutiveFailures, throttleDelay)` (5, 10, 20, 40, 60 s). | `rescuer/scan/ScanRestartPolicy.kt:8-28` |
| F38 | `AppContainer` builds `AndroidBleScanner(appContext, log)` and the rescuer controller **without** passing a throttle, so today the rescuer's throttle is its private default instance. There is no app-level throttle yet. The rescuer clock is `monotonicClock::elapsedRealtimeMillis`. | `AppContainer.kt:297-312` (`:301`, `:308`) |
| F39 | The frame channel pattern is `Channel<RawFrame>(capacity = 256, onBufferOverflow = DROP_OLDEST)`, fed by `trySend` from the scanner callback and drained by one consumer coroutine. | `RescuerScanController.kt:128-131`, `:156-172`, `:250`, `:327` |
| F40 | Test `FakeScanner` exists but is `private` inside `RescuerScanControllerTest`. The relay needs its own fake. | `test/.../rescuer/scan/RescuerScanControllerTest.kt:61` |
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
| M2 | Item 1 frame path ends at "Forward → rewrite → scheduler.offer" | `offer` can return `Dropped(STALE\|QUEUE_FULL)` or `Replaced(oldSeq)` (F10) | `Dropped(why)` for STALE and QUEUE_FULL; `Forwarded(replacedSeq = oldSeq)` for Replaced (§3.2) |
| M3 | Item 2 "txPower … verify constant" | It is `BleSosBroadcaster.TX_POWER_HIGH_DBM = 1`, a TX **level** (= `TX_POWER_HIGH`), not dBm; the field is `AdvParams.txPowerLevel` (F25) | `RelayEngine.TX_POWER_LEVEL = 1` plus a test that asserts it equals `BleSosBroadcaster.TX_POWER_HIGH_DBM`, so `relay/` does not import `BleSosBroadcaster` (§3.1) |
| M4 | T-3.5 "fake scanner records the scan request → filter …, scan mode = config.scanMode" | `BleScannerPort.start` has no filter or mode parameter; the filter and `BALANCED` are fixed inside `AndroidBleScanner` (F33, F34) | The engine cannot observe them. T-3.5 is split (§7, Q6) |
| M5 | Item 1 constructor has no throttle; item 4 "Must use the app-wide ScanStartThrottle" | The throttle is not in the scanner. The caller applies it (F35) | The engine gets `scanThrottle: ScanStartThrottle` (+ `ScanRestartPolicy`) (§3.1, Q14) |
| M6 | Item 1 "relay/RelayEngine.kt (pure)" using `BleScannerPort` and `BleAdvertiserPort` | `RelayPurityTest` forbids those imports in `relay/` (F17) | Allowlist 8 exact class names in Kerem's `RelayPurityTest` (approval needed, §5.4) |
| M7 | [J107] item 3 "Throttle must be thread-safe (verify; add synchronized if not)" | It is already synchronized (F36) | No change; tell Ömer |
| M8 | [J107] moves `ScanStartThrottle` to `ble/scan` | Its default arguments reference `RescuerScanDefaults` (rescuer package) (F36) | Note for Ömer; this design does not change it |
| M9 | T-3.12 "merged manifest" | `ManifestComponentsTest` reads the source manifest (F48) | Assert on the source manifest (same thing for `src/main`). A debug-only manifest (Q5) is outside that test by construction |
| M10 | Item 5 "tap opens MainActivity (victim relay screen)" | There is no deep link to the relay screen. The mode is chosen per launch (F51) | Open `MainActivity` only (like 9101/9301). A relay-screen deep link is a follow-up (Q11) |
| M11 | Item 1 `log: RelayLog = RelayLog.NONE` | `RelayLog` does not exist. [J103] item 4 says S6-4 creates `relay/RelayLog.kt` (interface + NONE) with the §6.4 schema, which is not available | No `RelayLog` in S6-3; the event stream is the single output (Q4) |
| M12 | Event list `AdvertiserFailed(BleFailure)` and `ScannerFailed(code)`; "fatal = true" only in prose | [J103] needs fatal for both advertiser and scanner (`SCANNER_ERROR`) | `AdvertiserFailed(failure, fatal)`, `ScannerFailed(code, fatal)` (§3.2, Q8) |
| M13 | T-3.2 "same instance emitted 100 times as hop 0, then as hop 1 and hop 2 → … 1 Forwarded and 102 Duplicate" | 100 + 1 + 1 = 102 frames give 1 Forwarded + **101** Duplicate | Q10 |
| M14 | T-3.1 "FakeScanner, FakeBleAdvertiser from BroadcastTestDoubles … each stop after exactly 2000 ms" | No reusable FakeScanner (F40); `FakeBleAdvertiser` has no timestamps and no automatic `onStarted` (F32) | New `FakeRelayScanner`; small extension of `FakeBleAdvertiser` (own file) (§7.1) |
| M15 | Item 5 "Runs RelayEngine.run() in a service scope; stops engine in onDestroy" | [J103] needs "engine.stop() runs synchronously first … stopService alone is not enough because onDestroy is asynchronous" | `RelayRunner` holds the job (launched in the service scope) and offers `suspend stop()` (§3.6, Q3) |
| M16 | T-3.3 emits "hop 3 / ttl 2" then "hop 2 / ttl 0" | Dedup runs **before** decide (item 1, F8). If both frames have the same key, the second one is `Duplicate`, not `TTL_EXHAUSTED` | The test uses distinct (sessionId, seq) per frame (§7.2) |

---

## 3. Contracts

### 3.1 `relay/RelayEngine.kt`
```kotlin
package com.connect.mobile.relay

class RelayEngine(
    private val config: RelayConfig,
    private val scanner: BleScannerPort,              // rescuer.scan now; ble.scan after OSP-107 (§5)
    private val advertiser: BleAdvertiserPort,
    private val dedup: RelayDedupCache,
    private val scheduler: RelayScheduler,
    private val clock: () -> Long,                    // elapsedRealtime base; MUST be the throttle's clock base
    private val scanThrottle: ScanStartThrottle,      // NEW vs Jira (M5): the app-wide instance
    private val scanRestart: ScanRestartPolicy = ScanRestartPolicy(),   // NEW: 20-min restart + backoff (F37)
    private val nextGeneration: () -> Int = localGenerationCounter(),   // NEW: process-wide in production (§4.5)
    private val listener: (RelayEngineEvent) -> Unit,
) {
    /** Tek kullanımlık: ikinci çağrı IllegalStateException. İptal edilebilir; finally'de tarayıcı ve yayın durur. */
    suspend fun run()

    /** Son başarılı setin onStopped'ı gelene ya da [timeoutMs] dolana kadar bekler (RelayRunner.stop, K4). */
    suspend fun awaitAdvertiserIdle(timeoutMs: Long)

    /** Tarayıcıdan gelen (kanala yazılan) çerçeve sayısı; T-3.11. */
    val receivedFrames: Long
    /** İşlenen çerçeve sayısı (= Forwarded + Duplicate + Dropped olayları); T-3.11. */
    val processedFrames: Long

    companion object {
        const val FRAME_CHANNEL_CAPACITY = 256        // = RescuerScanController (F39)
        const val FATAL_FAILURE_THRESHOLD = 3         // [J102] item 2
        const val TX_POWER_LEVEL = 1                  // = BleSosBroadcaster.TX_POWER_HIGH_DBM (test-asserted, M3)
        const val SCAN_START_FAILED_CODE = -1         // scanner.start() returned false (no Android code)
    }
}
```
- `RelayLog` is **not** a parameter (Q4). If the user picks Q4 (b), add `log: RelayLog = RelayLog.NONE` before
  `listener`. Nothing else changes.
- `listener` is called from the engine's coroutines, never while a lock is held. It must be fast and non-blocking.
  The engine catches any non-cancellation exception from it (§4.7).
- Engine instances are **single-use**. This follows from F13: after a mid-window cancel the scheduler's slot stays
  full. `RelayRunner` makes a fresh engine (fresh dedup + scheduler) per start (§3.6).

### 3.2 `relay/RelayEngineEvent.kt`
```kotlin
sealed interface RelayEngineEvent {
    /** offer → Accepted (replacedSeq = null) ya da Replaced (eski bekleyen seq). hop/ttl = YENİ değerler. */
    data class Forwarded(val key: RelayKey, val hop: Int, val ttl: Int, val replacedSeq: Int? = null) : RelayEngineEvent
    /** dedup.firstSeen false; hop = gelen kopyanınki (S6-4 "hops sorted distinct", T-4.17). */
    data class Duplicate(val key: RelayKey, val hop: Int) : RelayEngineEvent
    /** PARSE (key null, reject dolu), TTL_EXHAUSTED/HOP_LIMIT (decide), STALE/QUEUE_FULL (offer). */
    data class Dropped(val why: DropReason, val key: RelayKey? = null, val reject: RejectReason? = null) : RelayEngineEvent
    /** onStarted(SUCCESS): paket havada (T-3.14 logcat kanıtı, S6-10 analizi). */
    data class Advertised(val key: RelayKey, val attempt: Int, val generation: Int) : RelayEngineEvent
    /** start → BleFailure; onStarted hata → BleFailure.Status; pencere içinde onStarted yok → BleFailure.Watchdog (Q7). */
    data class AdvertiserFailed(val failure: BleFailure, val fatal: Boolean, val key: RelayKey, val attempt: Int) : RelayEngineEvent
    /** onScanFailed(code) ya da start() false (code = SCAN_START_FAILED_CODE). */
    data class ScannerFailed(val code: Int, val fatal: Boolean) : RelayEngineEvent
}
```
- `AdvertiserFailed.failure` is non-null. `BleFailure.Status(status)` and `BleFailure.Watchdog` already exist (F24),
  so every failure kind fits without a nullable field.
- No event carries body bytes (NFR-SEC-07). `RelayKey` holds only header fields. `RejectReason` comes from
  `protocol` (purity-allowed).
- Every processed frame produces exactly one of `Forwarded`, `Duplicate`, `Dropped`. This is the counter source for
  `RelayState.Active(forwardedCycles, duplicates, dropped)` in S6-4 (F16).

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

### 3.5 RelayLog (Q4)
- **Recommended (a):** S6-3 defines no `RelayLog`. The engine's single output is `RelayEngineEvent`. S6-4 creates
  `relay/RelayLog.kt` + `JsonlRelayLog` ([J103] item 4) and feeds it from `RelayRunner.events`.
- Before S6-4, `RelayService` logs each event as one header-only debug line through `AppLogger`. This is the
  "logcat before" evidence in T-3.14. Example: `relay fwd sid=… seq=… hop=1 ttl=4`. It never contains bytes.
- **(b):** a minimal `interface RelayLog { fun engine(event: RelayEngineEvent) = Unit; companion object { val NONE = object : RelayLog {} } }`. S6-4 may then rename or extend it. It is listed only because Jira's constructor names it.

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
  The SOS countdown is 30–60 s (F52), so up to 2 s is invisible to the user. This is Q3 (c).

### 3.7 `relay/system` Android types
```kotlin
class AndroidRelayServiceLauncher(context: Context, private val runner: RelayRunner) : RelayServiceLauncher
internal object RelayServiceGate { fun bluetoothGranted(context: Context): Boolean }   // §6.1
class RelayNotifications(context: Context) { fun ensureChannel(); fun foreground(): Notification;
    companion object { const val CHANNEL_ID = "relay_service"; const val NOTIFICATION_ID = 9103 } }
internal fun RelayScanMode.toAndroidScanMode(): Int      // LOW_POWER→0, BALANCED→1, LOW_LATENCY→2 (F41)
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
    val event = try { synchronized(lock) { handle(frame) } } catch (e: Exception) { /* CancellationException rethrown */ null }
    processed.incrementAndGet()
    if (event != null) emit(event)
    if (event is Forwarded && event.replacedSeq == null) wake.trySend(Unit)
}

private fun handle(f: Frame): RelayEngineEvent {           // under lock
    val parsed = RelayHeaderParser.parse(f.companyId, f.data)
    if (parsed is RelayParseResult.Rejected) return Dropped(DropReason.PARSE, null, parsed.reason)
    val h = (parsed as RelayParseResult.Ok).header
    val now = clock()
    if (!dedup.firstSeen(h.key, now)) return Duplicate(h.key, h.hop)
    return when (val d = RelayRules.decide(h, config)) {
        is RelayDecision.Drop -> Dropped(d.why, h.key)
        is RelayDecision.Forward -> {
            val bytes = RelayRules.rewrite(f.data!!, d.ttl, d.hop)        // Ok ⇒ data is 20 bytes (F1, F6)
            when (val r = scheduler.offer(RelayItem(h.key, d.ttl, d.hop, bytes), now)) {
                OfferResult.Accepted -> Forwarded(h.key, d.hop, d.ttl)
                is OfferResult.Replaced -> Forwarded(h.key, d.hop, d.ttl, replacedSeq = r.oldSeq)
                is OfferResult.Dropped -> Dropped(r.why, h.key)
            }
        }
    }
}
```
- The order is exactly [J102] item 1: parse → dedup → decide → rewrite → offer. As a known consequence (already in
  the scheduler KDoc), a key that was first seen and dropped by a rule, or dropped with QUEUE_FULL, is not retried
  until `dedupExpiryMs` (F13 area, `RelayScheduler.kt:73-75`).
- The engine never indexes `manufacturerData` itself. Only the parser (indices 0..9) and `rewrite` (index 9) touch
  it (AC-S6-3.4).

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
    val gen = nextGeneration()
    val pending = Pending(gen, CompletableDeferred<BleStatus>())
    inFlight.set(pending)                                   // BEFORE start: onStarted may come synchronously
    val t0 = clock()
    var failure: BleFailure? = null
    try {
        failure = advertiser.start(gen, AdvParams(config.advPhase, TX_POWER_LEVEL), tx.data, callbacks)
        if (failure == null) {
            val status = withTimeoutOrNull(config.txWindowMs) { pending.started.await() }
            failure = when (status) { null -> BleFailure.Watchdog; BleStatus.SUCCESS -> null; else -> BleFailure.Status(status) }
            if (failure == null) {
                consecutiveAdvFailures = 0
                emit(Advertised(tx.key, tx.attempt, gen))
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
}
```
- **Callbacks object** (one per engine):
  - `onStarted(g, status, _)`: if `inFlight.get()?.gen == g`, complete its deferred with `status`, and on SUCCESS
    set `liveSet = g`. Otherwise, if `status == SUCCESS`, call `advertiser.stop(g)`. That is a stray or late set
    (e.g. success after the watchdog); it must never stay on air (copies `BleSosBroadcaster.kt:535-546`).
  - `onStopped(g)`: if `liveSet == g`, set `liveSet = null` (`MutableStateFlow<Int?>`, used by
    `awaitAdvertiserIdle`).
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
- **T-3.7 worked through** (start always fails): attempts at 100, 200, 300 → 3 `AdvertiserFailed`, the third with
  `fatal = true`. The cycle is complete and `run()` is still running.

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
  channel then holds exactly the last 256 frames, and after `runCurrent()`: `received == 10_000`,
  `processed == 256`.
- S6-4 may surface these numbers in `relay_log`.

---

## 5. Scanner before and after OSP-107 (S6-8)

### 5.1 Facts that shape the choice
- S6-8 is a pure move: `BleScannerPort`, `AndroidBleScanner`, `ScanStartThrottle`, `ScanRestartPolicy`,
  `BoundedLruCache` go to `ble/scan`. It adds an `AndroidBleScanner(scanMode: Int = BALANCED)` parameter and one
  `AppContainer` throttle passed to both scanners ([J107] items 1–3).
- Class names and signatures stay the same. Only the package changes.
- The relay default scan mode (`BALANCED`, F14) equals the current hard-coded rescuer mode (F34). Before S6-8 the
  relay is therefore functionally correct with the default config.
- The throttle is a caller-side object (F35). "One instance app-wide" (AC-S6-8.4) is purely an `AppContainer`
  wiring fact.

### 5.2 Options
| Option | What | Pros | Cons |
|---|---|---|---|
| (a) Use `rescuer.scan` types now | Engine imports `rescuer.scan.{BleScannerPort, ScanStartThrottle, ScanRestartPolicy}`. AppContainer adds `bleScanThrottle` and passes it to the relay **and** (one approved line) to the rescuer controller. After S6-8: import-only follow-up | Not blocked. One throttle immediately. No duplicated code | Touches one line in Ömer's AppContainer block, the very line S6-8 also writes (trivial merge conflict). Small follow-up after S6-8 |
| (b) Pure parts now, Android wiring after S6-8 | Engine/runner/tests (102.1–102.2) use `rescuer.scan` types (the same classes). The AppContainer wiring (102.3) waits for S6-8 and then uses S6-8's throttle | No teammate line changed. No follow-up for the throttle | 102.3/102.4/T-3.14 blocked until S6-8 merges ("by G3" per [J107]) |
| (c) Relay-local port + adapter | `relay/RelayScanPort` + adapter over `AndroidBleScanner` | Independent of S6-8 | Duplicates a port. The throttle still has to be shared. Contradicts [J102] item 4 ("same signature") and S6-8's goal |
| (d) Do part of S6-8 ourselves | Move files now | Unblocks everything | It is Ömer's story. Big teammate-file churn. Conflicts with his work |

**Recommendation: (b) with (a) as the fallback.** Start 102.1–102.2 now (they need no wiring). If S6-8 has not
merged when 102.3 starts, switch to (a) and ask the user to approve the one rescuer line (§5.4 row 4). Either way,
the code after S6-8 is the same.

### 5.3 Follow-up after S6-8 merges (any option)
1. `RelayEngine.kt`, `RelayRunner.kt`, tests: `rescuer.scan.X` → `ble.scan.X` imports (about 5 lines).
2. `RelayPurityTest` allowlist entries: `rescuer.scan.*` names → `ble.scan.*` names (3 lines, same approval
   scope).
3. `AppContainer`: `AndroidBleScanner(appContext, log, scanMode = relayConfig.scanMode.toAndroidScanMode())`, and
   use S6-8's single `bleScanThrottle` (delete ours if (a) was used).

### 5.4 Teammate-owned files this design touches (each needs explicit per-line approval)
| # | File | Owner (git log/blame) | Exact change |
|---|---|---|---|
| 1 | `app/src/test/java/com/connect/mobile/relay/RelayPurityTest.kt` | Kerem (OSP-100) | (i) Add to `allowedAppClasses` (lines 24-28): `com.connect.mobile.sos.broadcast.AdvParams`, `.BleAdvertiserPort`, `.BleCallbacks`, `.BleFailure`, `.BleStatus`, `com.connect.mobile.rescuer.scan.BleScannerPort`, `.ScanStartThrottle`, `.ScanRestartPolicy` (later `ble.scan.*`). Exact names, not package prefixes, so `AndroidBleScanner` and `BleSosBroadcaster` stay forbidden. (ii) T-3.6 [J102]: new test `relayNeverDecodesBody()` + its self-check (§7.2). New functions only; no existing line edited except the set literal |
| 2 | `app/src/test/java/com/connect/mobile/security/ManifestComponentsTest.kt` | Kerem (OSP-84) | Line 73: `listOf(".sos.service.VictimSosService", ".rescuer.scan.RescuerScanService")` → add `".relay.system.RelayService"`. Nothing else (the existing forbidden-permission and "only MainActivity exported" tests already cover T-3.12) |
| 3 | `app/src/main/AndroidManifest.xml` | Kerem (OSP-84, services block) | Insert after line 114 only: a comment line + `<service android:name=".relay.system.RelayService" android:exported="false" android:foregroundServiceType="connectedDevice" />`. No permission line |
| 4 | `app/src/main/java/com/connect/mobile/AppContainer.kt` | Shared: Cansu (relay lines 160-178), Ömer (rescuer 295-312) | New lines only, after line 178 (§6.5). **Only with option (a):** one new argument line `throttle = bleScanThrottle,` in the `RescuerScanController(...)` call (after line 301) |
| 5 | (only if Q5 (b)) `ui/victim/relay/RelayScreen.kt` | Cansu (OSP-104) | 1–3 lines calling a debug composable. **Not** in the recommended option |

**Not touched:**
- `rescuer/scan/*` (Ömer).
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
- It is wired into `AndroidBleScanner(scanMode = …)` once S6-8 adds that parameter (§5.3). Until then the relay
  scans with the hard-coded `BALANCED`, which equals `RelayConfig.DEFAULT.scanMode`. A KDoc note says so.

### 6.5 AppContainer wiring (new lines after line 178)
```kotlin
// OSP-102 (S6-3): aktarıcı motoru, servis başlatıcısı ve paylaşılan tarama sınırlayıcısı.
private val relayConfig = RelayConfig.DEFAULT
private val bleScanThrottle = ScanStartThrottle()          // (a) also passed to the rescuer; (b) replaced by S6-8's
val relayRunner: RelayRunner by lazy {
    val advertiser = AndroidBleAdvertiser(appContext, log)   // second instance: own generation table (§6.3)
    val scanner = AndroidBleScanner(appContext, log)         // S6-8: scanMode = relayConfig.scanMode.toAndroidScanMode()
    RelayRunner { listener, nextGeneration ->
        RelayEngine(
            config = relayConfig, scanner = scanner, advertiser = advertiser,
            dedup = RelayDedupCache(relayConfig.dedupCapacity, relayConfig.dedupExpiryMs),
            scheduler = RelayScheduler(relayConfig, Random.Default),
            clock = monotonicClock::elapsedRealtimeMillis,   // same base as the rescuer's throttle calls (§4.2)
            scanThrottle = bleScanThrottle,
            nextGeneration = nextGeneration,
            listener = listener,
        )
    }
}
val relayServiceLauncher: RelayServiceLauncher by lazy { AndroidRelayServiceLauncher(appContext, relayRunner) }
```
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
| `FakeRelayScanner : BleScannerPort` | new `test/.../relay/RelayEngineTestDoubles.kt` | `starts`, `stops` counters; `startResults: ArrayDeque<Boolean>` (default true); `emit(companyId = 0xFFFF, data)`; `emitMany(n, data)`; `fail(code)` calls the stored `onError` |
| Shared throttle | real `ScanStartThrottle()` | "counted 1" = `remainingStarts(clock()) == 4` (no fake needed: final class, already pure) |
| Clock | `{ testScheduler.currentTime }` | Not `ManualClock` (F18) |
| Random | `FixedRandom(100)` from `RelayTestDoubles.kt` | Reused |
| Packets | `distinctivePacket(ttl, hop, sessionId, seq).bytes()` from `RelayTestDoubles.kt` | Reused |
| Engine builder | `engine(config = RelayConfig.DEFAULT, …)` helper in `RelayEngineTestDoubles.kt` | New; collects events into a list |

### 7.2 JVM tests (`runTest` + `StandardTestDispatcher`)
| Test | Class / file | What exactly |
|---|---|---|
| T-3.1 | `relay/RelayEngineTest` | defaults, FixedRandom(100), auto SUCCESS. Emit `distinctivePacket(ttl 5, hop 0)`; `advanceTimeBy(20_000)`. Expect 3 starts. Each `data` equals the input except `[9] == 0x41`. Each start has a stop for the same gen with `stopTime − startTime == 2_000`. Gens strictly increasing. `params == AdvParams(LOW_LATENCY, 1)` |
| T-3.2 | `RelayEngineTest` | Same key: hop 0 ×N, then hop 1, then hop 2 → exactly 3 starts, 1 `Forwarded`, Duplicate count per Q10 |
| T-3.3 | `RelayEngineTest` | `RelayConfig(hopLimit = 3)`. Frame A (sid 1): hop 3/ttl 2 → `Dropped(HOP_LIMIT)`. Frame B (**sid 2**, M16): hop 2/ttl 0 → `Dropped(TTL_EXHAUSTED)`. 0 starts after 20 s |
| T-3.4 | `RelayEngineTest` | Bad magic → `Dropped(PARSE, reject = MAGIC)`; session 0 → `Dropped(PARSE, reject = SESSION_ZERO)`; 0 starts |
| T-3.5 (adapted, Q6) | `RelayEngineTest` + `relay/system/RelayScanModesTest` + `relay/RelayScanFilterContractTest` | (i) Engine start → `scanner.starts == 1` and `throttle.remainingStarts == 4`. (ii) Throttle pre-filled with 5 starts → no `scanner.start` until 30 000 ms, then 1. (iii) Mapping 0/1/2 for the three modes. (iv) Static source check: `AndroidBleScanner.kt` contains `setManufacturerData(SosProtocol.COMPANY_ID, SosProtocol.magic(), SosProtocol.magicMask())` and no `startScan(` without filter list. Reads Ömer's file, does not change it; path updated after S6-8 |
| T-3.6 | `RelayPurityTest` (Kerem's file, approval) | `relayNeverDecodesBody()`: every `.kt` under `relay/` **including** `system/`, code lines only (existing `codeOnly`), must not match `SosCodec\s*\.\s*decode\b`, `\bdecodePayload\b`, or an import of `com.connect.mobile.protocol.SosCodec`. Self-check: the regexes catch `SosCodec.decode(c, d)` and `SosCodec.decodePayload(p)` and ignore a KDoc line |
| T-3.7 | `RelayEngineTest` | `startFailures` = 3 × `BleFailure.Other` → 3 starts, 3 `AdvertiserFailed`, fatal = [false, false, true]; `run()` still active; no exception |
| T-3.8 | `RelayEngineTest` | `autoStartStatuses = [INTERNAL_ERROR, SUCCESS, SUCCESS]` → 1 `AdvertiserFailed(Status(INTERNAL_ERROR), fatal = false)`. Then a second key with `[ERROR, ERROR]` → both non-fatal (proves the reset) |
| T-3.9 | `RelayEngineTest` | `scanner.fail(2)` → `ScannerFailed(2, false)`; after 60 s `job.isActive` and `scanner.starts ≥ 2` |
| T-3.10 | `RelayEngineTest` | Advance to t = 1 000 (tx1 in its window). `job.cancel(); runCurrent()` → `stops` contains the gen, `scanner.stops` +1. Advance 60 s → no more starts |
| T-3.11 | `RelayEngineTest` | `emitMany(10_000)` with distinct sessions in one synchronous loop; `runCurrent()` → no crash; `receivedFrames == 10_000`; `processedFrames == 256`; `scheduler.pendingCount() ≤ 32`; `dedup.size() ≤ 1_024` |
| T-3.12 | `security/ManifestComponentsTest` (Kerem's file, approval) | The list gains `.relay.system.RelayService`; existing forbidden and exported tests unchanged and green |
| Extra E1 | `RelayEngineTest` | Watchdog: no auto status → `AdvertiserFailed(Watchdog)` and stop at exactly +2 000 (Q7) |
| Extra E2 | `RelayEngineTest` | Stray success: after tx1 ends, `completeStart(oldGen, SUCCESS)` → `stop(oldGen)` called again |
| Extra E3 | `RelayEngineTest` | During tx1's window (t = 1 000) emit a frame of another session → `Forwarded` emitted at t = 1 000, not after the window |
| Extra E4 | `RelayEngineTest` | `maxPending = 1`, two sessions → second `Dropped(QUEUE_FULL)`; same (sid, seg) with an older seq → `Dropped(STALE)`; newer seq while waiting → `Forwarded(replacedSeq = old)` |
| Extra E5 | `RelayEngineTest` | Listener that throws → engine keeps running; `run()` called twice → `IllegalStateException` |
| Extra E6 | `RelayEngineTest` | `TX_POWER_LEVEL == BleSosBroadcaster.TX_POWER_HIGH_DBM` (M3) |
| Extra E7 | `RelayEngineTest` | Scanner `start` returns false 3 times → `ScannerFailed(-1)` fatal on the third; backoff 5/10/20 s |
| Runner R1–R5 | `relay/RelayRunnerTest` | R1 `attach` without `want` → false, no engine made. R2 `want`+`attach` → `running == true`. R3 `stop()` returns only after `advertiser.stop(gen)` and `scanner.stop()` were recorded (the K4 precondition for S6-4). R4 with `stopCallsBack = true` → `stop()` returns at once; without → it returns after 2 000 ms virtual. R5 two consecutive runs → gens strictly increasing across runs |

### 7.3 T-3.13 androidTest `relay/system/RelayServiceTest`
- **Setup.**
  - Grant `BLUETOOTH_CONNECT/SCAN/ADVERTISE` and `POST_NOTIFICATIONS` with
    `InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(...)` (no `androidx.test:rules`
    needed, F49).
  - Launch `MainActivity` first (`ActivityScenario`, from `androidx.test:core`, which comes in through ext-junit,
    UNVERIFIED), so the FGS start is a foreground start.
- **Steps.**
  1. `container.relayServiceLauncher.start()` → poll `NotificationManager.activeNotifications` (≤ 5 s) for id 9103
     with `channelId == "relay_service"`.
  2. Send `ACTION_STOP` by `startService`. Poll until the notification is gone and `RelayService.alive == false`.
  3. Repeat with `runBlocking { launcher.stop() }`.
- On an emulator without BLE the engine only reports `ScannerFailed`/`AdvertiserFailed`. That is fine; the test
  checks only the notification and lifecycle ([J102] T-3.13).
- **Evidence.** A screenshot of the shade with the 9103 notification goes in the PR.

### 7.4 T-3.14 manual, 3 phones (procedure in a new `docs/osp-102-phone-test.md`)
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
| 102.0 | User answers Q1–Q14. Approvals for §5.4 rows 1–4 recorded in this doc (§11 Decisions) | this doc | — |
| 102.1 | `RelayEngineEvent.kt`, `RelayEngine.kt` (frame path, advertise loop, scan loop, cancellation). `FakeBleAdvertiser` extension. `RelayEngineTestDoubles.kt`. `RelayEngineTest` T-3.1–3.5(i, ii), 3.7–3.11, E1–E7. `RelayPurityTest` allowlist (approved lines) | new relay files (Eren); `BroadcastTestDoubles.kt` (Eren); `RelayPurityTest.kt` (Kerem, approved) | `timeout 1500 ./gradlew testDebugUnitTest --tests 'com.connect.mobile.relay.*' --tests 'com.connect.mobile.sos.broadcast.*'`, then `timeout 1500 ./gradlew testDebugUnitTest lintDebug` |
| 102.2 | `RelayRunner.kt`, `RelayServiceLauncher.kt`, `RelayRunnerTest` R1–R5. T-3.6 test in `RelayPurityTest` | new (Eren); `RelayPurityTest.kt` (Kerem, approved) | `timeout 1500 ./gradlew testDebugUnitTest lintDebug` |
| 102.3 | `relay/system/`: `RelayService`, `RelayNotifications`, `RelayServiceGate`, `AndroidRelayServiceLauncher`, `RelayScanModes` + `RelayScanModesTest`. `RelayScanFilterContractTest` (T-3.5 iii, iv). Manifest entry. `ManifestComponentsTest` line. AppContainer new lines (+ rescuer throttle line only if §5.2 (a)). KDoc fix `AndroidBleAdvertiser.kt:42`. **Gate:** S6-8 merged, or option (a) approved | new (Eren); manifest/test/AppContainer (approved lines) | `timeout 1500 ./gradlew testDebugUnitTest lintDebug assembleDebug` |
| 102.4 | Debug trigger per Q5 (recommended: `src/debug/AndroidManifest.xml` + `src/debug/.../relay/debug/RelayDebugReceiver.kt`). androidTest `RelayServiceTest` (T-3.13) | new (Eren) | `timeout 1500 ./gradlew assembleDebug assembleRelease lintDebug` (release must not contain the receiver: `aapt2 dump xmltree` or `apkanalyzer manifest print` shows no `RelayDebugReceiver`). Then `timeout 1500 ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.connect.mobile.relay.system.RelayServiceTest` on a device/emulator. Screenshot |
| 102.5 | T-3.14 three-phone session; `docs/osp-102-phone-test.md` with evidence; independent review; fixes; PR (T-3.13 screenshot in PR, T-3.14 evidence attached to Jira) | docs (Eren) | Full `timeout 1500 ./gradlew testDebugUnitTest lintDebug assembleDebug` on the final head |
| 102.6 | After S6-8 merges (if not already): §5.3 follow-up (imports, scanMode, single throttle) | relay files + approved allowlist lines | `timeout 1500 ./gradlew testDebugUnitTest lintDebug` |

---

## 9. Risks
| ID | Scenario | Likelihood | Impact | Mitigation |
|---|---|---|---|---|
| R1 | S6-8 is late or changes signatures; 102.3 is blocked or rebased | Medium | Medium (schedule) | §5.2 fallback (a); the engine depends only on interfaces whose signatures S6-8 keeps |
| R2 | Generation collision in `AndroidBleAdvertiser`'s table, and a stray stop kills the wrong set | Low with this design, high if one instance were shared | High (relay or victim silently off air) | Second instance (§6.3) + process-wide monotonic gens (§3.6) + test R5 |
| R3 | S6-4 resumes the relay from the background (SOS ended, battery back to 20 %) and Android 12+ refuses the FGS start | Medium (UNVERIFIED whether VictimSosService's FGS exempts the process) | Medium: the relay stays off until the app is opened | The launcher returns false (no crash). T-3.14 step 6 measures it; S6-4 retries on app foreground |
| R4 | The victim set starts while the relay set is not yet released → `TOO_MANY_ADVERTISERS` on chips with 1–2 sets | Low–medium | Low: the victim's retry ladder retries after 5 s; within a 30–60 s countdown it is invisible | Bounded `onStopped` wait in `RelayRunner.stop()` (Q3 c) |
| R5 | Deep sleep (screen off): `delay` stretches, so a tx window stays on air longer or a start is late | Medium | Low: longer airtime costs battery; a late start only delays forwarding. Hardware-filtered scan results wake the CPU while a victim is near | Measured in T-3.14 step 6; Q12 (wake lock) left for S6-6 if needed |
| R6 | `onAdvertisingSetStarted` arrives later than 2 s on some chipsets → false Watchdog failures → fatal → S6-4 suspends | Low | Medium | Q7. Logged as `Watchdog`, so S6-6 can see it. Option (b) of Q7 removes the risk |
| R7 | BT off or permission revoked shows up first as `RadioNotOn`/`PermissionDenied` failures, and 3 of them give a fatal event before S6-4 sees the BT event → wrong reason `ADVERTISER_ERROR` | Medium | Low–medium (wrong reason; no 60 s auto retry) | Q9 |
| R8 | Dense scene: the 256-frame channel drops the oldest frames | Low | Low: the victim repeats every 100–1 000 ms; drops are counted (`received − processed`) | By design ([J102] item 1) |
| R9 | Own advertisements echoed back to own scanner | Low (Android usually does not deliver own adverts, UNVERIFIED) | None: dedup makes them `Duplicate`; hop limit bounds them | [J102] item 8 |
| R10 | Throttle starvation: frequent BT toggles plus the relay's retries use up 5 starts/30 s, and the rescuer start is delayed after a mode switch | Low (K3: never concurrent) | Low | Shared throttle (AC-S6-8.4); retry backoff ≥ 5 s |
| R11 | The debug trigger bypasses consent and battery rules | Debug builds only | Low | Receiver checks `hasConsent` before starting; never in release (checked at 102.4) |
| R12 | `TX_POWER_HIGH_DBM` renamed or changed in OSP-88 code | Low | Low | Test E6 fails loudly |
| R13 | The `ManifestComponentsTest` "only MainActivity exported" rule vs. a debug exported receiver | — | — | The test reads `src/main` only (F48); the receiver lives in `src/debug` and is permission-guarded (Q5) |

---

## 10. Open questions for the story owner
- **Q1 K1 ("K1 story owner decides").**
  - The K1 text is not available (Sprint 6 document). In [J102] it appears in AC-S6-3.3: "(FR-RL-03, K1): the relay
    scans with a hardware ScanFilter (company 0xFFFF + "CN" mask), not an unfiltered scan, through the shared
    scanner and throttle". In the Sprint 5 plan the analogous Jira-K1 was the 0xFFFF + "CN" filter rule
    (`docs/osp-88-design.md` "Naming").
  - So K1 is about **how the relay scans**. The filter itself is fixed by the AC. What seems left to decide is the
    scan **duty pattern**.
  - Options:
    - (a) Continuous filtered scan while the relay is active (20-min restart, F37), at `config.scanMode` (BALANCED).
    - (b) Duty-cycled scan (e.g. 10 s on / 20 s off) to save battery.
    - (c) Pause scanning during each own tx window.
  - **Recommendation: (a).** It is what the engine above implements, it matches the rescuer and K6
    (`scanMode BALANCED`), and battery is already bounded by the 20 %/15 % rules. *Please paste the K1 text if it
    means something else.*
- **Q2 Scanner / OSP-107 strategy** (§5.2).
  - (a) `rescuer.scan` types now + 1 approved rescuer line;
  - (b) pure parts now, wiring after S6-8;
  - (c) relay-local port;
  - (d) do S6-8 ourselves.
  - **Recommendation: (b), with (a) as the fallback** if S6-8 is not merged when 102.3 starts. No duplication, and
    the teammate-line change happens only if really needed.
- **Q3 Engine ownership and the synchronous stop for S6-4** (§3.6).
  - (a) Jira literal: the service owns the job and stops it in `onDestroy`. Not awaitable, so it fails K4 ([J103]).
  - (b) `RelayRunner` (job launched in the service scope, `suspend stop() = cancelAndJoin`), and
    `RelayServiceLauncher.stop()` is `suspend` and calls it.
  - (c) = (b) + a bounded (2 s) wait for `onAdvertisingSetStopped` of the last live set.
  - **Recommendation: (c).** One awaitable call for S6-4. It frees the radio set before the victim set starts. It
    costs ≤ 2 s inside a 30–60 s countdown.
- **Q4 RelayLog in S6-3** (§3.5).
  - (a) No `RelayLog` in S6-3; events are the only output; S6-4 writes the log from `RelayRunner.events`.
  - (b) A minimal `RelayLog { fun engine(event) }` + `NONE` now; S6-4 extends.
  - (c) Guess the §6.4 schema now.
  - **Recommendation: (a).** S6-4 owns the §6.4 schema, which we cannot see. (c) would invent it, and (b) adds an
    interface S6-4 would likely rewrite.
- **Q5 Temporary debug trigger for T-3.14.**
  - (a) Debug-only `BroadcastReceiver` in `src/debug/AndroidManifest.xml`, `exported="true"`,
    `android:permission="android.permission.DUMP"` (only adb shell or system can send it; shell holding DUMP is
    UNVERIFIED on the test phones and is checked at 102.4). It checks consent and then calls
    `relayServiceLauncher.start()`/`stop()`. Not shipped.
  - (b) Debug composable (src/debug + release no-op twin, like `DebugSosTriggerButton`) called from `RelayScreen`.
    That needs 1–3 lines in Cansu's file.
  - (c) Wait for S6-4/S6-5 UI to drive it.
  - **Recommendation: (a).** No teammate file, absent from release, no UI change. (b) is the fallback if DUMP does
    not work on a test phone.
- **Q6 T-3.5 cannot be done as written** (M4: the port carries no filter or mode).
  - (a) Split it: engine-level throttle assertions + scan-mode mapping test + a static contract test that reads
    `AndroidBleScanner.kt` for the filter call (§7.2).
  - (b) Extend `BleScannerPort.start` with a `ScanRequest` (filter spec + mode). That changes Ömer's interface and
    the rescuer callers.
  - (c) Ask Ömer to add a pure filter-spec object in S6-8 and test that.
  - **Recommendation: (a)** now, and mention (c) to Ömer as a nice-to-have. (b) is too invasive for a test.
- **Q7 No `onStarted` within the 2 s window.**
  - (a) It counts as a failure (`BleFailure.Watchdog`) toward the bound and the fatal counter.
  - (b) It is not a failure; a missing callback is ignored.
  - (c) It is a failure only when no callback arrives for 5 s (the victim's `OP_TIMEOUT_MS`): the set is already
    stopped at 2 s, and a late SUCCESS cancels the failure.
  - **Recommendation: (a).** A window without confirmation probably was not on air. It is visible in logs (R6), and
    it matches the victim's watchdog idea. (c) is more correct but adds state.
- **Q8 Scanner failure semantics** (M12).
  - (a) `ScannerFailed(code, fatal)`; `start() == false` and `onScanFailed` both count; fatal at 3 consecutive;
    reset after a full healthy scan period or when the failed session delivered frames.
  - (b) Only `onScanFailed` counts; `start() == false` is silent.
  - (c) No fatal for the scanner (Jira's literal `ScannerFailed(code)`).
  - **Recommendation: (a).** S6-4 needs `SCANNER_ERROR` ([J103] state table), and a refused start is as fatal as a
    failed scan.
- **Q9 Failures caused by BT off or missing permission** (`RadioNotOn`, `PermissionDenied`, `NoAdapter`).
  - (a) They count like any failure (simple; S6-4 must check BT/permission before mapping fatal to
    `ADVERTISER_ERROR`).
  - (b) Reported but excluded from the fatal counter.
  - **Recommendation: (a)** plus a KDoc note for S6-4. The engine stays policy-free, and S6-4 already has
    BluetoothStateSource and ReadinessProbe (R7).
- **Q10 T-3.2 arithmetic** (M13).
  - (a) Emit 100 hop-0 frames + hop 1 + hop 2 (literal) and assert 1 Forwarded + **101** Duplicate.
  - (b) Emit 1 + 100 hop-0 frames + hop 1 + hop 2 to match "102 Duplicate".
  - **Recommendation: (b).** It keeps both Jira numbers (1 and 102) true, reading "100 times" as 100 re-emissions.
    The PR notes the reading.
- **Q11 Notification tap target** (M10).
  - (a) Open `MainActivity` only (like 9101/9301).
  - (b) Add an extra that routes to the relay screen. That needs changes in `MainActivity`/`VictimRoute` (Cansu)
    and conflicts with the per-launch mode choice (OSP-108).
  - **Recommendation: (a)** now, and (b) as an S6-5 follow-up request to Cansu.
- **Q12 Wake lock during pending cycles (Doze, R5).**
  - (a) None in S6-3; measure in T-3.14.
  - (b) A timed `PARTIAL_WAKE_LOCK` (≤ 10 s per acquire, a second `BroadcastWakeLock` instance with its own tag)
    while the scheduler has pending cycles.
  - **Recommendation: (a).** No evidence of a problem yet. Hardware-filtered results wake the CPU anyway. Add (b)
    in S6-6 only if the screen-off measurement shows late or long windows.
- **Q13 Teammate-file approvals** (§5.4).
  - Please approve, line by line:
    - row 1: `RelayPurityTest` allowlist (8 names) + the T-3.6 test functions;
    - row 2: `ManifestComponentsTest` line 73;
    - row 3: `AndroidManifest.xml` service entry;
    - row 4: AppContainer new lines (+ the rescuer throttle line only for Q2 (a)).
  - **Recommendation: approve rows 1–4.** Rows 1–3 are required by [J102] items 1, 7 and T-3.6/T-3.12; row 4 is
    only additive under Q2 (b).
- **Q14 Engine constructor vs. Jira** (M5, M11).
  - (a) Add `scanThrottle`, `scanRestart`, `nextGeneration`; no `log` (Q4 a).
  - (b) Keep Jira's exact constructor and hide the throttle in a `ThrottledBleScanner` decorator. Then the engine
    cannot know the throttle delay, and retry timing becomes guesswork.
  - **Recommendation: (a).** It mirrors `RescuerScanController`'s proven parameters (F35, F37). The generation
    source prevents R2.

---

## 11. Decisions
*(Filled in after the user answers §10. Until then nothing in §3–§8 is binding.)*
