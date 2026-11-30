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
| Notifications off | Yes | No |
| BLE advertiser `UNSUPPORTED` (no adapter, no LE feature, or radio on and advertiser `null`) | Yes | No |
| Advertiser `UNCERTAIN` (multi-advertisement false) or `UNKNOWN` (radio not on) | No | No |
| Location (API 26–30 real item; 31+ Not needed), listener, full-screen intent, battery, hibernation, microphone | No | No |

The rule lives only in `ReadinessEvaluator` (the `blocks` field). The gate and the "Required" label both
read it.

### 3. Changed files
New:
- `readiness/{ReadinessFacts, ReadinessModel, ReadinessPermissions, ReadinessEvaluator, StandbyGate, ManufacturerTips, ReadinessProbe, StandbyReadiness}.kt`. This package is pure Kotlin.
- `readiness/system/AndroidReadinessProbe.kt`, the only Android reader. Every call in it is guarded.
- `ui/readiness/{ReadinessViewModel, ReadinessScreen, SettingsLauncher, StandbyControls}.kt`
- `ui/victim/VictimRoute.kt`
- 7 test files.

Filled in: `res/values{,-tr}/strings_readiness.xml`, 64 strings each.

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
  **BUILD SUCCESSFUL, 403 unit tests, 0 failures**. That is 63 new tests:
  - `ReadinessEvaluatorTest`: 32
  - `StandbyGateTest`: 10
  - `ManufacturerTipsTest`: 4
  - `ReadinessPurityTest`: 1
  - `ReadinessStringsParityTest`: 4
  - `ReadinessViewModelTest`: 12

  `ManifestComponentsTest` and `SosViewModelTest` pass unchanged. `SosScreensTest` (androidTest)
  compiles unchanged.
- Lint: 0 errors, 25 warnings, none in OSP-86 code. The 25 are older warnings: dependency versions,
  launcher icon, `ObsoleteSdkInt` for mipmap-v26, `PluralsCandidate` in `strings.xml`, one
  `ModifierParameter` in `ConnectBrand.kt`, and 8 unused OSP-92 strings.
- No Robolectric. The UI and the probe have no automated tests; they are covered by the device list in
  design §6.3.

### 5. Deviations and choices the design left open
1. **Unreadable values.** The listener, full-screen intent, battery, advertiser, multi-advertisement and
   LE feature facts are nullable. A failed read becomes `UNKNOWN`, which never blocks. If the radio state
   cannot be read, the radio row is `UNKNOWN` with a "Bluetooth settings" action. Permission reads that
   fail count as not granted (MISSING), as the design says.
2. **Multi-advertisement unreadable while the radio is on** is treated like `false`: `UNCERTAIN`, a soft
   warning that does not block. An unreadable advertiser object gives `UNKNOWN`.
3. **Hibernation read timeout.** `ReadinessViewModel` waits at most 10 s for
   `unusedAppRestrictions()`. On API 26–29 it binds to the Play backport service. After the timeout the
   row is `UNKNOWN`. An `UNKNOWN` hibernation row has no button.
4. **Red banner lifetime.** `blockedBy` is set when "Start standby" is refused. Each refresh narrows it
   to the items still blocking, and it disappears when all are fixed. It is cleared when the checklist
   is closed (Back button or system back), when an SOS countdown takes over, or after a successful start.
5. **"Start standby" at the bottom of the checklist.** It is shown only when the SOS state is Off and
   the gate allows. On success it returns to the home screen, which then shows "Stop standby".
6. **Listener "restricted settings" hint.** It is shown only while the listener row is Missing.
7. **`ReadinessPurityTest` is stricter than the design.** Like `ProtocolPurityTest`, it also forbids
   `R` and app imports outside `readiness.*` in the pure root. `system/` is excluded.
8. **The hibernation status mapping** goes through `HibernationFact.fromConstant`, a pure mapping of
   0–5. The test checks it against the real `UnusedAppRestrictionsConstants`, whose values were
   confirmed from the core 1.19.1 bytecode.
9. **No-crash handling outside the settings launcher.** If `permissionLauncher.launch` throws
   `ActivityNotFoundException`, the screen shows "Settings could not be opened". Receiver registration
   is wrapped too: if it fails, the screen relies on the `onResume` refresh alone.

### 6. Physical-device results (design §6.3): to be filled by the orchestrator
| # | Step | Device / API | Result | Notes |
|---|---|---|---|---|
| | | | | |

Open points to watch on the device:
- Step 4 / design §8: does `ACTION_STATE_CHANGED` reach the `RECEIVER_NOT_EXPORTED` receiver? Is
  `UNSUPPORTED` shown briefly right after the radio turns on?
- Step 12a: the debug countdown trigger (`DebugSosTriggerButton`) is on the home screen only. With the
  checklist open there is no in-app way to start a countdown in a debug build. "Countdown is never
  hidden behind the checklist" is enforced in `VictimRoute` (computed in the same composition, without
  animation), but checking it on a device needs another trigger.
- Real Samsung / Xiaomi menu names (step 10). Restricted-settings behaviour for a sideloaded APK (step 6).

### 7. K8 device data: to be filled by the orchestrator
| Manufacturer / model | Android (API) | Multiple advertisement | Extended advertising | LE advertiser |
|---|---|---|---|---|
| | | | | |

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
Tam derleme (debug, androidTest, release, birim testleri, lint) başarılı. **403 birim testi geçti, 0
hata** (63'ü yeni). Lint: 0 hata. OSP-86 kodunda bulgu yok; kalan 25 uyarı eski.

### 3. Sapmalar
İngilizce bölüm 5'teki 9 madde. Hiçbiri tasarım kararlarını değiştirmez; tasarımın açık bıraktığı
noktalardır. Özetle:
- okunamayan değer UNKNOWN olur ve engellemez;
- hibernation okuması 10 sn'de zaman aşımına uğrar;
- kırmızı bant maddeler tamamlandıkça daralır, liste kapanınca silinir;
- listeden başarılı başlatma ana ekrana döner.

### 4. Cihaz sonuçları ve K8 verisi
İngilizce bölüm 6 ve 7. Orkestratör dolduracak.
