# OSP-86 Work Report / Çalışma Raporu

Jira story OSP-86 (Sprint 5 card #3, FR-V-04, epic E1): victim readiness checklist screen and standby
gate. Repository: `connect-mobile`, branch `OSP-86`. Date: 2026-11-30. Design:
[osp-86-design.md](osp-86-design.md) (decisions in §9 are binding).

**Status: DRAFT.** The code is complete and the full build passes. The physical-device results
(§6.3 of the design) and the K8 device data are not filled in yet (sections 6 and 7).

[English](#english) · [Türkçe](#türkçe)

---

## English

### 1. Summary
Victim mode now has a readiness checklist with ten items: Bluetooth permissions, Bluetooth radio,
location (API 26–30 only), notifications, earthquake-alert (notification listener) access, full-screen
alerts, battery optimization, BLE broadcast support, app hibernation and microphone (deferred to E7).
Each row shows its own status (Ready / Missing / Warning / Not needed / Unknown / Later), says whether it
is "Required for standby" or "Recommended", and has one button that opens the right system dialog or
settings page. Below the rows there are manufacturer battery tips (Samsung, Xiaomi/Redmi/POCO, generic)
and a copyable device-info block for K8.

The victim home screen has new buttons: "Start standby" (Off), "Stop standby" (Standby) and "Readiness
checklist" (both). "Start standby" goes through a pure, JVM-tested gate (`StandbyGate`). If a required
item is missing, the checklist opens with a red "Standby could not start" banner. If not, it sends
`SosEvent.StartStandby` to the current `SosController` (still `FakeSosController`). OSP-87 uses the
same gate with `GatePurpose.SERVICE_START` before `startForeground`.

### 2. Gate rules (design §3.3, decisions 1–3)
| Item | Blocks `USER_START` | Blocks `SERVICE_START` |
|---|---|---|
| Bluetooth permissions missing (API 31+: ADVERTISE + SCAN + CONNECT) | Yes | Yes |
| Bluetooth radio off / turning on / turning off | Yes | No |
| Notifications off, or the `sos_alerts` channel muted (importance NONE; decision D1) | Yes | No |
| BLE advertiser `UNSUPPORTED` (no adapter, no LE feature, or radio on and advertiser `null`) | Yes | No |
| Advertiser `UNCERTAIN` (multi-advertisement false) or `UNKNOWN` (radio not on, or not readable) | No | No |
| Any value that could not be read (`UNKNOWN`), notifications included | No | No |
| Location (API 26–30 real item; 31+ Not needed), listener, full-screen intent, battery, hibernation, microphone | No | No |

The rule lives only in `ReadinessEvaluator` (the `blocks` field). The gate and the "Required" label both
read it. A test (`requiredLabelMatchesTheBlockingRule`) checks over many fact combinations that every
blocking item is labelled "Required" and every "Required" item can block.

### 3. Changed files
New:
- `readiness/{ReadinessFacts, ReadinessModel, ReadinessPermissions, ReadinessEvaluator, StandbyGate, ManufacturerTips, ReadinessProbe, StandbyReadiness}.kt`. This package is pure Kotlin.
- `readiness/system/AndroidReadinessProbe.kt`, the only Android reader. Every call in it is guarded.
- `ui/readiness/{ReadinessViewModel, ReadinessScreen, SettingsLauncher, StandbyControls}.kt`
- `ui/victim/VictimRoute.kt`
- 7 unit-test files and one androidTest (`ui/victim/VictimRouteTest.kt`).

Filled in: `res/values{,-tr}/strings_readiness.xml`, 63 strings each.

Changed shared or other people's files:

| File | Lines | Change |
|---|---|---|
| `AppContainer.kt` | +9 | `readinessProbe`, `standbyReadiness`, `newReadinessViewModel()` |
| `MainActivity.kt` | +9 / −3 | victim lambda: `ReadinessViewModel` added, `VictimSosRoute` replaced by `VictimRoute` |
| `ui/sos/VictimSosRoute.kt` (Cansu, OSP-92) | +3 | `standbyControls` slot parameter and pass-through |
| `ui/victim/VictimHomeScreen.kt` (Cansu, OSP-92) | +3 | the same slot, drawn after `victim_hold_hint` |

Not changed: the manifest, the version catalog, the Gradle files, `AppRoot`, `SosViewModel`,
`strings_sos.xml` (`victim_home_placeholder` is a coordination item, decision 4) and
`DebugSosTriggerButton`.

### 4. Verification
- `./gradlew assembleDebug assembleDebugAndroidTest assembleRelease testDebugUnitTest lintDebug`:
  **BUILD SUCCESSFUL, 415 unit tests, 0 failures**. That is 75 new tests:
  - `ReadinessEvaluatorTest`: 39
  - `StandbyGateTest`: 12
  - `ManufacturerTipsTest`: 4
  - `ReadinessPurityTest`: 2
  - `ReadinessStringsParityTest`: 4
  - `ReadinessViewModelTest`: 14

  `ManifestComponentsTest` and `SosViewModelTest` pass unchanged. `SosScreensTest` (androidTest)
  compiles unchanged.
- Lint: 0 errors, 25 warnings, none in OSP-86 code. The 25 are older warnings: dependency versions,
  launcher icon, `ObsoleteSdkInt` for mipmap-v26, `PluralsCandidate` in `strings.xml`, one
  `ModifierParameter` in `ConnectBrand.kt`, and 8 unused OSP-92 strings.
- androidTest `VictimRouteTest` (2 tests, review finding M1): with the checklist open in Standby, a
  countdown (`FakeSosController.forceState`) shows the "Are you OK?" prompt and removes the checklist;
  "I am safe" returns to the home screen, not the checklist. An active SOS also replaces the checklist.
  It compiles (`assembleDebugAndroidTest`); it has **not been run yet** (needs an emulator or phone).
- No Robolectric. The probe and the rest of the UI have no automated tests; they are covered by the
  device list in design §6.3.

### 5. Deviations and choices the design left open
1. **Unreadable values never block.** Every hardware or settings fact is nullable: notifications, the
   SOS channel, listener, full-screen intent, battery, LE feature, advertiser and multi-advertisement. A
   failed read becomes `UNKNOWN`, which never blocks. This includes notifications (review L6): if
   `areNotificationsEnabled()` throws, the row is `UNKNOWN` with an "Open settings" button, so a ROM that
   throws there cannot lock the user out of standby with no remedy. The other choice, blocking, would
   protect against a silent countdown only on such a ROM, and the user could do nothing about it. If the
   radio state cannot be read, the radio row is `UNKNOWN` with a "Bluetooth settings" button. Permission
   reads that fail still count as not granted (MISSING), as the design says.
2. **Advertiser.**
   - Multi-advertisement unreadable while the radio is on counts as `false`: `UNCERTAIN`, a soft warning.
   - An unreadable advertiser object, LE feature or radio state gives `UNKNOWN` with the text "Could not
     be checked on this phone" (review L5). "Turn on Bluetooth to check" is used only when the radio is
     off or turning on/off.
   - Race (review L2): if the advertiser reads `null` or multi-advertisement reads `false`, the probe
     re-reads the radio state. If the radio is no longer on, the result is `UNKNOWN`, not a blocking
     `UNSUPPORTED`.
3. **Hibernation read timeout.** `ReadinessViewModel` waits at most 10 s for
   `unusedAppRestrictions()`. On API 26–29 it binds to the Play backport service. After a timeout the
   read is abandoned and the last known value is kept (review L1). Before the first value arrives the
   row is `UNKNOWN`. An `UNKNOWN` hibernation row has no button.
4. **Red banner lifetime.** `blockedBy` is set when "Start standby" is refused. Each refresh replaces it
   with the items blocking at that moment (it can grow or shrink, review N3), and it disappears when none
   is left. It is cleared when the checklist is closed (Back button or system back), when an SOS
   countdown takes over, or after a successful start.
5. **"Start standby" at the bottom of the checklist.** It is shown only when the SOS state is Off and
   the gate allows. On success it returns to the home screen, which then shows "Stop standby".
6. **Listener "restricted settings" hint.** It is shown only while the listener row is Missing.
7. **`ReadinessPurityTest` is stricter than the design.** Like `ProtocolPurityTest`, it also forbids
   `R` and app imports outside `readiness.*` in the pure root. `system/` is excluded.
8. **The hibernation status mapping** goes through `HibernationFact.fromConstant`, a pure mapping of
   0–5. The test checks it against the real `UnusedAppRestrictionsConstants`, whose values were
   confirmed from the core 1.19.1 bytecode.
9. **No-crash handling outside the settings launcher.** If `permissionLauncher.launch` throws
   `ActivityNotFoundException`, the screen shows "Settings could not be opened". That banner is cleared
   on the next resume (review N4). Receiver registration is wrapped too: if it fails, the screen relies
   on the `onResume` refresh alone.
10. **Muted SOS alert channel (user decision D1, 2026-11-30).**
    - If the `sos_alerts` channel exists and its importance is `IMPORTANCE_NONE`, the notifications row
      is Missing ("SOS alerts are turned off…") and blocks `USER_START`. `SERVICE_START` is unchanged.
    - A channel that does not exist yet is not muted. An unreadable channel counts as not muted
      (deviation 1).
    - The button opens the channel's own settings page, then app notification settings, then app details.
    - The channel id is duplicated in `ReadinessPermissions.SOS_ALERT_CHANNEL_ID`, so the pure package
      does not import `ui/sos`. A test checks it equals `SosAlertNotifier.CHANNEL_ID`.
    - The probe adds the fact `sosAlertChannelBlocked: Boolean?`.
11. **Neutral row titles (review N7).** These titles differ from the design §5 table, so TalkBack no
    longer reads "Bluetooth is on: Missing":

    | Row | EN | TR |
    |---|---|---|
    | Bluetooth radio | Bluetooth | Bluetooth |
    | Battery | Battery optimization | Pil optimizasyonu |
    | Hibernation | Pause app if unused | Kullanılmıyorsa duraklat |

    Two strings were added: `readiness_notifications_sos_channel_off` and
    `readiness_advertiser_unreadable`.
12. **Review fixes in navigation and actions.**
    - "Stop standby" sends `StopStandby` only if the SOS state is still Standby (review L4), so a
      countdown that starts in the same frame is not cancelled silently.
    - "Readiness checklist" sets the open flag only while the SOS state is Off or Standby, and the flag is
      reset both when SOS leaves Off/Standby and when it returns (review L3). After "I am safe", the home
      screen shows, not the checklist.
13. **`ReadinessPurityTest` also checks code lines (review N1).** It catches fully-qualified
    `android.*`, `androidx.*` and `com.connect.mobile.R` uses. Comments and string constants, such as the
    permission names, are allowed.

### 6. Physical-device results (design §6.3): to be filled by the orchestrator
Run on 2026-11-30, debug build bd33136 installed as an update (app data kept), Samsung Galaxy S24+
(SM-S926B), Android 16 / API 36, One UI, Turkish locale. Short tour agreed with the user; no app crash
in logcat (AndroidRuntime) during the whole session.

| # | Step | Device / API | Result | Notes |
|---|---|---|---|---|
| 0 (12a) | androidTest `VictimRouteTest` | SM-S926B / 36 | PASS (2/2) | Run with `am instrument`; needs the screen unlocked |
| 1 | "Start standby" without BT permission | SM-S926B / 36 | PASS | No crash; checklist with red banner, BT permission Missing |
| 2 | BT "Allow" | SM-S926B / 36 | PASS | Single "Nearby devices" dialog; row Ready on return |
| 4 | BT off/on from quick panel while the list is open | SM-S926B / 36 | PASS | Live update via `RECEIVER_NOT_EXPORTED` receiver confirmed; no UNSUPPORTED flash noticed |
| 8 | Battery optimization | SM-S926B / 36 | PASS | System "ignore optimizations" dialog; Ready |
| 12 | All required ready → Start / Stop standby | SM-S926B / 36 | PASS | Notifications allowed first (decision 1); Standby → Off |
| 13 (D1) | Mute only "SOS alerts" | SM-S926B / 36 | NOT TESTABLE YET | The `sos_alerts` channel does not exist: `SosAlertNotifier.show()` has no caller on main (the OSP-87 service will call it), so Samsung shows no category. D1 is covered by unit tests; re-test in OSP-87 |
| 3, 5, 6, 7, 9, 10, 11, 13 (old), 14 | — | — | Not run | Short tour; covered by unit tests only. Step 9a (API 26–30 location) needs an emulator (none installed) |

Other notes: Cansu's `SosScreensTest` (not touched by OSP-86) fails 6/6 on this phone; it asserts English
texts ("SOS is active") while the phone is Turkish. Left as is by the user's decision.

Open points to watch on the device:
- Step 4 / design §8: does `ACTION_STATE_CHANGED` reach the `RECEIVER_NOT_EXPORTED` receiver? Is
  `UNSUPPORTED` shown briefly right after the radio turns on?
- Step 12a: the debug countdown trigger (`DebugSosTriggerButton`) is on the home screen only, so this
  step cannot be done by hand with the checklist open. It is covered by the androidTest `VictimRouteTest`
  instead; run it on the device with
  `./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.connect.mobile.ui.victim.VictimRouteTest`.
- D1: mute only the "SOS alerts" category in the app's notification settings. The SOS alert channel is
  created on the first alert, so this needs one alert first, for example with the debug trigger. Then
  "Start standby" should be refused, and the row's button should open that category's page.
- Real Samsung / Xiaomi menu names (step 10). Restricted-settings behaviour for a sideloaded APK (step 6).

### 7. K8 device data: to be filled by the orchestrator
| Manufacturer / model | Android (API) | Multiple advertisement | Extended advertising | LE advertiser |
|---|---|---|---|---|
| samsung SM-S926B (Galaxy S24+, Eren) | 16 (36) | Yes | Yes | Yes |
| Ömer Faruk's phone | — | — | — | — (pending) |

Read from the app's "Device info" section (Bluetooth on). The 10-minute nRF Connect screen-on/off test of
decision K8 was not done.

---

## Türkçe

### 1. Özet
Afetzede modunda artık on maddelik bir hazırlık kontrol listesi var: BT izinleri, BT radyosu, konum
(yalnızca API 26–30), bildirimler, deprem uyarısı erişimi, tam ekran uyarı, pil optimizasyonu, BLE yayın
desteği, hibernation ve mikrofon (E7'ye ertelendi). Her satır kendi durumunu gösterir, "Nöbet için
gerekli" ya da "Önerilir" diye işaretlenir ve tek dokunuşla doğru sistem diyaloğunu ya da ayarını açar.
Listenin altında üretici pil ipuçları ve K8 için kopyalanabilir cihaz bilgisi var.

Ana ekranda yeni düğmeler var: "Nöbeti başlat" (Off), "Nöbeti durdur" (Standby) ve "Hazırlık kontrol
listesi". Başlatma saf `StandbyGate` kapısından geçer. Gerekli bir madde eksikse liste kırmızı bantla
açılır. Eksik yoksa `FakeSosController`'a `StartStandby` gönderilir. OSP-87 aynı kapıyı `SERVICE_START`
ile kullanır.

### 2. Doğrulama
Tam derleme (debug, androidTest, release, birim testleri, lint) başarılı. **415 birim testi geçti, 0
hata** (75'i yeni). Lint: 0 hata. OSP-86 kodunda bulgu yok; kalan 25 uyarı eski. `VictimRouteTest`
androidTest'i (liste geri sayıma ve aktif SOS'a yer verir; "İyiyim" ana ekrana döner) derleniyor, cihazda
henüz çalıştırılmadı.

### 3. Sapmalar
İngilizce bölüm 5'teki 13 madde. Madde 10, kullanıcının 2026-11-30 tarihli D1 kararıdır: SOS uyarı
kanalı kapatılmışsa bildirimler Eksik sayılır ve nöbet başlatılamaz. Madde 11'de üç satır başlığı nötr
adlarla değiştirildi. Diğerleri tasarımın açık bıraktığı noktalar ve bağımsız inceleme düzeltmeleridir.
Özetle:
- okunamayan değer (bildirimler dahil) UNKNOWN olur ve hiçbir zaman engellemez;
- hibernation okuması 10 sn'de bırakılır ve son değer korunur;
- kırmızı bant o anki engelleyicileri gösterir, liste kapanınca silinir;
- "Nöbeti durdur" yalnızca Standby'da gönderir;
- "İyiyim"den sonra ana ekran açılır.

### 4. Cihaz sonuçları ve K8 verisi
İngilizce bölüm 6 ve 7. Orkestratör dolduracak.
