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

## T-3.14 (three phones, run later with the teammates)
Procedure: design doc §7.4 steps 1–6. Results and evidence are recorded here after the session.
