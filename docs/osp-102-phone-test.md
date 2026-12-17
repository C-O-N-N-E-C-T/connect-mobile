# OSP-102 phone tests (T-3.13, T-3.14)

Design: `docs/osp-102-design.md` §7.3, §7.4. Debug build only.

## Relay trigger (debug builds)
The app must be in the foreground when starting (Android 12+ may refuse a background FGS start).
```
adb shell am broadcast -a com.connect.mobile.debug.RELAY_START -n com.connect.mobile/.relay.debug.RelayDebugReceiver
adb shell am broadcast -a com.connect.mobile.debug.RELAY_STOP -n com.connect.mobile/.relay.debug.RelayDebugReceiver
adb logcat -s CONNECT | grep "relay "
```
`am broadcast` prints `data="started=true|false"` or `data="stopped=true"`. Notification 9103 ("Relaying SOS
signals") must appear after start and disappear after stop.

## T-3.13 (one phone)
```
timeout 1500 ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.connect.mobile.relay.system.RelayServiceTest
```
Evidence: test result + a screenshot of the shade with notification 9103 (for the PR).
`connectedDebugAndroidTest` uninstalls the app after the run (its data is lost). To keep the app installed, use
`./gradlew installDebug installDebugAndroidTest` and then:
```
adb shell am instrument -w -r --user 0 -e class com.connect.mobile.relay.system.RelayServiceTest com.connect.mobile.test/androidx.test.runner.AndroidJUnitRunner
```

### Result 2026-12-17 (Samsung S24+ SM-S926B, Android 16, debug build of OSP-102)
- `RelayServiceTest`: OK (2 tests), after a test-only fix (the test built AppContainer off the main thread).
- adb trigger with the app in the foreground: `started=true`; notification 9103 on channel `relay_service`
  (importance 2, FOREGROUND_SERVICE) shown as "SOS sinyalleri aktarılıyor"; `stopped=true` → service gone and the
  notification removed from the active list.
- Screenshot (cropped to the relay notification) kept outside the repo for the PR.

## T-3.14 (three phones, run later with the teammates)
Procedure: design doc §7.4 steps 1–6. Results and evidence are recorded here after the session.

### Re-check after the review fixes (2026-12-17, S24+, commit 195cd7d)
- `RelayServiceTest`: OK (2 tests).
- R1 (RELAY_START immediately followed by RELAY_STOP, 3 runs): `started=true` / `stopped=true` each time; no crash,
  no "did not then call startForeground"; afterwards no active 9103 notification and no RelayService.
- R2 (relay running, then RELAY_STOP immediately followed by RELAY_START): service and notification 9103 still active
  8 s later (the start is not lost); a final RELAY_STOP removes both. No FATAL/ANR in logcat for the whole session.
