# OSP-88 Work Report / Çalışma Raporu

Jira story OSP-88 (Sprint 5 card #9, FR-V-10, FR-V-12, FR-V-13, AC-01, AC-21, AC-27, epic OSP-79 / E3): victim BLE
SOS advertiser. Repository: `connect-mobile`, branch `OSP-88` (HEAD e8d655f, builds on OSP-87). Date: 2026-12-07.
Design: [osp-88-design.md](osp-88-design.md) (decisions K1–K8 in §12.1, Q1–Q5 in §12.3, review fixes in §12.4,
Q3 alarm in §12.5).

**Status: COMPLETE except one acceptance criterion** (code, two independent reviews, fixes and the physical-device
test are done). The live 2-phone test with Ömer Faruk's phone (#10) is deferred by the user (K8) and stays open.
Pending PR review.

[English](#english) · [Türkçe](#türkçe)

---

## English

### 1. Summary
- **Real broadcaster.** `BleSosBroadcaster` replaces the logging stand-in in `StandbyModule` (the OSP-87 seam, D12).
  One actor owns one legacy, non-connectable, non-scannable `AdvertisingSet` with the 0xFFFF + "CN" + 18-byte
  manufacturer data. It sends no device name and no TX power field.
- **In-place updates (K1).** A new seq is applied with `setAdvertisingData()` on the live set. An interval-phase
  change is `enableAdvertising(false)`, `setAdvertisingParameters()`, `enableAdvertising(true)` on the same set.
- **Adaptive interval (K2, FR-V-12).** LOW_LATENCY for the first 10 minutes, then BALANCED. Battery at or below
  30 % gives LOW_POWER at any time; it leaves LOW_POWER only above 35 %.
- **5-minute heartbeat.** The broadcaster sends `SosEvent.Heartbeat`; the controller does seq + 1 and calls the
  broadcaster. The 5-minute heartbeat runs on time. In forced deep sleep a heartbeat can arrive up to about
  3.75 min (225 s, measured) late; Android's inexact allow-while-idle alarm bounds it (§12.5).
- **Bluetooth state and errors (K5).** A Bluetooth state receiver exists only while SosActive. Bluetooth off gives
  `BLUETOOTH_OFF`; Bluetooth on starts a new set with the same sessionId and the cached bytes. Start errors follow a
  retry ladder (5 s / 15 s / 60 s, then on every heartbeat, never give up). A missing permission keeps
  `PERMISSION_MISSING` while the host is down and re-ensures the broadcast when the host starts (Q2 c).
- **Wake locks.** The countdown lock is kept until the first broadcast result. A timed broadcaster lock (at most
  10 s per acquire) covers each multi-step Android operation and the heartbeat round trip. Nothing holds a lock
  for the whole SosActive (D18).
- **Broadcast log (K4, FR-V-13).** JSONL in app-private `filesDir`, capped at 1 MiB with one `.1` file. It holds no
  health bits, consent mask, headcount or payload bytes.
- **Packet inputs (K3).** For now a "no profile" port: headcount 1, health 0x00. Wiring OSP-91's profile store is a
  follow-up after OSP-91 merges.

### 2. Files and areas
New code, all under `com.connect.mobile.sos.broadcast`:
- Pure part: `BleSosBroadcaster` (actor), `IntervalPolicy`, `RetryPolicy`, `PacketBuilder`, `LegacyAdvertisement`,
  `BroadcastLog`, `JsonlBroadcastLogWriter`, `BroadcastPorts` (ports for advertiser, battery, Bluetooth state,
  wake lock, wake alarm).
- `system/`: `AndroidBleAdvertiser`, `BleAdvertiserRules`, `AndroidBatteryReader`, `AndroidBluetoothStateSource`,
  `AndroidBroadcastWakeLock`, `AndroidBroadcastWakeAlarm` (runtime receiver, inexact alarm).
- Own OSP-87 files changed: `StandbySosController`, `SosReducer`, `SosMachine`, `Ports`, `StandbyModule`;
  `readiness/system/AndroidReadinessProbe` (shared radio-state mapping in the new `BluetoothRadioStates`);
  `LoggingSosBroadcaster` removed. Tests: 832 unit tests in total, including a controller plus broadcaster
  integration test.
- `docs/osp-88-design.md` (new). No manifest, Gradle or version-catalog change (K7); no new permission.

Teammate files touched (checked with `git log` and `git blame` on every changed existing file):

| File | Owner | Change |
|---|---|---|
| `sos/service/VictimSosService.kt` | Kerem created it; the OSP-87 body is Eren's | KDoc lines 44–45 (a `TODO(#9)`, authored by Eren) replaced by one comment line `OSP-88: BLE yayını BleSosBroadcaster'dadır (SosBroadcaster üzerinden).` Kerem's lines are untouched; approved 2026-12-06 |

All other changed existing files were authored only by FredJones35 (Eren). `FakeSosController.kt` is not changed (R10).

### 3. Jira requirements checklist
Source: Jira OSP-88 as listed in design §2.2 (rows R1–R16). Status: Met / Open.

| Jira requirement | Status | Evidence |
|---|---|---|
| AdvertisingSet, API 26+, legacy, non-connectable (R1) | Met | `BleSosBroadcasterTest.startRequestsLegacyNonConnectableSet`; device step 1 `dumpsys` block |
| 0xFFFF + "CN" manufacturer data from the shared encoder (R2) | Met | `PacketBuilderTest.manufacturerDataIsCnPlus18`, `AdvertisementBudgetTest` |
| No device name, no TX power, size within the legacy limit (R3) | Met (on-air size not measured) | `LegacyAdvertisementTest`; device step 1 `dumpsys` flags. 24 vs 27 bytes (C5) needs step 12/13, skipped, left to K8 |
| Update in place, no stop/start cycling (R4) | Met | `updateUsesSetAdvertisingDataOnSameSet`, `phaseChangeDisablesSetsParamsEnablesSameSet`; device step 6 (same advertiser ID 2) |
| Non-zero 32-bit sessionId per activation (R5) | Met (OSP-87 code) | `SosReducerTest`, `startBroadcastsTheGivenSessionId` |
| Unrounded battery percentage (R6) | Met | `PacketBuilderTest.batteryIsCopiedUnrounded`; JSONL `bat` on the device |
| Update at once on profile change (R7) | Met in code; real profile not wired | `updateUsesSetAdvertisingDataOnSameSet`; K3 follow-up |
| 5-minute heartbeat (R8) | Met | `heartbeatFiresFiveMinutesAfterLastSeqChange`, `heartbeatResetsOnProfileUpdate`; device steps 6 and 7 |
| Rotate sessionId at seq 65535 (R9) | Met (OSP-87 code) | `SosReducerTest`, `rotationIsAppliedInPlaceAndKeepsPhase` |
| First 10 min LOW_LATENCY, then BALANCED, at most 30 % LOW_POWER (R10) | Met; LOW_POWER by unit tests only | `IntervalPolicyTest`, `phaseSwitchesToBalancedAtTenMinutes`; device step 4 (10 min exactly, interval 400); step 5: see follow-ups |
| BT off or advertising failure sets `advertisingError`; auto-resume (R11) | Met | `btOffSendsBluetoothOffAndLogsInterrupted`, `btOnCreatesNewSetWithSameSessionAndSeq`, `RetryPolicyTest`; device steps 8, 10, 11 |
| Timestamped start/update/interruption log, no health bits (R12) | Met | `BroadcastLogTest` (`logNeverContainsHealthData`), `JsonlBroadcastLogWriterTest`; device JSONL parsed |
| AC-01: start and stop within 5 s (R13) | Met | Start 88 / 134 / 139 ms (screen off, unplugged), stop 15–23 ms; device steps 2 and 3 |
| AC-21 / AC-27: no unconsented health bits in later packets (R14) | Met in code | `noProfileGivesZeroHealthBytes`, `withdrawnConsentZeroesNextPacket`, `inputsFailureFailsClosed`; real profile after OSP-91 |
| Unit tests for interval policy, heartbeat timing, logger (R15) | Met | `IntervalPolicyTest`, `BleSosBroadcasterTest`, `BroadcastLogTest` |
| Live 2-phone test: Eren's phone decoded by Ömer Faruk's phone (#10) (R16) | **Open (K8)** | Deferred by the user, to be done in person. Ömer Faruk's rescuer scanner PR exists (connect-mobile PR #13, branch OSP-89, open), so it can be done once that is merged |

### 4. Verification
- `./gradlew assembleDebug testDebugUnitTest lintDebug --rerun-tasks` on e8d655f: **832 unit tests, 0 failures**.
  Lint: **0 errors, 29 warnings** = 26 baseline + 3 `NewerVersionAvailable` in `libs.versions.toml`
  (environmental; the version catalogue is not touched, K7).
- `assembleDebugAndroidTest assembleRelease`: OK (confirmed separately by the orchestrator).
- No commit has a co-author trailer or AI attribution.
- Privacy: no health bits, consent mask, headcount or payload in logs or JSONL (checked in review).

### 5. Independent review
- **Review 1** (db9ce58..acffad5): 0 Critical, 1 High, 1 Medium, 9 Low, 4 Nit. Main findings: **R1** no wake lock
  between countdown disarm and on-air, and during multi-step operations; **R2** the actor could die on a foreign
  `CancellationException`. User decisions: R1 (a) and (b) fixed, R2, R3–R9, R11–R15 fixed; R4 own size check and
  transient Android IAE; R9 keep `PERMISSION_MISSING` while the host is down; **R10 not touched** (Kerem's
  `FakeSosController`). Fixes are in 12 commits (HEAD 76dbce5).
- **Review 2** (fix diff acffad5..76dbce5): 0 Critical, High, Medium; F1 Low, F2 Low, F3 Nit. **F1** (heartbeat
  round trip unlocked) and **F2** (test strength) fixed. **F3** deliberately not fixed (user decision): the
  build-failure error is not re-asserted right after `hostStarted`; reachable only through a programming error and
  self-heals within 30 s.
- **Q3 alarm follow-up** (user decision after the device test): an inexact `setAndAllowWhileIdle` alarm wakes the
  heartbeat and phase timers (runtime receiver, no permission, no manifest change). Design §12.5.

### 6. Physical-device results (design §7.2, `device-test.md`)
Samsung Galaxy S24+ (SM-S926B), Android 16 / API 36. Debug build f91a3dd (steps 1–11, installed as an update), then
e8d655f for the step 7 re-run. No battery-optimization exemption. adb logcat tag `CONNECT`.

| # | Step | Result | Key evidence |
|---|---|---|---|
| 1 | Manual SOS | PASS | `AC01 onair` 58 ms; JSONL `start`, `on_air`; `dumpsys`: one advertiser, legacy, non-connectable, non-scannable, no name, no TX power, TX HIGH, interval 160 (100 ms); callbacks on the BLE thread |
| 2 | AC-01 start, screen off, unplugged, 3 runs | PASS | onair − expire 88 / 134 / 139 ms; countdown lock released after on-air |
| 3 | AC-01 stop, 4 runs + quick stop | PASS | 15 / 22 / 22 / 17 ms; quick stop 23 ms; no advertiser left |
| 4a | Phase switch, plugged | PASS | LOW_LATENCY to BALANCED at exactly 10 min, same set, `offair=21ms`, interval 400 |
| 4b | Phase switch, unplugged, forced deep idle | PASS | `phase` record 41 s late (f91a3dd), no error or watchdog record, beacon never stopped |
| 5 | Low battery (K2) | PARTIAL | 5a: the fake battery level did not reach the reader (`bat` stayed 97); 5b not done. LOW_POWER covered by unit tests only |
| 6 | In-place update | PASS | `update` `hb:true` seq 0 to 1, same advertiser ID, no stop; lock held 72 ms |
| 7 | Heartbeat lateness, forced deep idle | PASS after re-run | Before the alarm (f91a3dd): 74 / 14 / 122 / 412 s. Re-run on e8d655f: 3 alarm deliveries (receiver works), max 225 s |
| 8 | BT off/on | PASS | `interrupted` then `resumed`, same sid, right phase; nit: the logcat line says `op=start` for a Live set |
| 9 | Process kill in SosActive | PASS after reboot | Restart about 3.7 s, same sid, seq + 1, one advertiser. Before the reboot no restart: see follow-ups |
| 10 | Permission revoke | PASS | Alert and SOS-screen `PERMISSION_MISSING`, no crash; after grant, on air at once with the same sid and seq (Q2 c) |
| 11 | Rapid BT toggle, 12 cycles | PASS | No crash, same pid, one advertiser, 80 JSONL lines all parse |
| 12, 13 | On-air bytes (nRF Connect, HCI snoop) | SKIPPED | C5 left to the K8 two-phone test |

Step 7 re-run (one line): HB1 225 s, HB2 127 s, HB4 225 s late, all woken by our alarm; the lateness is the inexact
window (0.75 x the delay); the device reports `allow_while_idle_quota=72` per hour, so the earlier "about 9 min in
Doze" expectation does not apply. User decision 2026-12-07: accepted, no further fix.

### 7. Deviations from the design and task (task-impl.md, task-fix.md, task-alarm.md)
1. Callbacks run on a dedicated `HandlerThread` through the `Handler` overload (R13). The 88.7 Handler-less overload
   (main looper) is superseded; the design says `handler = null`.
2. `SosBroadcaster` got one default method `heartbeatUpdate()` and `SosEffect.BroadcastUpdate(heartbeat)` (R12).
3. A new effect `DisarmCountdownKeepWakeLock` for the countdown expiry (R1 a); `ManualSos` from Countdown still
   releases the lock at once.
4. A build failure is a `buildFailed` flag, not a permanent error (R3). Android IAE is transient (R4).
5. The Q3 alarm: `AlarmWake` also fires due retry and watchdog timers, but only heartbeat and phase choose the
   alarm time. The alarm is a runtime receiver (`RECEIVER_NOT_EXPORTED`), unverified on API 26–32.
6. `FakeSosController` differs from the real reducer for `PERMISSION_MISSING` while the host is down (R10, not
   changed by decision).
7. Intermediate seqs coalesced while an operation is in flight get no `update` JSONL record (latest wins).
8. Extra tests and doubles: `BleStatusMappingTest`, `FakeBroadcastWakeLock` with timed expiry, an additive
   `started` list in `StandbyTestDoubles.FakeBroadcaster`.

### 8. Follow-ups and recommendations
1. **K8 two-phone test.** Do it once Ömer Faruk's PR #13 (OSP-89) is merged. It also settles C5 (on-air bytes) and
   steps 12/13.
2. **Step 9, no restart before reboot.** After SIGTERM and `kill -9` the service was not restarted until the
   phone was rebooted. A main build without OSP-88 behaved the same, so it is not OSP-88. After the reboot the
   restart worked (about 3.7 s, same sid, seq + 1). Suggest a look in the OSP-87 area.
3. **Nit:** the BT-off logcat line says `op=start` for a Live set.
4. **F3** (review-fix.md) deliberately not fixed (user decision); self-heals within 30 s.
5. **Step 5a:** the fake battery level did not reach the reader; the LOW_POWER phase is covered by unit tests only.
   Steps 12/13 (on-air bytes, C5) skipped, left to the K8 test.
6. **Notes for teammates:**
   - **Kerem:** R10: `FakeSosController` was not touched; it still clears every error on `AdvertisingStarted` and has
     no `hostStarted` ensure. C5: `AdvertisementBudgetTest` counts the Flags AD (27 bytes); for our non-connectable
     set it is believed absent (24 bytes on air); leave it as the upper bound.
   - **Cansu:** C9: `origin/OSP-91`'s `VictimProfileViewModel` sends `ProfileChanged` before `store.write()`
     completes; it must send after the write before the K3 wiring (AC-27).
7. Before the PR: rebase on main if OSP-91 or OSP-93 (both touch `AppContainer.kt`) merge first.

---

## Türkçe

### 1. Özet
OSP-88 (Sprint 5 kart #9) tamamlandı; yalnızca Jira'daki "Ömer Faruk'un telefonuyla canlı 2 telefon testi" ölçütü
kullanıcı kararıyla (K8) ertelendi.
- Gerçek `BleSosBroadcaster`, OSP-87'deki günlük yazan yedeğin yerine geçti: tek aktör, tek legacy, bağlanılamaz
  `AdvertisingSet`, 0xFFFF + "CN" + 18 bayt, cihaz adı ve TX gücü alanı yok.
- Yeni seq `setAdvertisingData()` ile aynı sette uygulanır; aralık fazı değişimi aynı sette kapat, parametre, aç.
- Aralık: ilk 10 dk LOW_LATENCY, sonra BALANCED, pil %30 ve altında LOW_POWER (%35 üstünde çıkar).
- 5 dakikalık heartbeat zamanında çalışır. Zorlanmış derin uykuda en kötü durumda yaklaşık 3,75 dk (225 sn,
  ölçüldü) gecikebilir; Android'in kesin olmayan allow-while-idle alarmı bunu sınırlar.
- Bluetooth kapanınca `BLUETOOTH_OFF`, açılınca aynı sessionId ile yeni set; hata merdiveni 5/15/60 sn, sonra her
  heartbeat'te, vazgeçmez. Wake lock'lar kısa ve zamanlı (en çok 10 sn).
- Yayın günlüğü JSONL, 1 MiB sınırı, sağlık bitleri / onay maskesi / kişi sayısı / yük yazılmaz.
- Manifest, Gradle veya sürüm kataloğu değişmedi. Kerem'in dosyalarında yalnızca `VictimSosService.kt` KDoc 44–45
  (Eren'in satırları) değişti.

### 2. Doğrulama
e8d655f üzerinde tam derleme: **832 birim testi, 0 hata**; lint 0 hata, 29 uyarı (26 taban + `libs.versions.toml`
için 3 `NewerVersionAvailable`, ortamsal). `assembleDebugAndroidTest` ve `assembleRelease` başarılı.

### 3. Bağımsız inceleme
İnceleme 1: 1 High (R1 wake lock boşlukları), 1 Medium (R2 aktör ölümü), 9 Low, 4 Nit; R10 hariç hepsi düzeltildi
(R10: Kerem'in `FakeSosController`'ı kullanıcı kararıyla değişmedi). İnceleme 2: F1 ve F2 düzeltildi; F3 kullanıcı
kararıyla düzeltilmedi (en çok 30 sn'de kendiliğinden düzelir). Q3 alarmı cihaz testinden sonra eklendi.

### 4. Cihaz sonuçları (Samsung Galaxy S24+ SM-S926B, Android 16 / API 36, pil muafiyeti YOK)
- **PASS:** 1, 2 (başlangıç 88 / 134 / 139 ms, ekran kapalı, fişte değil), 3 (durdurma 15–23 ms), 4a, 4b, 6, 7
  (yeniden çalıştırmada 3 alarm teslimi, en çok 225 sn), 8, 9 (yeniden başlatmadan sonra, ~3,7 sn, aynı sid, seq+1),
  10, 11.
- **Kısmi:** 5 (sahte pil seviyesi okuyucuya ulaşmadı; LOW_POWER yalnızca birim testleriyle).
- **Atlandı:** 12 ve 13 (havadaki bayt, C5); K8 iki telefon testine bırakıldı.

### 5. Takip
1. **K8:** Ömer Faruk'un PR #13 (OSP-89) birleşince iki telefon testi.
2. Adım 9: SIGTERM / `kill -9` sonrası servis telefon yeniden başlatılana kadar yeniden başlamadı; OSP-88'siz main
   derlemesi de aynıydı, yani OSP-88 değil; OSP-87 alanına bakılması önerilir.
3. Nit: BT-kapalı logcat satırı Live set için `op=start` yazıyor. F3 bilerek düzeltilmedi.
4. Adım 5a ve 12/13 (yukarıdaki gibi).
5. Takım notları: **Kerem** R10 (`FakeSosController` dokunulmadı) ve C5 (bütçe testi Flags AD'yi sayar; havada 24
   bayt); **Cansu** C9 (`ProfileChanged`, `store.write()` bitmeden gönderiliyor; K3 bağlantısından önce yazıdan sonra
   gönderilmeli).
6. PR öncesi: OSP-91 veya OSP-93 önce birleşirse `AppContainer.kt` için main üzerine rebase.
