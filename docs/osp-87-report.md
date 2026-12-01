# OSP-87 Work Report / Çalışma Raporu

Jira story OSP-87 (Sprint 5 card #4, FR-V-05, FR-V-08, AC-01, AC-03, epic E1): standby foreground service
and `SosController`. Repository: `connect-mobile`, branch `OSP-87`. Date: 2026-12-01. Design:
[osp-87-design.md](osp-87-design.md) (decisions D1–D22 in §11 are binding).

**Status: COMPLETE** (code, independent review and physical-device test done), pending PR review.

[English](#english) · [Türkçe](#türkçe)

---

## English

### 1. Summary
- **Real controller.** `StandbySosController` replaces `FakeSosController` in `AppContainer`. It lives for the
  whole process, is the single writer of the SOS state and of the seqNum (D1), and runs a pure state machine
  (`SosReducer`, `SosRestore`, `SeqPolicy`) behind one actor.
- **Standby foreground service.** `VictimSosService` (type `connectedDevice`, `START_STICKY`) now has a real
  body. It checks `StandbyReadiness.check(GatePurpose.SERVICE_START)` before `startForeground` and keeps the
  process alive.
- **Background countdown.** 45 s by default (persisted setting clamped to 30–60 s, no UI; D17), measured with
  `SystemClock.elapsedRealtime()`, with a time-bounded `PARTIAL_WAKE_LOCK` of remaining time + 15 s (D18). A
  repeated `Trigger` in Countdown or SosActive is ignored and logged in debug logcat only (D19).
- **Persistence and restore.** A plain Preferences DataStore keeps state, sessionId, seqNum, deadline and boot
  count (D3, D4). After process death the app resumes with the same sessionId and seq + 1 in SosActive (D7);
  an overdue countdown is handled by the 10 s grace rule (D5); nothing restarts after a reboot (D6).
- **Self-check.** A periodic WorkManager job (15 min, no input data) alerts the user about a stopped service,
  a `USER_START` blocker, Bluetooth off or a revoked battery exemption. It makes one restart attempt and uses
  one updatable `standby_health` notification (D13, D14).
- **BLE hand-off.** On expiry the controller enters `SosActive` and calls `SosBroadcaster.start()` in the same
  actor turn. OSP-87 ships the interface and a logging stand-in; OSP-88 implements the real advertiser (D12).

### 2. Files and areas
New code, all under `com.connect.mobile.sos`:
- `standby/` (pure model, reducer, restore rules, ports, controller, self-check rules), the DataStore store,
  the Android host, `StandbyModule` (wiring), notifications, wake lock, countdown-alert adapter, logging
  broadcaster, worker and WorkManager scheduler, `AppForegroundCallbacks`.
- `res/values{,-tr}/strings_standby.xml` (EN/TR), two new notification channels `standby_service` (LOW) and
  `standby_health` (HIGH), and unit tests including a contract test run against both the Fake and the real
  controller.
- No manifest, version catalog, Gradle or androidTest change.

Teammate files touched (only the changes the user approved; checked by the orchestrator and the reviewer):

| File | Owner | Change |
|---|---|---|
| `sos/SosEvent.kt` | Kerem | `data object Heartbeat : SosEvent` + KDoc (+3 lines; D9) |
| `sos/FakeSosController.kt` | Kerem | line 105 only: `ProfileChanged ->` becomes `ProfileChanged, Heartbeat ->` (D9a) |
| `sos/service/VictimSosService.kt` | Kerem | placeholder body replaced by the real service (class name and package unchanged) |
| `AppContainer.kt` | Kerem | 3 lines: import, comment, constructor swapped to the real controller (wiring is in `StandbyModule`) |
| `ConnectApplication.kt`, `LocalDataModule.kt` | Kerem | comment/KDoc lines only: WorkManager is now also started by the standby self-check (D14) |
| `ui/sos/SosAlertNotifier.kt` | Cansu | `private` removed from `ensureChannel()` and nothing else (D16) |

### 3. Verification
- `./gradlew assembleDebug testDebugUnitTest lintDebug --rerun-tasks` on 18781b5: exit 0, **598 unit tests,
  0 failures, 0 skipped**. Lint: **0 errors, 25 warnings**, identical to the pre-OSP-87 baseline (no new
  warning).
- `./gradlew assembleDebugAndroidTest assembleRelease`: exit 0.
- Teammate files and `AppContainer.kt` are unchanged since 3e03e3c, and no commit has a co-author trailer.

### 4. Independent review (review.md)
First review on 3e03e3c: 0 Critical, 1 High, 3 Medium, 5 Low, 8 Nits. The fixes were checked in two rounds
(9c79618 and 18781b5).

Fixed:
- **H1** A sticky restart whose first read timed out stopped the service. It now waits for the controller
  (`awaitIdle()`) and stops only if the state is still Off.
- **M2** SosActive with `PERMISSION_MISSING` had no recovery. It is cleared when the host starts, and the host is
  re-ensured when any app screen comes to the foreground (`AppForegroundCallbacks`).
- **M3** The service start cleared every health alert. It now clears only SERVICE_STOPPED and BT_PERMISSION.
- **L1** A stale `running` flag. A new pure `HostLiveness` never reuses a host with a pending stop.
- **L2 (partial)** Stop before `startForeground` is avoided on API < 34 and while a start is pending. On API 34+
  with BT permission missing it cannot be avoided; now device-verified, no crash (step 11).
- **L5** The worker restart bypassed the controller. It now uses `controller.ensureHost()`, so D8 applies.
- **L6** (found in fix verification) The foreground re-ensure applied D8 on `NotAllowed`. D8 is now applied only for
  a gate Blocked; `NotAllowed` leaves the state unchanged.
- **N1** Every non-Off restore schedules the self-check. **N2** StartStandby in SosActive ensures the alert
  channel. **N3** The battery baseline is one `PowerManager` call. **N4** No "Standby stopped" alert on a sticky
  restart in Off, and neutral foreground texts. **N5** Restore rejects out-of-range sid/seq and implausible
  deadlines. **N6** A user stop clears non-D8 alert reasons.
- **N9** `HostLiveness` tracks the live service instance. **N10** "Stop if still Off" is decided by the
  controller. **N11** Health notification updates run under one process-wide lock.

Accepted and documented (no code change):
- **M1 (user decision)** D8 stays. A Countdown restored in a background process whose host cannot start goes to
  Off (no SOS) with a "standby problems" alert. SosActive keeps its state with `PERMISSION_MISSING`. On the test
  phone M1 was not observed (step 6).
- **L3 (user decision)** A dismissed health alert can come back on the next self-check run (about 15 min) while
  the problem persists, because dedupe reads only the active notification.
- **L4** D3 strictness: Countdown-derived restores publish the new state before writing it (the broadcast start
  still comes after the write). Under D3(i) a failed write in SosActive followed by process death can repeat a seq
  with new bytes (#14 `suspicious_flag`). OSP-88 must drive BLE only from `SosBroadcaster`, not from `state`.
- **N7** The `AppContainer` import order (`sos.standby.StandbyModule` before `sos.SosController`) is forced by the
  3-line rule.
- **N8** With the D2 timeout, `SosAlertActivity` (Cansu) may see a transient Off after process death and finish at
  once (same root cause as H1, whose service side is fixed).

### 5. Physical-device results (design §7.3, `device-test.md`)
Samsung Galaxy S24+ (SM-S926B), Android 16 / API 36, debug build 18781b5, clean install (uninstall + install),
Bluetooth and notification permissions granted, **no battery-optimization exemption** at any point. Run on
2026-12-01 with adb (logcat tag `CONNECT`).

| # | Step | Result | Key evidence |
|---|---|---|---|
| 0 | Preparation | PASS | BT x3 and notifications granted, no battery exemption |
| 1 | Standby on | PASS | `VictimSosService` isForeground=true, type 0x10 (`connectedDevice`), id 9101, ONGOING and NO_CLEAR; `sos_alerts` channel exists; StartStandby Off to Standby. The notification can be swiped away on Android 14+ and the service keeps running (design "[verify]" item confirmed) |
| 2 | Standby off | PASS | No service in dumpsys, no active notification, StopStandby Standby to Off |
| 3 | Rapid start/stop (L2b) | PASS | 6 cycles, 0.18–0.40 s apart, same pid, empty crash buffer, no "did not then call startForeground" |
| 4 | Locked countdown (AC-01), 3 runs | PASS (lock-screen alert partial) | AC-01 is measured as "broadcast requested ≤ 5 s" with the logging stand-in until OSP-88: 33 / 58 / 28 ms (countdown 45 s, trigger 16:20:59.695, expire 16:21:44.694); SosActive after unlock; 3 s hold stops SOS. Alert: see note A |
| 5 | Repeated trigger | NOT DONE on device | The debug button exists only on the home screen, and the "Are you OK?" prompt blocks it. One Trigger and one Expire at +45 s (AC01 41 ms). Covered by `SosReducerTest.triggerDuringCountdownKeepsDeadline`. Side result PASS: Back, and closing and reopening the app, do not reset the countdown |
| 6 | Kill during countdown (D5, M1) | PASS (attempt B) | Attempt A is invalid: the orchestrator's kill script hung and no kill happened (AC01 47 ms, normal countdown). Attempt B: Trigger 16:49:07.927, kill 16:49:24.869 with the screen locked, AM restart in 1000 ms, new pid 18351, "sos restored Countdown" after about 1.7 s, Expire at Trigger + 45.0 s (same deadline), AC01 53 ms, new sid=2940372823 seq=0 |
| 7 | Kill in SosActive (D7) | PASS | sid=1174792598 seq=0, kill 16:47:27, restart 1000 ms, restored SosActive, broadcast start sid=1174792598 seq=1 (same sid, seq + 1), host started, gap about 1.6 s. `PERMISSION_MISSING` did not occur |
| 8 | M2 recovery | NOT TRIGGERED | Step 7 never reached `PERMISSION_MISSING`, so nothing to recover; covered by unit tests |
| 9 | Kill in standby (H1), no exemption | PASS | Kill 16:54:11.125, restart 1000 ms, restored Standby, host started after about 1.5 s; user confirmed standby continued. Battery-exempt variant not done |
| 10 | Swipe from recents | PASS | Same pid 20198, isForeground=true, no death or restart in logcat |
| 11 | Revoke BT during standby (L2a, D8) | PASS | `pm revoke` x3 at 16:56:26, restart in 1000 ms, restored Standby, "host start failed (blocked)", HostFailed Standby to Off. No crash (C13: no FATAL or AndroidRuntime line), service unregistered. `standby_health` alert 9102 posted: "Standby stopped. Bluetooth permission was removed. Open CONNECT to fix it." Permissions then re-granted |
| 12 | Bluetooth-off alert (M3) | SKIPPED (user decision) | BT-off is detected only by the 15-min periodic self-check (D13). `cmd jobscheduler run -f` cannot force it (WorkManager "executed before schedule"), and a restore does not run the self-check. M3 is covered by unit tests. See follow-up 1 |
| 13 | No alert with standby off (N4) | PASS | StopStandby 17:01:57, BT revoked, process killed: no restart. Opening the app without permissions (17:02:55): "sos restored Off" and no notification |
| 14 | Muted "SOS alerts" channel (OSP-86 D1) | PASS | Channel importance 0; "Start standby" refused with the app's "could not start" message, no service, no StartStandby log (the gate blocked it first). The user could not find the per-channel switch in Samsung settings; it was opened through the channel-settings intent |

Note A, lock-screen alert (step 4):
- The full-screen-intent permission **was** granted; an earlier appops reading ("default" plus reject time) was a
  misread, because AppOps logs a reject in MODE_DEFAULT and the manifest permission decides.
- The alert is posted once, at Trigger. The debug trigger fires with the screen on, so Android shows a heads-up
  instead of full-screen. The lock screen then showed the ordinary notification.
- "Full-screen over the lock screen" therefore cannot be observed with the debug button. It needs a real trigger
  source (shake or notification), or the step-6 restore (ShowAlert is re-sent on restore), where the user did not
  answer. Recorded as partially tested.

Other observations:
- Without the battery exemption the system still restarted the crashed sticky service after about 1 s (steps 6, 7,
  9), so M1 and the step-8 recovery path were not exercised.
- The self-check ran during a countdown (Healthy).
- No FATAL or AndroidRuntime line in the whole session. Cleanup: `stay_on_while_plugged_in` back to 0, BT on, BT
  permissions granted.

Not done, by scope decision: Doze, reboot, 2-hour standby survival, battery-exempt variants, API 37 (not testable
on this phone). The AC-01 figure is the broadcast request only; packets on air within 5 s is OSP-88's criterion.

### 6. Deviations from the design and task (task-impl.md)
1. `SosStateStore` has an extra `suspend fun read()` for the D2 timeout path (publish Off first, then the late
   record).
2. `readBlocking` runs the read as an async job in the store scope; the caller waits at most 300 ms.
3. `StandbyPurityTest` exempts `StandbyModule.kt` by name (wiring needs `Context`).
4. `PersistedSos.countdownDurationMs`: the controller writes null and the store keeps the stored setting.
5. The controller constructor has extra `batteryExemptNow: () -> Boolean?` (D13 baseline at standby start) and
   `firstReadTimeoutMs`, and an extra `awaitIdle()` for the worker and service.
6. The D8 health alert is posted through a `HealthAlerts` port by the Android adapters, not by the pure controller.
7. A SosActive restore first publishes the on-disk (sid, seq) and seq + 1 after the write (strict D3);
   Countdown-derived restores publish the new state at once and persist it before any effect.
8. The foreground notification uses `FOREGROUND_SERVICE_IMMEDIATE`, and the service type is passed only on API 29+.
   Foreground texts are neutral ("Checking standby status" in Off; "Standby is active. Tap to open." in standby).
9. A user-dismissed health alert counts as "not shown", so an unchanged problem is re-posted on the next run (L3).
10. Reducer: Standby or Countdown plus StartStandby, and SosActive plus StartStandby/StopStandby with unchanged
    state, are `ignored` (logged).
11. The review added `AppForegroundCallbacks` and `HostLiveness`, and a `StopHostIfOff` controller command.
12. D7 interpretation (design C19): seq + 1 on every SosActive restore, persisted before the broadcast.
13. Stale comments outside the allowed list were **not** touched (see follow-up 3).

### 7. Follow-ups and recommendations
1. **BT-off detection delay (proposal, not implemented).** Bluetooth turned off during standby is noticed only by
   the 15-min self-check (D13). Listening to `BluetoothAdapter.ACTION_STATE_CHANGED` while the service runs would
   raise the alert at once. Needs a user decision.
2. **Lock-screen full-screen alert.** Re-test once a real trigger source (for example #5, OSP-90: shake or notification)
   exists: trigger with the phone locked and check that "Are you OK?" appears over the lock screen. Step 5
   (repeated trigger) belongs to the same re-test.
3. **Teammate notes:**
   - **Kerem:** D9 `Heartbeat` in `SosEvent.kt`; D9a Fake line 105; the `VictimSosService` body; the 3 lines in
     `AppContainer` and the import order (N7); WorkManager now also runs on victim-only devices and the comments
     were updated (D14); stale comments left in `LocalDataMaintenance.kt`, the manifest ("WorkManager never
     opens") and the `SosController`/`SosState` KDoc that name the Fake.
   - **Cansu:** `ensureChannel()` is now public; `AppContainer.kt` line 189 has a stale comment; ask whether
     vibration belongs to #7 (OSP-87 has none); N8 (`SosAlertActivity` and a transient Off); the debug trigger on a
     BT-less emulator (D8 turns standby Off).
   - **Ömer Faruk:** D22: #5 collects `sosController.state` and registers the sensor while it is Standby; there is
     no hook.
   - **OSP-88 wording:** the sessionId is generated by #4 (D10) and #9 reads `SosActive.sessionId`; #9 drives BLE
     only from `SosBroadcaster`, not from `state` (L4).
4. Before the PR: rebase on main if OSP-91 (Cansu, touches `AppContainer`, different lines) merges first.

---

## Türkçe

### 1. Özet
OSP-87 (Sprint 5 kart #4) tamamlandı: gerçek `StandbySosController` (`FakeSosController`'ın yerine, süreç boyunca
tek sahip ve seqNum'un tek yazarı), gerçek `VictimSosService` nöbet ön plan servisi (`connectedDevice`,
`START_STICKY`, `SERVICE_START` kapısı), arka planda geri sayım (varsayılan 45 sn, 30–60 sn ayarı, zaman bazlı
wake lock), DataStore ile kalıcılık ve süreç ölümünden sonra geri yükleme (aynı sessionId, SosActive'de seq+1),
15 dakikalık periyodik WorkManager öz-kontrolü ve geri sayım bitince `SosBroadcaster.start()` çağrısı (şimdilik
günlük yazan bir yedek; gerçek yayıncı OSP-88'de). Kerem ve Cansu dosyalarında yalnızca kullanıcının onayladığı
satırlar değişti (İngilizce bölüm 2).

### 2. Doğrulama
18781b5 üzerinde tam derleme: **598 birim testi, 0 hata, 0 atlanan**; lint 0 hata, 25 uyarı (öncekiyle aynı);
`assembleDebugAndroidTest` ve `assembleRelease` başarılı.

### 3. Bağımsız inceleme
Bulgular iki turda düzeltildi: H1, M2, M3, L1, L2 (kısmi), L5, L6, N1–N6, N9–N11. Kabul edilip belgelenenler:
- **M1** (kullanıcı kararı): arka planda servis başlatılamazsa geri sayım Kapalı'ya döner ve uyarı çıkar (D8).
  Test telefonunda gözlenmedi.
- **L3** (kullanıcı kararı): kapatılan sağlık uyarısı sorun sürerse sonraki öz-kontrolde (~15 dk) geri gelebilir.
- **L4**: D3 sıkılığı; OSP-88 BLE'yi yalnızca `SosBroadcaster`'dan sürmeli, `state`'ten değil.
- **N7**: `AppContainer` import sırası 3 satır kuralından dolayı. **N8**: `SosAlertActivity` süreç ölümünden sonra
  geçici Off görüp kapanabilir (Cansu'ya not).
- **L2**: API 34+'da BT izni yokken `startForeground`'sız durdurma önlenemez; cihazda doğrulandı, çökme yok.

### 4. Cihaz sonuçları (Samsung Galaxy S24+ SM-S926B, Android 16 / API 36, 18781b5 debug, temiz kurulum, pil muafiyeti YOK)
İngilizce bölüm 5'teki tablo geçerlidir. Özet:
- **PASS:** 0, 1, 2, 3, 4 (AC-01, "yayın istendi ≤ 5 sn" olarak ölçüldü: 33 / 58 / 28 ms, sonraki adımlarda 41, 47,
  53 ms), 6 (B denemesi; A denemesi orkestratörün betiği takıldığı için geçersiz), 7 (aynı sid, seq+1), 9, 10,
  11 (çökme yok, "Nöbet sorunları" uyarısı), 13, 14 (kanal ayarını Samsung'da bulmak zor oldu; kanal ayar
  intent'iyle açıldı).
- **Cihazda yapılamadı:** 5 (debug düğmesi yalnızca ana ekranda, "İyi misiniz?" ekranı engelliyor; birim testi
  `SosReducerTest.triggerDuringCountdownKeepsDeadline` kapsıyor; yan sonuç: geri tuşu ve uygulamayı kapatıp
  açmak geri sayımı sıfırlamadı) ve 8 (M2: `PERMISSION_MISSING` oluşmadığı için tetiklenmedi).
- **Atlandı (kullanıcı kararı):** 12. BT kapanması yalnızca 15 dakikalık periyodik öz-kontrolle fark edilir (D13);
  `cmd jobscheduler run -f` WorkManager'ı zorlayamadı; M3 birim testleriyle kapsanıyor.
- **Kısmen test edildi:** adım 4'te kilit ekranında tam ekran uyarı. Tam ekran izni verilmişti (önceki appops
  okuması yanlıştı). Uyarı yalnızca Trigger anında bir kez gönderilir; debug düğmesi ekran açıkken tetiklediği için
  Android heads-up gösterdi. Gerçek tetik kaynağı (sarsıntı/bildirim) gerekir.
- Pil muafiyeti olmadan da sistem çöken sticky servisi ~1 sn'de yeniden başlattı; bu yüzden M1 gözlenmedi.
- Android 14+'da FGS bildirimi kaydırılıp kapatılabiliyor, servis çalışmaya devam ediyor (tasarımdaki "[verify]"
  maddesi doğrulandı).
- Kapsam kararıyla yapılmadı: Doze, yeniden başlatma, 2 saatlik dayanıklılık, pil muafiyetli varyantlar, API 37.

### 5. Sapmalar
İngilizce bölüm 6 (13 madde): `SosStateStore.read()`, ayrı iş olarak `readBlocking`, `StandbyModule`'ün saflık
testinden muaf tutulması, ek yapıcı parametreleri (`batteryExemptNow`, `firstReadTimeoutMs`) ve `awaitIdle()`,
D8 uyarısının Android adaptörleriyle gönderilmesi, katı D3 geri yükleme sırası, `FOREGROUND_SERVICE_IMMEDIATE` ve
nötr bildirim metinleri, kapatılan uyarının yeniden gönderilmesi, incelemeyle eklenen `AppForegroundCallbacks` /
`HostLiveness`, D7 yorumu (C19).

### 6. Öneriler ve takip
1. BT kapanma gecikmesi (en çok ~15 dk): servis çalışırken `BluetoothAdapter.ACTION_STATE_CHANGED` dinlenmesi
   önerilir (öneri; uygulanmadı, kullanıcı kararı gerekir).
2. Kilit ekranı tam ekran uyarısı ve adım 5, gerçek tetik kaynağı gelince cihazda yeniden denenmeli.
3. Takım notları:
   - **Kerem:** `Heartbeat` (D9), Fake 105. satır (D9a), `VictimSosService` gövdesi, `AppContainer` 3 satır ve import
     sırası (N7), WorkManager artık yalnızca afetzede cihazlarda da çalışıyor ve yorumlar güncellendi (D14);
     `LocalDataMaintenance.kt`, manifest ve `SosController`/`SosState` KDoc'undaki eski yorumlar bırakıldı.
   - **Cansu:** `ensureChannel()` public oldu; `AppContainer.kt` 189. satır eski yorum; titreşim #7'nin mi sorusu;
     N8; BT'siz emülatörde debug tetik D8 ile nöbeti Kapalı yapar.
   - **Ömer Faruk:** D22: #5 `sosController.state`'i izler, Standby iken sensörü kaydeder; kanca yok.
   - **OSP-88 ifadesi:** sessionId'yi #4 üretir (D10); #9 BLE'yi yalnızca `SosBroadcaster`'dan sürer (L4).
4. PR öncesi: OSP-91 önce birleşirse main üzerine rebase edilecek.
