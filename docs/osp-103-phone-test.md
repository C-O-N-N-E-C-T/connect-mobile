# OSP-103 phone tests (T-4.19 and design §9.2)

Design: `docs/osp-103-design.md` §9.2. Run on 2026-12-20 (local time, UTC+3) on one Samsung S24+ (SM-S926B,
Android 17 / API 37, build `CP2A.260605.016.S926BXXSJEZK1`), debug build of the
`OSP-103` working tree just before its first commit. No battery exemption. The phone was charging; battery levels were set with `adb shell dumpsys battery set level N` and reset afterwards.
The relay was switched on through the consent screen.

| # | Test | Result |
|---|---|---|
| 1 | T-4.19 battery and SOS | PASS |
| 2 | Manual SOS and countdown while relaying | PASS |
| 3 | Bluetooth off and on | PASS |
| 4 | Resume from the background at 20 % | Standby on: PASS. Standby off: does not resume (known limit, §5.4). Battery exemption: not run |
| 5 | Generator, 10 minutes, screen off | PASS, with the charger simulated as unplugged |

Not covered here: the process-kill step (design §9.2, item 4), real `rx` / `cycle` / `tx` lines (needs a second phone
sending SOS), revoking the Bluetooth permission, rescuer mode.

## 1. T-4.19
36 % on → 19 % active → 15 % active → 14 % suspended, service and notification 9103 gone → 19 % still suspended →
20 % active again → reset → manual SOS.
```
{"v":1,"ts":"2026-12-19T22:42:14.305Z","el":363246373,"ev":"relay_on","bat":36,"cfg":{"hl":5,"rt":3,"tw":2000,"jmin":100,"jmax":1000,"ri":5000,"sm":"BALANCED"}}
{"v":1,"ts":"2026-12-19T22:42:33.497Z","el":363265567,"ev":"suspend","why":"battery_low","bat":14}
{"v":1,"ts":"2026-12-19T22:42:47.457Z","el":363279526,"ev":"resume","bat":20}
{"v":1,"ts":"2026-12-19T22:43:20.109Z","el":363312178,"ev":"relay_off","why":"sos"}
{"v":1,"ts":"2026-12-19T22:43:33.886Z","el":363325954,"ev":"resume","bat":37}
```
`broadcast_log.jsonl` of the same SOS:
```
{"v":1,"ts":"2026-12-19T22:43:20.136Z","el":363312204,"ev":"start","sid":3766983858,"seq":0,"ph":"LOW_LATENCY","iv":100,"bat":37}
{"v":1,"ts":"2026-12-19T22:43:20.194Z","el":363312263,"ev":"on_air","sid":3766983858,"seq":0,"ph":"LOW_LATENCY","iv":100,"tx":1}
```
K4: `relay_off{sos}` is 26 ms before the broadcaster's `start` and 85 ms before `on_air` (`el`). The relay had nothing
to send, so the wait for a running relay advertisement to stop was not exercised.

## 2. Countdown
The debug trigger (Standby → Countdown) gave `relay_off{sos}` at once; "İyiyim" gave `resume`. Nothing was broadcast.
After the manual SOS ended, the relay resumed about 0.1 s after the `stop` line.

## 3. Bluetooth
Off: `suspend{bt_off}`, service and notification 9103 gone. On: `resume` without opening the relay screen.

## 4. Resume from the background
- Standby on: `suspend` at 14 %, `resume` at 20 % 25 s later. The system allowed the start with `PROC_STATE_FGS`, that
  is, because `VictimSosService` was running.
- Standby off: after the suspend the app has no service. The process was frozen 70 s later, and 20 % did not resume the
  relay. Opening the app did.

## 5. Generator
- Start while the relay is active: refused.
- Bluetooth off while running: "Stopped early: Bluetooth was turned off."
- Own countdown while running: "Stopped early: this phone's SOS started."
- 10 minutes at 6/min with the screen off: 1 `start`, 1 `on_air`, 59 `update`, 1 `stop`; run 600 041 ms. Gaps between
  updates were 9 981 to 10 021 ms, with no burst. The wake lock was held for the run and released at the end.
  The cable stayed in and `dumpsys battery unplug` only told Android that it was not charging, so a phone that is really
  unplugged (deeper CPU sleep) is not proven by this run.

## Other checks
- Consent given but switch off: no service, no log file.
- Switch off: `relay_off{user}`. Consent withdrawn while relaying: `relay_off{consent_withdrawn}`; service and
  notification gone.
