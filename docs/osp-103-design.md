# OSP-103 Design Note: relay lifecycle, own-SOS priority and relay_log.jsonl

Jira: OSP-103 (Sprint 6 story S6-4, epic OSP-98, 3 SP, assignee Eren). Depends on OSP-102 and OSP-104 (both merged).
Blocks OSP-105 (S6-6, four-phone test). Base: main a046284 (includes OSP-108, PR #23). Branch: `OSP-103`.

**Status.** Approved and implemented. §2 D1–D8 are decided by the story owner (2026-12-19/20). §10 Q1–Q5 were
approved as recommended on 2026-12-20.

**Sources.** [J103] = Jira description (source of truth). [V2] = `özet_Sprint6_Jira_Storyleri_v2.docx`, S6-4 and §6.4.
UNVERIFIED = Android behaviour not settled by code or an earlier device test; each item names where it is checked.

**Language.** KDoc/comments in Turkish, identifiers, log strings, this document and commits in English.

---

## 1. Scope

1. `DefaultRelayController` replaces `FakeRelayController` in `AppContainer`: it decides when the relay runs.
2. Signal sources that feed it: battery, Bluetooth, permissions, own SOS, app mode, app foreground. Nobody sends these
   events today.
3. Own SOS priority (K4): the victim broadcast waits, for a bounded time, until the relay is off the air.
4. `RelayLog` and `JsonlRelayLog`, schema §6.4.
5. Three fixes in the debug-only synthetic SOS generator from OSP-108 (§8). Owner decision 2026-12-20: they are part of
   this story, not a separate PR.

Out of scope: UI and consent text, charging-state handling, boot start, S6-10 analysis.

## 2. Decisions

| # | Topic | Decision |
|---|---|---|
| D1 | Battery 15–19 % when own SOS ends | Stay `Suspended(BATTERY_LOW)` until ≥ 20 % (AC-S6-4.3, T-4.10). Jira comment 10034 asks the team lead to confirm; no answer is recorded there. |
| D2 | K4 ordering | `BleSosBroadcaster` awaits the relay stop before a new session goes on air. Bounded and fail-open: the SOS always starts. |
| D3 | Mode not chosen yet | The mode is not persisted. Only `ModeChanged(RESCUER)` blocks the relay; an unknown mode does not. |
| D4 | Battery source | The relay reads `ACTION_BATTERY_CHANGED`, not `AndroidBatteryReader`. On the S24+, `dumpsys battery set level` did not reach `BATTERY_PROPERTY_CAPACITY` (OSP-88 device test, step 5a), so T-4.19 would resume at once. |
| D5 | Own SOS in the log | `relay_off{why:sos}`, then `resume{bat}`. §6.4 has no SOS reason for `suspend`. AC-S6-6.6 says "suspend ts": tell Cansu and Ömer Faruk. |
| D6 | Fatal radio error | The state table wins: the service stops and no notification is shown. `relay_notification_suspended` stays unused. |
| D7 | Refused background start | Retry when the app comes to the foreground or a later signal allows it. The remaining limit is documented (§5.4). |
| D8 | OSP-108 findings | Fixed in this story (§8). |

Jira typo: the two rows "Active, Enable with battery < 20 …" and "Active or Suspended, Enable with BT off …" mean
"**Off**, Enable …" ([V2] has it right).

## 3. Components

| File | Kind | Role |
|---|---|---|
| `relay/DefaultRelayController.kt` | new, pure | Single-writer actor; owns `state`, calls launcher, store and log |
| `relay/RelayDecider.kt` | new, pure | Function: facts → run, or blocked by a `SuspendReason` |
| `relay/RelayEnvironment.kt` | new, pure | Port: `batteryPct()`, `bluetoothOn()`, `permissionsGranted()`, `observe(listener): AutoCloseable` |
| `relay/RelayLog.kt` | new, pure | Interface, `NONE`, reason enums |
| `relay/RelayEventRecorder.kt` | new, pure | Engine events → counters, aggregation and log lines |
| `relay/system/JsonlRelayLog.kt` | new | Schema §6.4 through `LineWriter` |
| `relay/system/AndroidRelayEnvironment.kt` | new | Sticky battery reader, battery receiver, Bluetooth state source, permissions |
| `relay/RelayRunner.kt`, `RelayEngine.kt` | change (own) | `activeRun` and a synchronous event sink (§6.1) |
| `relay/RelayServiceLifecycle.kt`, `system/RelayService.kt` | change (own) | Sticky restart asks the controller (§5.3) |
| `sos/broadcast/BleSosBroadcaster.kt`, `sos/standby/StandbyModule.kt` | change (own) | Gate before a new SOS session (§5.1) |
| `sos/broadcast/JsonlBroadcastLogWriter.kt` | change (own) | `fileName` and `capacity` parameters; defaults unchanged |

`RelayPurityTest` is not changed: everything in `relay/` uses only types it already allows. That is why Android inputs
come through the `RelayEnvironment` port rather than `BatteryReader` or `ReadinessProbe` directly.

## 4. State machine

### 4.1 Actor
- One coroutine drains an unlimited channel on a single-threaded scope. `send()` only enqueues, so it never blocks.
- `launcher.stop()` suspends for up to about 2 s. Later events wait in order.
- Internal commands besides `RelayEvent`: `SosChanged`, `RunChanged`, `Poll`, `Foreground`, `CountersChanged`,
  `EngineFatal(runId, reason)`, `StartTimeout`, `RetryDue`, `Healthy(runId)`, `OwnSosGate(done)`,
  `ServiceRestarted(proceed)`. The first evaluation runs before the first command.
- SOS and run changes carry no value: the actor reads the current value of the flow, so a queued old value cannot win.
- `EngineFatal` carries the run id. A late event from a stopped run cannot suspend the next one.

### 4.2 Facts and reasons
Facts: `wanted` (enabled and consent), battery, Bluetooth, permissions, SOS state, rescuer mode, error latch.

- `RelayEvent`s update facts. The environment is re-read on `Init`, `Enable`, `Poll`, `Foreground` and `EngineFatal`.
- If several conditions fail, one reason is shown, in this order: `OWN_SOS`, `PERMISSION_MISSING`, `BLUETOOTH_OFF`,
  `BATTERY_UNKNOWN`/`BATTERY_LOW`, `ADVERTISER_ERROR`/`SCANNER_ERROR`. This matches the order in `RelaySettingsViewModel`.
- Battery rule, from `RelayBatteryPolicy`: while Starting or Active, suspend on `mustSuspend` (< 15 or unknown). In every
  other state, require ≥ 20. So after a Bluetooth or SOS pause the entry rule applies too.
- Bluetooth counts as on for `ON` and `UNKNOWN`. `TURNING_ON` counts as off; the `ON` broadcast follows.
- Permissions: `RelayPermissions.missing(...)` is empty, from `ReadinessProbe.snapshot()`. This includes the notification
  permission on API 33+, because the S6-5 screen already has a text for it.

### 4.3 Transitions

| From | Trigger | To | Side effect and log |
|---|---|---|---|
| Off | Enable, no valid consent | Off | none |
| Off | Enable, all conditions ok | Starting → Active | `launcher.start`; `relay_on` when the engine runs |
| Off | Enable, battery < 20 or unknown | Suspended(BATTERY_*) | no start; `suspend` |
| Off | Enable, other condition fails | Suspended(reason) | no start; no line (the table asks for none) |
| Starting, Active | battery < 15 or unknown, BT off, permission missing | Suspended(reason) | stop; `suspend` if it was Active |
| Starting, Active | Countdown or SosActive | Suspended(OWN_SOS) | stop; `relay_off{sos}` if it was Active |
| Suspended | all conditions ok | Starting → Active | start; `resume` when the engine runs |
| Suspended | another condition fails | Suspended(new reason) | no line (§6.4: `suspend` is Active → Suspended) |
| any | Disable | Off | stop; `enabled = false`; `relay_off{user}` |
| any | ConsentWithdrawn | Off | stop; `enabled = false`; `relay_off{consent_withdrawn}` |
| any | ModeChanged(RESCUER) | Off, `enabled` kept | stop; `relay_off{mode_change}` |
| Off (rescuer) | ModeChanged(VICTIM) | re-evaluate | as from Off |
| Active | engine fatal error | Suspended(*_ERROR) | stop; `suspend{adv_error / scan_error}`; retry in 60 s |
| Active | engine ended without our stop | Off, start pending | `relay_off{service_killed}`; retried as in §5.4 |

- A `relay_off` line is written only if the relay was Active or Suspended, so an `Off` relay logs nothing on Disable.
- On a fatal error Bluetooth and permission are re-read first. If one is missing, that is the reason (OSP-102 risk R7).
- **Error retry.** One automatic start 60 s after the first fatal error, if all conditions are ok. A second fatal error
  stays suspended until Enable or a Bluetooth off/on. A refused start does not use up the retry. The retry is
  available again after Enable, a Bluetooth off/on, or 10 minutes of running without a fatal error (Q1).
- **Starting timeout.** If the engine does not run within 10 s, the start counts as refused (§5.4) and the previous
  state is shown again.

### 4.4 Consent and persistence
- The store is read again immediately before **every** `launcher.start()`. No valid consent or `enabled = false` means no
  start. This one check carries AC-S6-4.1, T-4.2 and T-4.9. An unreadable store yields the defaults, so no start; the
  relay then stays off until the next Enable or process start, even if the switch was left on.
- `RelaySettingsViewModel` writes the store and then sends the event. The controller writes too, as Jira asks:
  Disable and ConsentWithdrawn write `false`, and Enable writes `true`. Without the last write, a fast off/on tap could
  end with the controller's late `false` overwriting the user's `true`.
- On Disable and ConsentWithdrawn the `false` is written while the engine stops, not after it (review M1). If the process
  dies during the stop, the relay stays off.
- The own SOS state is read once more after the store read, right before a start (review M2).
- `setEnabled(true)` throws without consent. That is caught and treated as "no consent".

## 5. Android integration

### 5.1 Own SOS gate (K4)
Two paths reach the broadcaster:

| Path | Time before the broadcast | What protects K4 |
|---|---|---|
| Shake or earthquake → Countdown → SosActive | 30–60 s | The controller sees `Countdown` and stops the relay |
| Manual SOS → SosActive | none: `StandbySosController` publishes the state, then calls `broadcaster.start` at once | The gate |

- `BleSosBroadcaster` gets `beforeSession: suspend () -> Unit = {}`, called in `onStart` before `beginSession`. Updates,
  heartbeats and retries of the same SOS do not call it.
- `AppContainer` passes `{ relayController.yieldToOwnSos() }`. It sends `OwnSosGate` and waits until the actor has
  stopped the relay. It returns at once if the relay is not running.
- **Fail-open:** the broadcaster wraps the call in a 3 s timeout and catches everything except its own cancellation. The
  10 s wake lock it already holds covers the wait. Worst case for a manual SOS is 3 s, inside the 5 s of AC-01.
- The gate reads `sosController.state.value`, so it does not depend on when the state collector runs.

### 5.2 Wiring
- `relayController` is created lazily. `MainActivity.onCreate`, `VictimSosService` and `RelayService` (sticky restart)
  touch it; creation sends `Init`. It is not created in the `AppContainer` constructor: `ClockChangeReceiver` also
  builds the container in the background, where a start would be refused.
- Mode: `MainActivity` collects `modeViewModel.state` and sends `ModeChanged` for `InMode(mode)`. `ChooseMode` sends
  nothing, so after Rescuer the relay stays off until Victim is chosen.
- Foreground: the existing `isForeground` flow in `AppContainer` sends `Foreground`.
- The battery and Bluetooth receivers and the poll (`batteryPollMs`) run only while `wanted` is true. Battery broadcasts
  are forwarded only when the percentage changes.
- `RelaySettingsViewModel` gets the same battery reader. Otherwise the screen and the controller would disagree under
  `dumpsys`, and "enable at 19 % is refused with a message" (AC-S6-6.4) could not be tested.

### 5.3 Sticky restart
- Today a null intent stops the service, because nobody has asked for it in the new process.
- New: `RelayServiceLifecycle` returns `ASK_CONTROLLER`. The service asks `controller.onServiceRestarted()`. If every
  condition holds, the runner is marked wanted and the service enters the foreground and attaches. Otherwise it stops.
- The controller marks the runner wanted itself (`RelayServiceLauncher.adoptRestartedService()`), in the same actor step
  as its decision. If the service did it after the answer, an own SOS starting in between could stop the relay first and
  the engine would then start during the victim broadcast (K4).
- No `startForegroundService` call is involved, so there is no five-second contract to miss.
- The previous process could not log its own death, so `relay_off{service_killed}` is written here, before `relay_on`.
  Its `ts` is the restart time, not the kill time. S6-10 must know this.
- UNVERIFIED for `RelayService`: `startForeground` after a sticky restart in the background. It worked for
  `VictimSosService` (OSP-87 device test, step 6). Checked in §9.2.

### 5.4 Background start limits (D7)
- Android 12+ can refuse a foreground-service start from the background. `launcher.start()` then returns false. The
  state does not change, and the start is retried on `Foreground` and on later signals.
- UNVERIFIED: whether the battery exemption or a running `VictimSosService` allows the start. Checked in §9.2.
- While suspended the relay has no service. If standby is off too, Android may freeze or kill the process. Resume then
  happens when the app is next opened. This is a known limit and goes into the report.

## 6. Relay log

### 6.1 Runner changes
- `RelayEngine.config` becomes readable and `RelayRunner` exposes `activeRun: StateFlow<ActiveRun?>` with a run id and
  config. Since OSP-108 the config is built per run, and `experimentHooks.relayConfig()` can already differ from the one
  the engine uses. `relay_on.cfg` therefore comes from `activeRun`.
- `RelayRunner` takes a synchronous `onEvent(runId, event)` sink. The existing `events` flow drops the oldest entries when
  its collector is slow, which would make counts wrong. With the sink, `stop()` returns only after the last event is
  recorded, so duplicates can be flushed before the off line.

### 6.2 Lines
Keys in §6.4 order after `v, ts, el, ev`. Unknown values are omitted, as in `broadcast_log`.

| `ev` | Source | Keys |
|---|---|---|
| `relay_on` | controller | `bat`, `cfg{hl,rt,tw,jmin,jmax,ri,sm}` |
| `relay_off` | controller | `why` |
| `suspend`, `resume` | controller | `why`, `bat` / `bat` |
| `rx` fwd | `Forwarded` | `sid,seq,seg,hop,ttl,rssi,act` |
| `rx` drop | `Dropped` | the same plus `why`: `ttl`, `hop_limit`, `rate`, `stale`, `queue_full` |
| `rx` drop, aggregated | `Dropped` without a header | `act,why,n`: `parse:<RejectReason>`, `internal_error` |
| `rx` drop, filter | `EXP_FILTER` | `sid,seq,seg,hop,act,why,n`, once per key and hop per 60 s |
| `dup` | `Duplicate` | `sid,seq,seg,n,hops` |
| `cycle`, `tx`, `replaced` | same names | as in §6.4 |

- Drop reasons use an explicit mapping. Lowercasing the enum would give `ttl_exhausted` instead of `ttl`.
- The `exp_filter` and `internal_error` lines extend §6.4. The filter runs before dedup, so one line per frame could push
  useful data out of the 1 MiB file. It occurs only in debug experiments. S6-10 must accept both.
- Aggregates are flushed every 60 s while a run is active, and on every stop. In deep sleep a window can be longer; `n`
  stays correct.
- Writer: `relay_log.jsonl`, rotation at 1 MiB, queue of 2 048 lines, because a flush can write one line per key.
- Privacy: engine events carry no body bytes, and `RelayLog` has no parameter for them (T-4.15).

- Notes for S6-10 (review M4 to M6):
  - `resume` carries no `cfg`. After replacing `experiment_config.json`, switch the relay off and on, so that a new
    `relay_on` records the settings in use.
  - Enable at 19 % and later 20 % gives `suspend`, then `relay_on` (not `resume`), because the relay had not been on yet.
  - `service_killed` can be missing after a kill, for example when the user reopens the app or `VictimSosService` comes
    back first. A `relay_on` with no `relay_off` before it means the previous process died.

### 6.3 Counters
`Active(forwardedCycles, duplicates, dropped)` counts `CycleStarted`, `Duplicate` and `Dropped`. The state is updated at
most once per second, and only after an event. Counters reset at `relay_on` and continue across `resume`.

## 7. Teammate-owned code (approved 2026-12-20, Q3: only these lines)

| File | Change |
|---|---|
| `AppContainer.kt`, OSP-104 block | `FakeRelayController()` → the real controller; battery reader passed to `newRelaySettingsViewModel` |
| `AppContainer.kt`, OSP-87/91 block | One argument to `StandbyModule.createController` |
| `VictimSosService.kt` (mostly Eren's) | One line that creates the relay controller (§5.2) |
| `MainActivity.kt` | One call to create the relay controller, one collector for the mode |
| `src/debug/.../experiment/` (OSP-108) | §8 |

`FakeRelayController` stays for previews and tests. No manifest or `strings_relay.xml` change.

## 8. Synthetic generator fixes (debug only)

| # | Problem (PR #23 review) | Fix |
|---|---|---|
| G1 | No wake lock: after a CPU sleep, missed seqs are sent in one burst and logged as aired | Partial wake lock for `durationMin` + 60 s, released in `finally`. Overdue ticks are skipped: the next `setData` carries the seq that is current by the clock. |
| G2 | Failures are counted but not shown; a run with Bluetooth off ends as "Completed" | The failure count is shown while running. The run ends as `Aborted` after 3 consecutive failures or when Bluetooth goes off. |
| G3 | The generator keeps running when own SOS or the relay starts | The service collects `sosController.state` and `relayRunner.running` and ends the run as `Aborted` |

- Late start (Q4): the run waits up to 2 s for `onStarted`. An error or no answer ends it as `StartFailed` at once, and
  a later answer is not logged. The seq of the `stop` line is then 0, because nothing went on air.
- "Failure" means `setData` returned an error or `onDataSet` reported one. One success resets the count of three.
- The log schema and normal timing do not change, so T-9.1 and T-9.2 must pass unmodified.
- `Aborted` still writes the `stop` lines. A skipped seq has no `update` line, which is right: it never went on air.
- New texts go to `src/debug/res/values/strings_debug.xml`.

## 9. Tests

### 9.1 JVM
- `DefaultRelayControllerTest`: T-4.1 to T-4.13 and T-4.18, with virtual time and the fakes named in Jira.
- `JsonlRelayLogTest`: T-4.14 to T-4.16. `RelayEventRecorderTest`: T-4.17, reason mapping, filter aggregation.
- Additional cases:

| Case | Expectation |
|---|---|
| Manual SOS from Standby with the relay active, real `BleSosBroadcaster` | Relay stop is recorded before the victim `start` |
| Relay stop never returns | The victim broadcast starts after 3 s |
| Fatal event from a stopped run arrives after a resume | Ignored |
| Fast Disable then Enable | Store ends with `enabled = true`, relay runs |
| Start refused, then foreground | One new start |
| Fatal error while Bluetooth is off | `BLUETOOTH_OFF`, not `ADVERTISER_ERROR` |
| Sticky restart with and without consent | Runs / stops without entering the foreground |

- Generator: a clock jump gives no burst; 3 failures, Bluetooth off, SOS start and relay start each give `Aborted`.
- The full debug and release unit test suites and lint run before the PR. CI runs only the debug tests.

### 9.2 Phone (S24+)
1. T-4.19 as in Jira, with the log excerpt. Also compare `relay_off{sos}` with the `broadcast_log` `on_air` time.
2. Manual SOS without a countdown while relaying.
3. Bluetooth off and on; notification shade checked for leftovers.
4. Kill the process while relaying: sticky restart, `service_killed`, `relay_on`.
5. Resume from the background at 20 %: with and without the battery exemption, with standby on and off (§5.4).
6. Generator: 10 minutes unplugged with the screen off; `update` lines evenly spaced.

T-4.19 changes the battery display with `dumpsys` and needs the phone, so it runs only after the owner's OK.

## 10. Questions for the story owner

All recommendations approved 2026-12-20, including the text of the Q5 Jira comment.

| # | Question | Recommendation |
|---|---|---|
| Q1 | When is the one error retry available again, besides Enable and Bluetooth off/on? Jira does not say. A single early error would otherwise leave no retry hours later. | Also after 10 minutes of running without a fatal error |
| Q2 | `RelayDebugReceiver` (OSP-102, adb start) bypasses consent and the new controller. | Remove it; the screen now does the job. Update `docs/osp-102-phone-test.md`. |
| Q3 | Approve the lines in teammates' files (§7)? | Yes; tell Cansu about §8 |
| Q4 | The generator also notices a failed start late (review finding 4, minor). | Fix it with G2: wait up to 2 s for `onStarted` |
| Q5 | `relay_off{sos}`, `service_killed` timing and the aggregated lines affect S6-6 and S6-10. | Post one Jira comment on OSP-103 after the owner approves its text |

## 11. Checkpoints

| Step | Content |
|---|---|
| 103.1 | `RelayLog`, recorder, `JsonlRelayLog`, writer parameters, runner changes; T-4.14 to T-4.17 |
| 103.2 | Decider and controller with fakes; T-4.1 to T-4.13, T-4.18 |
| 103.3 | Android environment, SOS gate, sticky restart, wiring |
| 103.4 | Generator fixes |
| 103.5 | Independent review, phone test, report, PR |
