# OSP-86 Tasarım Notu: Afetzede Hazırlık Kontrol Listesi

Jira: OSP-86 (Sprint 5 kartı #3, FR-V-04, epic E1). Temel: main 97256bb = OSP-84 (#1; manifest,
`SosController`, boş `strings_readiness.xml`) + OSP-92 (#7, Cansu; Afetzede SOS arayüzü, `VictimSosRoute`,
`SosViewModel`, `ui/common` bileşenleri) + OSP-85 (#2; şifreli Room DB, bu kartı etkilemez). Devam: OSP-87 (gerçek nöbetçi servis aynı kapıyı çağırır; koddaki TODO'larda "#4" diye geçen kart olduğu varsayıldı).

## 1. Amaç ve kapsam
- Deprem öncesinde Afetzede'nin nöbet (Standby) ve BLE SOS için gereken her çalışma zamanı iznini, donanım
  yeteneğini ve güç kısıtlamasını tek ekranda görmesi; her satırda bağımsız Hazır/Eksik durumu ve doğru
  sistem ayarına giden tek dokunuşluk eylem. Liste her `onResume`'da kendiliğinden yenilenir.
- Saf, JVM'de test edilen bir **hazırlık kapısı** (`StandbyGate`): "Nöbet başlayabilir mi, hangi engelleyici
  maddeler eksik?" Afetzede ana ekranındaki "Nöbeti başlat" bu kapıdan geçer; eksikse listeye yönlendirir,
  hazırsa mevcut `SosController`'a (şimdilik `FakeSosController`) `SosEvent.StartStandby` gönderir.
  Standby'dayken "Nöbeti durdur" `StopStandby` gönderir.
- Android 14+'da `connectedDevice` ön plan servisi BT izni olmadan `startForeground` çağırırsa
  `SecurityException` atar; kapı bunu UI'da (bu kart) ve serviste (OSP-87) önler.
- EN/TR metinlerin tamamı `strings_readiness.xml` içinde.

Kapsam dışı: nöbetçi servisin kendisi (OSP-87), BLE yayını (#9), deprem bildirimi işleme (#5), tam ekran
uyarı ekranı (#7, OSP-92'de yapıldı), mikrofon isteği (E7). Manifest, sürüm kataloğu ve `build.gradle.kts`
değişmez (bkz. §4).

## 2. Madde tablosu
Durumlar: `READY`, `MISSING`, `WARNING`, `NOT_APPLICABLE`, `UNKNOWN`, `DEFERRED`. "Engeller" sütunu
`GatePurpose.USER_START` içindir; `SERVICE_START` yalnızca 1. maddede engeller (§3.3).

| # | `ReadinessItemId` | Kontrol (API) | Durum kuralı | Engeller | Eylem (sırayla denenen hedefler) |
|---|---|---|---|---|---|
| 1 | `BLUETOOTH_PERMISSIONS` | 31+: `checkSelfPermission` BLUETOOTH_ADVERTISE + SCAN + CONNECT. 26–30: `BLUETOOTH`/`BLUETOOTH_ADMIN` kurulumda verilir | 31+: üçü de verildiyse READY, değilse MISSING. 26–30: READY ("kurulumda verildi") | Evet (her iki amaç) | 31+: üçünü tek `RequestMultiplePermissions` ile iste (aynı "Yakındaki cihazlar" grubu, tek diyalog). Kalıcı ret → `ACTION_APPLICATION_DETAILS_SETTINGS` |
| 2 | `BLUETOOTH_RADIO` | `BluetoothManager.adapter?.isEnabled` (31+'da CONNECT gerekmez; SDK 37 stub'ı yalnızca ≤R için `BLUETOOTH` der) | Açık → READY; kapalı / açılıyor / kapanıyor → MISSING; adaptör yok → NOT_APPLICABLE (8. madde uyarır) | Evet | `BluetoothAdapter.ACTION_REQUEST_ENABLE` (31+'da CONNECT ister; yalnızca CONNECT verilmişse sunulur) → `Settings.ACTION_BLUETOOTH_SETTINGS`. `adapter.enable()` hiç çağrılmaz (33+'da uygulamalara kapalı) |
| 3 | `LOCATION` | 26–30: `ACCESS_FINE_LOCATION`. 31+: manifestte `maxSdkVersion="30"` + SCAN `neverForLocation` → izin bu uygulama için yok | 31+: NOT_APPLICABLE (`_desc_na`). 26–30: verildiyse READY, değilse MISSING (`_desc_legacy`) (Karar 3) | **Hiçbir zaman** (`blocks` iki amaçta da boş) | 26–30: `RequestPermissions(ACCESS_FINE_LOCATION)` (COARSE manifestte yasak; 31 öncesinde FINE tek başına istenebilir). Kalıcı ret → `ACTION_APPLICATION_DETAILS_SETTINGS`. 31+: yok |
| 4 | `NOTIFICATIONS` | `NotificationManagerCompat.areNotificationsEnabled()` (33+'da POST_NOTIFICATIONS iznini de yansıtır) | true → READY, false → MISSING | Evet (Karar 1) | 33+ ve izin verilmemiş: `POST_NOTIFICATIONS` iste; kalıcı ret, izin var ama bildirim kapalı veya <33 → `ACTION_APP_NOTIFICATION_SETTINGS` + `EXTRA_APP_PACKAGE` (26+) → app details |
| 5 | `NOTIFICATION_LISTENER` | `NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(packageName)` (26+, izin istemez) | READY/MISSING | **Hayır** (sarsıntı ve manuel SOS çalışır) | 30+: `ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS` + `EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME` (`ComponentName.flattenToString()`) → `ACTION_NOTIFICATION_LISTENER_SETTINGS` (22+) → app details |
| 6 | `FULL_SCREEN_INTENT` | 34+: `NotificationManager.canUseFullScreenIntent()`. <34: kurulumda verilir | 34+: READY/MISSING. <34: READY | Hayır (#7 yüksek öncelikli bildirime düşer) | 34+: `ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT` + `package:` URI → `ACTION_APP_NOTIFICATION_SETTINGS` → app details |
| 7 | `BATTERY_OPTIMIZATION` | `PowerManager.isIgnoringBatteryOptimizations(packageName)` (23+) | true → READY, false → MISSING | Hayır (güçlü öneri) | `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` + `package:` URI (manifestte izin var) → `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` → app details |
| 8 | `BLE_ADVERTISER` | `FEATURE_BLUETOOTH_LE`, adaptör var mı; yalnızca radyo `STATE_ON` iken `adapter.bluetoothLeAdvertiser` ve `isMultipleAdvertisementSupported()` | **Karar 2:** adaptör yok veya LE özelliği yok → WARNING/`UNSUPPORTED`. Radyo açık değil → UNKNOWN ("ölçmek için Bluetooth'u açın"). Radyo açık + yayıncı `null` → WARNING/`UNSUPPORTED` (açık uyarı). Radyo açık + yayıncı var + çoklu yayın `false` → WARNING/`UNCERTAIN` (yumuşak uyarı). Radyo açık + ikisi olumlu → READY | `UNSUPPORTED` engeller (`USER_START`); `UNCERTAIN`/UNKNOWN engellemez | Yok (uyarı metni) |
| 9 | `APP_HIBERNATION` | `PackageManagerCompat.getUnusedAppRestrictionsStatus(ctx)` (androidx.core; 30+'da içeride `isAutoRevokeWhitelisted()` ile hemen döner, 26–29'da Play backport servisine bağlanır, asenkron) | `DISABLED` → READY; `API_30_BACKPORT`/`API_30`/`API_31` → MISSING; `FEATURE_NOT_AVAILABLE` → NOT_APPLICABLE; `ERROR` veya henüz okunmadı → UNKNOWN | Hayır | `IntentCompat.createManageUnusedAppRestrictionsIntent(ctx, pkg)` (`StartActivityForResult` ile; 31+ app details, 30 `AUTO_REVOKE_PERMISSIONS`) → app details. Altında üretici ipuçları (§2.1) |
| 10 | `MICROPHONE` | API çağrısı yok | Her zaman DEFERRED: "E7 (Etkinlik Algılama) ile gelecek" | Hayır | Yok. `RECORD_AUDIO` istenmez (`ManifestComponentsTest` yasaklar) |

Notlar:
- **Hedef zinciri:** Her eylem saf `SettingsTarget` olarak üretilir; UI katmanı bunu sıralı Intent listesine
  çevirir ve `ActivityNotFoundException` alınca sonrakini dener (`BiometricGate` deseni). Hiçbiri açılmazsa
  `readiness_action_failed` gösterilir. `resolveActivity` kullanılmaz, bu yüzden `<queries>` gerekmez.
- **Kalıcı ret:** İstek sonucu reddedilen ve `shouldShowRequestPermissionRationale == false` olan izinler
  ViewModel'de `permanentlyDenied` kümesine girer; o satırın eylemi app details olur. Küme bellekte tutulur:
  süreç yeniden başlayınca ilk dokunuş diyalogsuz anında reddedilir ve eylem app details'e döner (kabul edildi).
- **Play politikası (dürüst not):** `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` doğrudan istek diyaloğu, tam
  ekran intent (Play'de yalnızca arama/alarm uygulamalarına otomatik verilir) ve bildirim dinleyici erişimi
  Play incelemesinde gerekçe ister. Uygulama Play'de yayınlanmayan bir bitirme projesi; manifest kararı OSP-84'te
  alındı (`tools:ignore="BatteryLife"`). Öneri: doğrudan istek diyaloğu kalsın (tek dokunuş, deprem senaryosu
  için gerekçeli); Play'e çıkılırsa yalnızca `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`'e geçilir.
  Kodda istek satırına `@SuppressLint("BatteryLife")` + gerekçe yorumu gerekir (lint kodda da uyarır).
- **Yakalanan istisnalar (`SettingsLauncher`):** `ActivityNotFoundException` (sonraki hedef),
  `SecurityException` (`ACTION_REQUEST_ENABLE` CONNECT'siz) ve `UnsupportedOperationException`
  (`createManageUnusedAppRestrictionsIntent` özellik yokken atar; AAR bayt kodunda doğrulandı). Üçü de
  zincirde sonraki hedefe geçer. BT açma isteğinden hemen önce `checkSelfPermission(CONNECT)` yeniden
  çağrılır (çalışma zamanı güvenliği ve lint `MissingPermission`).

### 2.1 Üretici ipuçları ve cihaz bilgisi
- `ManufacturerTips.forDevice(manufacturer, brand)` (saf): `samsung` → SAMSUNG; `xiaomi`/`redmi`/`poco`
  → XIAOMI; diğer → GENERIC. Karşılaştırma `lowercase(Locale.ROOT)` ile.
- Metinler kesin menü yolu iddia etmez, hepsi "Menü adları sürüme göre değişir" der. Tek eylem
  `ACTION_APPLICATION_DETAILS_SETTINGS`; üreticiye özel gizli Activity'lere derin bağlantı yok (kırılgan).
- Cihaz bilgisi bölümü (K8 verisi için; `SelectionContainer` ile kopyalanabilir): `Build.MANUFACTURER`,
  `Build.MODEL`, `Build.VERSION.RELEASE`, `SDK_INT`, çoklu yayın, genişletilmiş yayın
  (`isLeExtendedAdvertisingSupported`, 26+), yayıncı nesnesi var mı. Radyo kapalıyken üçü "Bilinmiyor".
  18 baytlık paket eski (legacy, 31 bayt) yayına sığdığı için genişletilmiş yayın yalnızca bilgidir.

## 3. Mimari
```
readiness/                   (saf Kotlin, android/androidx import yok — ReadinessPurityTest)
  ReadinessFacts.kt          ham gerçekler: sdkInt, izin kümesi, BT durumu, bildirim, dinleyici, FSI, pil,
                             hibernation, DeviceInfo(manufacturer, brand, model, release, sdkInt)
  ReadinessModel.kt          ReadinessItemId, ReadinessStatus, ItemDetail, SettingsTarget, ReadinessAction,
                             ReadinessItem, ReadinessReport
  ReadinessPermissions.kt    izin adları string sabit olarak ("android.permission.BLUETOOTH_SCAN" …), API sabitleri
  ReadinessEvaluator.kt      fun evaluate(facts, permanentlyDenied): ReadinessReport
  StandbyGate.kt             fun check(facts, purpose): GateResult
  ManufacturerTips.kt
  ReadinessProbe.kt          interface ReadinessProbe { fun snapshot(): ReadinessFacts;
                                                        suspend fun unusedAppRestrictions(): HibernationFact }
  StandbyReadiness.kt        class StandbyReadiness(probe) { fun check(purpose) = StandbyGate.check(probe.snapshot(), purpose) }
readiness/system/
  AndroidReadinessProbe.kt   Context → ReadinessFacts (tek Android bağımlı okuma noktası)
ui/readiness/
  ReadinessViewModel.kt      durum + eylemler; Intent içermez
  ReadinessScreen.kt         Compose liste, ipuçları, cihaz bilgisi, LifecycleResumeEffect, BT alıcısı
  SettingsLauncher.kt        SettingsTarget → Intent zinciri, ActivityResult başlatıcıları
  StandbyControls.kt         ana ekrandaki Başlat / Durdur / Kontrol listesi düğmeleri
ui/victim/VictimRoute.kt     Afetzede alt navigasyonu: OSP-92 VictimSosRoute ↔ kontrol listesi
```

### 3.1 Probe
- `snapshot()` senkron ve suspend değildir; her çağrıda taze okur (önbellek yok), yalnızca uygulama
  `Context`'i ister. Ana iş parçacığında birkaç binder çağrısıdır (tıklama başına bir kez, kabul edilebilir).
- Her Android çağrısı `try/catch (SecurityException)` içindedir; izin okuması hata verirse MISSING,
  donanım okuması hata verirse UNKNOWN döner. Hiçbir okuma uygulamayı çökertmez.
- Hibernation `snapshot()`'ta `HibernationFact.NOT_READ` gelir; ViewModel `unusedAppRestrictions()`'ı ayrıca
  bekler (`ListenableFuture.addListener` + `suspendCancellableCoroutine`, `ContextCompat.getMainExecutor`).
  `ListenableFuture`, androidx.core'un API bağımlılığı (`com.google.guava:listenablefuture:1.0`) ile zaten
  derleme yolunda; yeni bağımlılık yok. Kapı hibernation'ı kullanmaz, bu yüzden senkron kalır.
- `sdkInt`, üretici ve model gerçek olarak dışarıdan gelir; evaluator `Build`'e dokunmaz
  (`unitTests.isReturnDefaultValues = false` olduğundan JVM testinde Android çağrısı hata verir).

### 3.2 Evaluator
`evaluate(facts, permanentlyDenied)` tablodaki kuralları uygular ve her madde için `status`, `detail`
(metin varyantı, ör. `ADVERTISER_UNSUPPORTED` / `ADVERTISER_UNCERTAIN` / `RADIO_OFF`),
`blocks: Set<GatePurpose>` (o anki durumda bu madde hangi amaçları engelliyor; boş küme = engellemiyor)
ve `action` (`RequestPermissions(list)` / `OpenSettings(SettingsTarget)` / `None`) üretir. Liste sırası
tablodaki sıradır. `R` sınıfına dokunmaz; UI `id + detail` → string kaynağı eşlemesini yapar.

### 3.3 Kapı (OSP-87 sözleşmesi)
```kotlin
enum class GatePurpose { USER_START, SERVICE_START }
sealed interface GateResult {
    data object Allowed : GateResult
    data class Blocked(val missing: Set<ReadinessItemId>) : GateResult
}
object StandbyGate { fun check(facts: ReadinessFacts, purpose: GatePurpose): GateResult }
```
- **Tek kaynak:** kapı kendi kuralını tutmaz; `evaluate(facts, emptySet())` çağırır ve
  `items.filter { purpose in it.blocks }` kümesini döndürür. Engelleme kuralı yalnızca evaluator'dadır;
  UI'daki "Gerekli" etiketi de aynı `blocks` alanından (`USER_START in blocks` ya da satırın engelleyebilir
  maddelerden olması) gelir.
- `USER_START` engelleyicileri: `BLUETOOTH_PERMISSIONS` (MISSING), `BLUETOOTH_RADIO` (MISSING),
  `BLE_ADVERTISER` (yalnızca `UNSUPPORTED`: adaptör/LE özelliği yok ya da radyo açıkken yayıncı `null`;
  Karar 2), `NOTIFICATIONS` (MISSING, Karar 1). Diğer maddeler (konum dahil) yalnızca uyarır.
- `SERVICE_START` engelleyicisi: yalnızca `BLUETOOTH_PERMISSIONS`. Android 14+'da `connectedDevice` türü,
  önkoşul listesinden en az bir iznin verilmiş olmasını ister; bu manifestte o listeden yalnızca BT çalışma
  zamanı izinleri var (`CHANGE_NETWORK_STATE` vb. yok). Kapı daha katı davranıp üçünü ister ve 31–33'te de
  uygular (orada çökme yok ama yayın başarısız olur). Radyo kapalılığı serviste engel değildir: OSP-87
  START_STICKY yeniden başlatmasında nöbeti radyo yüzünden düşürmemeli; bu karar OSP-87'nindir.
- `UNKNOWN`, `NOT_APPLICABLE`, `DEFERRED` durumundaki maddelerin `blocks` kümesi her zaman boştur.
- OSP-87 kullanımı (UI'sız, Service bağlamında, `startForeground`'dan önce):
  `when (container.standbyReadiness.check(GatePurpose.SERVICE_START)) { Allowed -> startForeground(...); is Blocked -> stopSelf() }`.
- Not: kullanıcı Ayarlar'dan bir çalışma zamanı iznini geri alınca Android süreci öldürür; START_STICKY
  yeniden başlatmasında çökmeyi önleyen tam olarak bu kontroldür.

### 3.4 ViewModel
`ReadinessViewModel(probe: ReadinessProbe, sosController: SosController)`:
- `state: StateFlow<ReadinessUiState>` = `report`, `blockedBy: Set<ReadinessItemId>?` (başlatma reddedildiyse
  listede başlık bandı), `canStartStandby`.
- `refresh()`: `snapshot()` + son hibernation değeri → `evaluate`; ardından hibernation'ı yeniden okur.
- `onPermissionsResult(denied: Set<String>, permanentlyDenied: Set<String>)` → kümeyi günceller, `refresh()`.
- `startStandby(): Boolean` — taze `snapshot()` ile `StandbyGate.check(USER_START)`; `Allowed` →
  `sosController.send(SosEvent.StartStandby)`, true; `Blocked` → `blockedBy` ayarlanır, false (UI listeye geçer).
- `stopStandby()` → `send(SosEvent.StopStandby)`.
- Intent, `Context` veya `R` içermez; JVM'de sahte probe ve kayıt tutan sahte `SosController` ile test edilir.
- **Neden `SosViewModel` değil:** OSP-92'nin `SosViewModel`'i düğmeleri olaylara çeviren ince bir katmandır ve
  Cansu'nundur. Kapıyı oraya koymak kurucusuna probe eklemeyi, `AppContainer.newSosViewModel()` ve
  `SosViewModelTest`'i değiştirmeyi gerektirir; ayrıca "engellendi → listeye git + bant" durumu hazırlık
  akışına aittir. Bu yüzden `startStandby()`/`stopStandby()` `ReadinessViewModel`'dedir ve `SosViewModel`'e
  dokunulmaz. OSP-87'de gerçek başlatma servise geçince yalnızca bu iki metodun gövdesi değişir.
- **OSP-92 debug yardımcıları:** `SosViewModel.debugTriggerCountdown()` kapıdan geçmeden `StartStandby` +
  `Trigger(SHAKE)` gönderir, `debugStopStandby()` nöbeti kapatır. Düğmeleri yalnızca `src/debug`'daki
  `DebugSosTriggerButton`'da; `src/release` sürümü boştur, yani release'te UI'dan erişilemez. Öneri: olduğu gibi
  kalsın. Amacı BT'siz emülatörde geri sayımı denemektir; kapıya bağlamak onu emülatörde işe yaramaz yapar.
  Kapı kullanıcı akışının güvenliğidir, debug aracının değil. Fiziksel cihaz testinde (§6.3) yalnızca gerçek
  "Nöbeti başlat" düğmesi kullanılır. Gerçek "Nöbeti durdur" geldikten sonra `debugStopStandby` gereksizleşir;
  kaldırmak Cansu'nun kararıdır.

### 3.5 Ekran, yenileme ve navigasyon
- `LifecycleResumeEffect(Unit) { vm.refresh(); alıcıyı kaydet; onPauseOrDispose { alıcıyı kaldır } }`
  (`BiometricGate` ile aynı API; lifecycle-runtime-compose 2.11.1 mevcut). İzin diyaloğu ve ayar ekranları
  Activity'yi duraklattığı için dönüşte otomatik yenilenir; ActivityResult geri çağrıları da `refresh()` çağırır.
- Canlı BT: ekran açıkken `ContextCompat.registerReceiver(ctx, receiver,
  IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)`; her yayında
  `refresh()`. Gerekçe: bildirim panelinden Bluetooth açıp kapamak `onPause` üretmez. Yayın 31+'da izin
  istemez (stub yalnızca ≤R için `BLUETOOTH` der); korumalı sistem yayını olduğu için NOT_EXPORTED ile de
  gelir (cihazda doğrulanacak, §6.3).
- İzin istekleri `rememberLauncherForActivityResult(RequestMultiplePermissions())`; rationale kontrolü
  `LocalActivity.current` (activity-compose 1.13.0; AAR'da `LocalActivityKt` doğrulandı) ile. BT açma ve hibernation `StartActivityForResult` ile.
- **Navigasyon (OSP-92 sonrası):** kütüphane yok. Bugün `MainActivity`'nin `victim` lambdası
  `VictimSosRoute(viewModel = sosViewModel, …)` çağırır; `VictimSosRoute` duruma göre Countdown / SosActive
  modal ekranlarını ya da Off/Standby'da `VictimHomeScreen`'i gösterir. Yeni `ui/victim/VictimRoute.kt`
  bunun bir üstüne oturur ve `VictimSosRoute`'u sarar:
  - `rememberSaveable` ile `Home | Readiness`; geçiş `AnimatedContent` + `ui/common/Transitions.kt`
    `stackTransition(rank)` (AppRoot ile aynı ileri/geri animasyonu). Readiness'te `BackHandler` Home'a döner.
  - **SOS önceliği:** Readiness yalnızca `sosState` Off veya Standby iken çizilir. Liste açıkken geri sayım
    başlarsa (Standby'da sarsıntı) `VictimRoute` hemen `VictimSosRoute`'u gösterir ve
    `LaunchedEffect(sosState)` Readiness bayrağını sıfırlar; "İyi misiniz?" ekranı hiçbir zaman listenin
    arkasında kalmaz.
  - `startStandby()` false dönerse Readiness'e geçilir (bant `blockedBy` ile).
  - `AppRoot.kt` değişmez; `MainActivity`'de yalnızca `VictimSosRoute(...)` çağrısı `VictimRoute(...)` olur.
- **Düğmelerin yeri:** `StandbyControls` (yeni, `ui/readiness/`): Off → "Nöbeti başlat"; Standby →
  "Nöbeti durdur"; her ikisinde "Hazırlık kontrol listesi". `VictimHomeScreen` zaten yalnızca Off/Standby'da
  gösterildiği için Countdown'da `StopStandby` sorunu doğal olarak oluşmaz. Yuva iki dosyadan geçer:
  - `VictimSosRoute`: `standbyControls: @Composable () -> Unit = {}` parametresi, `VictimHomeScreen`'e aktarılır.
  - `VictimHomeScreen`: aynı adlı yuva, `victim_hold_hint` metninden sonra ve mod değiştirme engel metni /
    `ChangeModeButton`'dan önce çizilir (Standby'da "Nöbet açık, mod için kapatın" yazısının hemen üstünde
    "Nöbeti durdur" durur). Varsayılan `{}` olduğundan mevcut çağrılar ve testler değişmez; mevcut
    `debugTrigger` yuvasıyla aynı desen.
  Kontrol listesinin altında da `canStartStandby` iken aynı "Nöbeti başlat" düğmesi vardır.
- **Görünüm (OSP-92 ile tutarlı):** `ConnectScreenBackground` + `CenteredScrollColumn` + `ConnectCard`
  (`ui/common/ConnectCard.kt`), başlıkta `VictimRoleHeader` (`CompactHeader.kt`), bant için `ErrorBanner`
  (`ConnectBrand.kt`), renkler `ConnectPalette` (`ui/theme/Color.kt`). Durum rozeti yeni ve küçük bir
  `ReadinessStatusChip` (ReadinessScreen içinde, private): engelleyen MISSING/`UNSUPPORTED` →
  `Danger`/`DangerBackground`; engellemeyen MISSING/WARNING → `WarningText`/`WarningBackground`; READY →
  `Primary`; UNKNOWN/NOT_APPLICABLE/DEFERRED → `TextMuted`. Paletin yeşili yok; durum her zaman metinle de
  yazılır (yalnızca renge dayanılmaz). `SosStatusChip` ikili (aktif/pasif) olduğu için yeniden kullanılmaz.
  Düğmeler ≥48 dp, satırlar TalkBack için tek cümle okunur (`readiness_row_a11y`).

### 3.6 AppContainer
```kotlin
// OSP-86: hazırlık okuması; OSP-87 servisi de bunu kullanır.
val readinessProbe: ReadinessProbe by lazy { AndroidReadinessProbe(appContext) }
val standbyReadiness by lazy { StandbyReadiness(readinessProbe) }
fun newReadinessViewModel() = ReadinessViewModel(probe = readinessProbe, sosController = sosController)
```
OSP-85 sonrası kurucu `AppContainer(context, localData)`; ekleme bundan etkilenmez (`appContext` ve
`sosController` aynı). `MainActivity`: OSP-92'nin `SosViewModel` desenini izler; `victim` lambdasında
`val readinessViewModel: ReadinessViewModel = viewModel(factory = viewModelFactory { initializer {
container.newReadinessViewModel() } })` ve ikisi `VictimRoute`'a verilir. Yalnızca Afetzede dalında oluşur.

## 4. Dosyalar
| Dosya | Durum | Not |
|---|---|---|
| `readiness/*.kt`, `readiness/system/AndroidReadinessProbe.kt` | Yeni | §3 |
| `ui/readiness/{ReadinessViewModel,ReadinessScreen,SettingsLauncher,StandbyControls}.kt` | Yeni | |
| `ui/victim/VictimRoute.kt` | Yeni | Home ↔ Readiness, `VictimSosRoute`'u sarar |
| `res/values{,-tr}/strings_readiness.xml` | Doldurulur | OSP-84 bu karta ayırdı |
| `test/.../readiness/{ReadinessEvaluatorTest,StandbyGateTest,ManufacturerTipsTest,ReadinessPurityTest}.kt` | Yeni | |
| `test/.../ui/readiness/ReadinessViewModelTest.kt`, `test/.../security/ReadinessStringsParityTest.kt` | Yeni | |
| `AppContainer.kt` | Değişir (+3 satır) | OSP-84/73/85/92 paylaşımlı |
| `MainActivity.kt` | Değişir (victim lambdası: 1 ViewModel + `VictimSosRoute` → `VictimRoute`) | |
| `ui/sos/VictimSosRoute.kt` | Değişir (1 yuva parametresi + aktarma) | Cansu (OSP-92) |
| `ui/victim/VictimHomeScreen.kt` | Değişir (1 yuva parametresi + 1 çağrı) | Cansu (OSP-92) |
| `AppRoot.kt`, `SosViewModel.kt`, `DebugSosTriggerButton.kt` (debug/release), `ui/common/*`, `ui/theme/*`, `strings_sos.xml`, `AndroidManifest.xml`, `libs.versions.toml`, `build.gradle.kts` | **Değişmez** | |

- Manifest: gereken tüm izinler OSP-84'te var (ADVERTISE/SCAN/CONNECT, legacy BT ≤30, FINE_LOCATION ≤30,
  POST_NOTIFICATIONS, USE_FULL_SCREEN_INTENT, REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, dinleyici servisi).
  `<queries>` yok ve gerekmez (§2 hedef zinciri). 97256bb'de yeniden kontrol edildi: OSP-92/85'in manifest
  farkı yalnızca `android:icon`/`roundIcon` ve WorkManager otomatik başlatıcısını kaldıran
  `InitializationProvider` girdisidir; izin veya bileşen değişmedi.
- Bağımlılık: yok. `PackageManagerCompat`, `IntentCompat.createManageUnusedAppRestrictionsIntent`,
  `UnusedAppRestrictionsConstants`, `NotificationManagerCompat.getEnabledListenerPackages` androidx.core
  1.19.1'de mevcut (`core-ktx` üzerinden sınıf yolunda, AAR'dan doğrulandı). OSP-85 Room, SQLCipher, sqlite
  ve WorkManager'ı `implementation` yaptı (+KSP/Room eklentileri); bunlar androidx.core'u düşüremez (Gradle en
  yüksek sürümü seçer) ve bu kart hiçbirini kullanmaz. Katalog farkı yalnızca yorum satırlarıdır.
- `victim_home_placeholder` ("Profile, readiness checklist and SOS screens will be added here.") OSP-92'den sonra
  da `strings_sos.xml`'de duruyor ve `VictimHomeScreen`'de gösteriliyor. OSP-86'dan sonra yalnızca "profil"
  kısmı geçerli kalır (SOS ekranları OSP-92'de, liste bu kartta). **Koordinasyon (Karar 4):** dosyalar
  Cansu'nun; OSP-86 bu metne dokunmaz, kullanıcı Cansu'ya bildirecek.
- SOS uyarısı tarafında OSP-92 `SosAlertNotifier` / `SosAlertDelivery` zaten `POST_NOTIFICATIONS` ve
  `canUseFullScreenIntent()` kontrol ediyor (`FULL_SCREEN_INTENT_RUNTIME_SDK = 34`). Probe aynı API'leri ve aynı
  eşiği kullanır ama `ui/sos`'u import etmez (saf paket katman sınırı); sabit `ReadinessPermissions`'ta tekrarlanır.

## 5. Metin kaynakları (`strings_readiness.xml`, EN / TR)
| Anahtar | EN | TR |
|---|---|---|
| `readiness_title` | Readiness checklist | Hazırlık kontrol listesi |
| `readiness_intro` | Check these before an earthquake. Items marked "Required" must be ready to start standby. | Bunları depremden önce kontrol edin. "Gerekli" işaretli maddeler hazır olmadan nöbet başlatılamaz. |
| `readiness_blocked_banner` | Standby could not start. Fix the items marked "Required". | Nöbet başlatılamadı. "Gerekli" işaretli maddeleri tamamlayın. |
| `readiness_status_ready` / `_missing` / `_warning` / `_not_applicable` / `_unknown` / `_deferred` | Ready / Missing / Warning / Not needed / Unknown / Later | Hazır / Eksik / Uyarı / Gerekmiyor / Bilinmiyor / Sonra |
| `readiness_required` / `readiness_recommended` | Required for standby / Recommended | Nöbet için gerekli / Önerilir |
| `readiness_row_a11y` | %1$s: %2$s. %3$s | %1$s: %2$s. %3$s |
| `readiness_bt_permissions_title` / `_desc` | Nearby devices (Bluetooth) permission / Needed to send your SOS over Bluetooth. | Yakındaki cihazlar (Bluetooth) izni / SOS'unuzu Bluetooth ile göndermek için gerekli. |
| `readiness_bt_permissions_install` | Granted at install on this Android version. | Bu Android sürümünde kurulumda verildi. |
| `readiness_bt_radio_title` / `_desc` | Bluetooth is on / Bluetooth must be on for the SOS signal to be sent. | Bluetooth açık / SOS sinyalinin gönderilmesi için Bluetooth açık olmalı. |
| `readiness_bt_radio_no_adapter` | This device has no Bluetooth. | Bu cihazda Bluetooth yok. |
| `readiness_location_title` / `_desc_legacy` | Location permission / Requested on Android 11 and older, where it is used for Bluetooth scanning. Not needed to send your SOS. | Konum izni / Android 11 ve öncesinde istenir; bu sürümlerde Bluetooth taraması için kullanılır. SOS göndermek için gerekmez. |
| `readiness_location_desc_na` | Not needed on Android 12 and newer. | Android 12 ve sonrasında gerekmez. |
| `readiness_notifications_title` | Notifications | Bildirimler |
| `readiness_notifications_desc` | Shows the standby notification and the "I'm OK" or "I need help" alert. | Nöbet bildirimini ve "İyiyim" ya da "Yardım Lazım" uyarısını gösterir. |
| `readiness_listener_title` / `_desc` | Earthquake alert access / Optional. Starts the countdown when an official earthquake alert arrives. Shake and manual SOS work without it. | Deprem uyarısı erişimi / İsteğe bağlı. Resmi deprem uyarısı gelince geri sayımı başlatır. Sarsıntı ve manuel SOS bu erişim olmadan da çalışır. |
| `readiness_listener_restricted` | If the switch is greyed out, open App info, then the ⋮ menu, and allow restricted settings. Menu names vary by version. | Anahtar soluk görünüyorsa Uygulama bilgisi'ni açın, ⋮ menüsünden kısıtlı ayarlara izin verin. Menü adları sürüme göre değişir. |
| `readiness_fsi_title` / `_desc` | Full-screen alerts / Shows the alert over the lock screen. Without it, a high-priority notification is shown. | Tam ekran uyarılar / Uyarıyı kilit ekranının üstünde gösterir. Yoksa yüksek öncelikli bildirim gösterilir. |
| `readiness_battery_title` / `_desc` | Battery optimization off / Keeps standby running for hours without being stopped. | Pil optimizasyonu kapalı / Nöbetin saatlerce durdurulmadan çalışmasını sağlar. |
| `readiness_advertiser_title` | Bluetooth LE broadcast support | Bluetooth LE yayın desteği |
| `readiness_advertiser_ready` | This phone can broadcast SOS signals. | Bu telefon SOS sinyali yayınlayabilir. |
| `readiness_advertiser_unsupported` | This phone cannot broadcast Bluetooth LE signals. Standby cannot send an SOS from this phone. | Bu telefon Bluetooth LE sinyali yayınlayamıyor. Nöbet bu telefondan SOS gönderemez. |
| `readiness_advertiser_uncertain` | The phone reports limited broadcast support. SOS broadcast may not work. | Telefon sınırlı yayın desteği bildiriyor. SOS yayını çalışmayabilir. |
| `readiness_advertiser_radio_off` | Turn on Bluetooth to check. | Kontrol için Bluetooth'u açın. |
| `readiness_hibernation_title` / `_desc` | Pause app if unused: off / Stops Android from pausing CONNECT or removing its permissions after months without use. | Kullanılmıyorsa duraklat: kapalı / Android'in CONNECT'i aylarca kullanılmadığında duraklatmasını veya izinlerini kaldırmasını önler. |
| `readiness_microphone_title` / `_desc` | Microphone / Will come with Activity Detection (E7). Not requested now. | Mikrofon / Etkinlik Algılama (E7) ile gelecek. Şimdi istenmez. |
| `readiness_action_allow` / `_open_settings` / `_turn_on` / `_app_settings` | Allow / Open settings / Turn on / Open app settings | İzin ver / Ayarları aç / Aç / Uygulama ayarlarını aç |
| `readiness_action_failed` | Settings could not be opened on this device. | Bu cihazda ayarlar açılamadı. |
| `readiness_tips_title` | Manufacturer battery tips | Üretici pil ipuçları |
| `readiness_tip_samsung` | Samsung (One UI): in Battery settings, add CONNECT to "Never sleeping apps", and set the app's battery usage to "Unrestricted". Menu names vary by version. | Samsung (One UI): Pil ayarlarında CONNECT'i "Hiç uyumayan uygulamalar"a ekleyin ve uygulamanın pil kullanımını "Kısıtlamasız" yapın. Menü adları sürüme göre değişir. |
| `readiness_tip_xiaomi` | Xiaomi / Redmi / POCO (MIUI, HyperOS): in App info, turn on "Autostart" and set battery saver to "No restrictions". Menu names vary by version. | Xiaomi / Redmi / POCO (MIUI, HyperOS): Uygulama bilgisi'nde "Otomatik başlat"ı açın ve pil tasarrufunu "Kısıtlama yok" yapın. Menü adları sürüme göre değişir. |
| `readiness_tip_generic` | Some phones stop background apps. In App info, allow background activity or choose "Unrestricted" battery use. Menu names vary by manufacturer. | Bazı telefonlar arka plandaki uygulamaları durdurur. Uygulama bilgisi'nde arka plan etkinliğine izin verin veya pil kullanımını "Kısıtlamasız" yapın. Menü adları üreticiye göre değişir. |
| `readiness_device_title` | Device info | Cihaz bilgisi |
| `readiness_device_model` / `_android` | Model: %1$s %2$s / Android %1$s (API %2$d) | Model: %1$s %2$s / Android %1$s (API %2$d) |
| `readiness_device_multi_adv` / `_ext_adv` / `_advertiser` | Multiple advertisement: %1$s / Extended advertising: %1$s / LE advertiser: %1$s | Çoklu yayın: %1$s / Genişletilmiş yayın: %1$s / LE yayıncı: %1$s |
| `readiness_value_yes` / `_no` / `_unknown` | Yes / No / Unknown | Evet / Hayır / Bilinmiyor |
| `readiness_start_standby` / `readiness_stop_standby` / `readiness_open_checklist` | Start standby / Stop standby / Readiness checklist | Nöbeti başlat / Nöbeti durdur / Hazırlık kontrol listesi |
| `readiness_back` | Back | Geri |

Tablo okuma kuralı: bir satırda birden çok anahtar varsa ` / ` ayırıcısı anahtarları ve metinleri aynı sırayla
ayırır (metinlerin içinde eğik çizgi yoktur). `_desc` gibi kısa yazımlar ilk anahtarın önekini sürdürür.

**XML kaçışları:** `strings_*.xml` içinde kesme işareti `\'` ve çift tırnak `\"` olarak yazılmalıdır
(`SOS\'unuzu`, `I\'m OK`, `\"Required\"`); aksi halde aapt hata verir ya da karakteri sessizce siler.
`ReadinessStringsParityTest` ham XML'de kaçışsız `'` ve `"` olmadığını da denetler.

Samsung/Xiaomi Türkçe menü adları cihazın kendi çevirisiyle birebir aynı olmayabilir; metin bu yüzden
"Menü adları sürüme göre değişir" der. Fiziksel cihazda görülen gerçek adlar rapora yazılır.

## 6. Test planı
### 6.1 JVM birim testleri (Robolectric yok)
`ReadinessEvaluatorTest` (sahte `ReadinessFacts` oluşturucusu ile):
1. API 30: BT izinleri READY (kurulum), istek eylemi yok; API 31/37: üçü yoksa MISSING + `RequestPermissions` (3 izin).
2. 31+: ADVERTISE + CONNECT var, SCAN yok → MISSING (satır üçünü ister).
3. İzinler tamam, radyo kapalı → `BLUETOOTH_RADIO` MISSING; 31+'da CONNECT varsa eylem `BLUETOOTH_ENABLE_REQUEST`, yoksa `BLUETOOTH_SETTINGS`.
4. Adaptör yok → radyo NOT_APPLICABLE, `BLE_ADVERTISER` WARNING/`UNSUPPORTED`; `FEATURE_BLUETOOTH_LE` yok → aynı.
5. Radyo kapalı / açılıyor → `BLE_ADVERTISER` UNKNOWN (yanlış donanım uyarısı yok); radyo açık + yayıncı null → WARNING/`UNSUPPORTED`; radyo açık + yayıncı var + çoklu yayın false → WARNING/`UNCERTAIN`; ikisi olumlu → READY (Karar 2).
6. Konum: 31+ NOT_APPLICABLE + `_desc_na`, eylem yok; 30 ve 26'da izin yok → MISSING + `RequestPermissions(ACCESS_FINE_LOCATION)`, verildiyse READY; 30'da kalıcı ret → app details; her durumda `blocks` boş.
7. Bildirim: 33+ izin yok → `RequestPermissions(POST_NOTIFICATIONS)`; 32'de kapalı → `APP_NOTIFICATION_SETTINGS`; 33+ kalıcı ret → `APP_NOTIFICATION_SETTINGS` (oradaki anahtar 33+'da izni de verir).
8. Dinleyici yok → MISSING, engellemez; 29'da hedef `NOTIFICATION_LISTENER_SETTINGS`, 30+'da `…_DETAIL`.
9. FSI: 33'te READY; 34'te `canUseFullScreenIntent=false` → MISSING + `MANAGE_FULL_SCREEN_INTENT`.
10. Pil: optimize ediliyor → MISSING + `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
11. Hibernation: her `UnusedAppRestrictionsConstants` değeri (0–5) ve `NOT_READ` → doğru durum.
12. Mikrofon her API'de DEFERRED; madde sırası tablo sırası; her `ReadinessItemId` raporda tam bir kez.

`StandbyGateTest`:
1. Hepsi hazır → `Allowed` (API 26, 30, 31, 34, 37).
2. 34+: BT izni yok → iki amaçta da `Blocked({BLUETOOTH_PERMISSIONS})`.
3. İzin var, radyo kapalı → `USER_START` Blocked({RADIO}), `SERVICE_START` Allowed.
4. Yalnızca dinleyici, FSI, pil, hibernation, konum eksik → `Allowed` (dinleyici reddi nöbeti engellemez); API 30'da konum MISSING iken iki amaç da `Allowed`.
5. Adaptör yok, LE özelliği yok, radyo açık + yayıncı null → USER_START Blocked({BLE_ADVERTISER}), SERVICE_START Allowed; `UNCERTAIN` ve UNKNOWN → Allowed.
6. Bildirim kapalı → USER_START Blocked({NOTIFICATIONS}), SERVICE_START Allowed.
7. Birden çok eksik → küme hepsini içerir.

Diğerleri:
- `ManufacturerTipsTest`: `samsung`, `Samsung`, `Xiaomi`, marka `Redmi`/`POCO`, `Google`, boş dize → GENERIC; Türkçe yerel ayarda `"XIAOMI".lowercase(Locale.ROOT)`.
- `ReadinessPurityTest`: `readiness/` kök dosyaları (alt klasör `system/` hariç) `android.`/`androidx.` import etmez (`ProtocolPurityTest` deseni).
- `ReadinessStringsParityTest`: `values/` ve `values-tr/strings_readiness.xml` anahtar kümeleri eşit, boş metin yok, biçim argümanları (`%1$s`, `%2$d`) eşleşir, kaçışsız `'`/`"` yok.
- `ReadinessViewModelTest` (`SosViewModelTest` / `AppModeViewModelTest` deseni, `StandardTestDispatcher` + `setMain`): eksik izinle `startStandby()` false döner, `StartStandby` gönderilmez, `blockedBy` dolar; hazırken true ve tam bir `StartStandby`; `stopStandby()` → `StopStandby`; BT izni ve API 30'da konum izni kalıcı ret sonrası eylem app details; API 30'da konum eksikken `startStandby()` yine true; hibernation geç gelince rapor güncellenir; `refresh()` probe'u her çağrıda yeniden okur.

### 6.2 Manifest ve mevcut testler
`ManifestComponentsTest` (OSP-85'in WorkManager testi dahil) değişmeden geçmeli (manifeste dokunulmadığının
kanıtı). `SosViewModelTest` ve androidTest `SosScreensTest` değişmeden derlenmeli (yuvalar varsayılanlı).

### 6.3 Fiziksel cihaz (her adım: yap → beklenen)
Mümkünse bir Android 14+ (tercihen Samsung veya Xiaomi) ve bir Android 12/13 cihaz; API 26–30 için emülatör.
1. Temiz kurulum, Afetzede modu, "Nöbeti başlat" → çökme yok, kontrol listesi açılır, bant görünür, BT izni Eksik.
2. BT "İzin ver" → tek "Yakındaki cihazlar" diyaloğu; izin ver → satır Hazır (dönüşte otomatik).
3. İzni iki kez reddet → üçüncü dokunuş uygulama ayarlarını açar; orada ver, geri dön → Hazır.
4. Bildirim panelinden BT kapat (ekran açıkken) → radyo satırı hemen Eksik, yayın desteği Bilinmiyor; "Aç" → sistem diyaloğu → Hazır.
5. Bildirimler: 33+ diyalog; reddedip ayarlardan aç → Hazır.
6. Deprem uyarısı erişimi → dinleyici ayrıntı sayfası (CONNECT seçili) açılır; ver → Hazır. Vermeden nöbet başlatılabilmeli. Sideload APK'da anahtar soluksa "kısıtlı ayarlar" yolunu dene ve sonucu yaz.
7. 34+: tam ekran intent sayfası açılır; kapat/aç → durum her dönüşte doğru.
8. Pil → sistem "optimizasyonu yoksay" diyaloğu; izin ver → Hazır. Samsung'da "Kısıtlamasız" seçmek de Hazır yapmalı (gözlemi yaz).
9. Hibernation → uygulama bilgisi; "Kullanılmıyorsa duraklat"ı kapat → Hazır.
9a. Emülatör API 30: Konum satırı Eksik, "İzin ver" → sistem konum diyaloğu; ver → Hazır. Reddederken de "Nöbeti başlat" çalışır (konum engellemez); iki kez reddet → uygulama ayarları açılır. API 31+ cihazda satır "Android 12 ve sonrasında gerekmez".
10. Üretici ipucu cihazın markasına uygun; "Uygulama bilgisini aç" çalışır; gerçek menü adlarını rapora yaz.
11. Cihaz bilgisi: model, Android, çoklu/genişletilmiş yayın değerlerini K8 için rapora kopyala.
12. Hepsi hazır → "Nöbeti başlat" → durum Standby, "Nöbeti durdur" görünür; durdur → Off, mod değiştirilebilir.
12a. Standby'da kontrol listesini aç, debug derlemesinde geri sayımı tetikle → "İyi misiniz?" ekranı listenin üstüne gelir; "İyiyim" → ana ekran (liste değil).
12b. Release derlemesinde debug düğmeleri görünmez; tek nöbet yolu gerçek "Nöbeti başlat".
13. Ayarlar'dan BT iznini geri al (süreç ölür), uygulamayı aç → liste Eksik gösterir, çökme yok.
14. Dil Türkçe/İngilizce → tüm metinler çevrili; TalkBack satırı tek cümle okur.

## 7. Kontrol noktaları
Her nokta kendi commit'idir; komutlar `connect-mobile/` kökünde.
- **86.1** Saf model, evaluator, kapı, ipuçları + testleri ve `ReadinessPurityTest`.
  `timeout 900 ./gradlew testDebugUnitTest --tests 'com.connect.mobile.readiness.*'`
- **86.2** EN/TR metinler + `ReadinessStringsParityTest`. `timeout 900 ./gradlew testDebugUnitTest --tests '*ReadinessStringsParityTest'`
- **86.3** `AndroidReadinessProbe`, `StandbyReadiness`, `AppContainer` bağlantısı. `timeout 1500 ./gradlew assembleDebug lintDebug`
- **86.4** `ReadinessViewModel` + testi. `timeout 900 ./gradlew testDebugUnitTest --tests 'com.connect.mobile.ui.readiness.*'`
- **86.5** `ReadinessScreen`, `SettingsLauncher`, canlı BT alıcısı. `timeout 1500 ./gradlew assembleDebug lintDebug`
- **86.6** `VictimRoute`, `StandbyControls`, `VictimSosRoute` + `VictimHomeScreen` yuvaları, `MainActivity`.
  `timeout 1800 ./gradlew assembleDebug assembleDebugAndroidTest testDebugUnitTest lintDebug`
  (androidTest derlemesi `SosScreensTest`'in kırılmadığını gösterir; KSP/Room nedeniyle süre uzadı).
- **86.7** Fiziksel cihaz listesi (§6.3) ve `docs/osp-86-report.md` (K8 cihaz verisi dahil). Son kez
  `timeout 1800 ./gradlew assembleDebug assembleRelease testDebugUnitTest lintDebug` (release: debug
  yardımcısının boş sürümüyle derlendiğinin kontrolü).

## 8. Riskler ve bilinen sınırlar
- `isMultipleAdvertisementSupported()` ve `getBluetoothLeAdvertiser()` radyo kapalıyken false/null döner
  (SDK belgesi yayıncı için bunu açıkça söyler; çoklu yayın için AOSP davranışı, cihazda doğrulanacak). Bu yüzden
  donanım kararı yalnızca radyo `STATE_ON` iken verilir. Bazı cihazlar çoklu yayını yanlış bildirebilir;
  `UNCERTAIN` engellemez, gerçek sonuç #9 yayın hatasından (`AdvertisingError.NOT_SUPPORTED`) gelir.
  Karar 2'nin riski: radyo açıldıktan hemen sonra yayıncı bir an `null` dönerse satır geçici olarak
  `UNSUPPORTED` görünebilir (doğrulanmadı); `ACTION_STATE_CHANGED` sonrası ve her `onResume`'da yeniden
  okunduğu için kalıcı olmaz. Fiziksel cihazda §6.3 adım 4'te gözlenecek.
- Üretici ROM'larında bazı ayar Activity'leri yok veya farklı (özellikle tam ekran intent, dinleyici ayrıntı
  sayfası); zincir genel sayfaya düşer. API 36/37'de bu Intent'lerin davranışı fiziksel cihazda doğrulanmadı.
- Android 13+ "kısıtlı ayarlar": tarayıcı/dosya yöneticisinden kurulan APK'da dinleyici erişimi soluk
  görünebilir; adb/Android Studio kurulumunda genellikle görülmez (doğrulanmadı). Metin kullanıcıyı yönlendirir.
- Kalıcı ret bilgisi bellekte; süreç sonrası ilk dokunuş bir kez boşa gider (§2). İzin diyaloğu seçim
  yapılmadan kapatılırsa da "reddedildi + rationale false" gelebilir; satır erkenden uygulama ayarlarına
  yönlenir. Zararsızdır (izin orada da verilebilir).
- `RECEIVER_NOT_EXPORTED` ile kaydedilen alıcıya `ACTION_STATE_CHANGED` cihazda gelmezse
  `RECEIVER_EXPORTED`'a geçilir (yalnızca sistem yayını dinlenir, veri dönmez); `onResume` yenilemesi her
  durumda yedektir.
- Kontrol anı ile kullanım anı farkı: kullanıcı nöbetteyken Bluetooth'u kapatabilir. Bu UI kapısının işi değil;
  OSP-87 servisi ve #9 yayın hatası ele alır.
- `FakeSosController` kalıcı değildir; süreç ölünce Standby Off'a döner (OSP-87'ye kadar beklenen).
- Pil optimizasyonu ve üretici ayarları nöbetin hayatta kalmasını garanti etmez; dontkillmyapp benzeri
  farklılıklar nedeniyle ölçüm OSP-87'de yapılır.

## 9. Kararlar (2026-11-30)
1. **Nöbet kapısı engelleyicileri:** `USER_START` yalnızca BT izinleri eksik, BT radyosu kapalı, bildirimler
   kapalı ve yayın donanımı `UNSUPPORTED` iken engeller; diğer maddeler yalnızca uyarır. `SERVICE_START` yalnızca
   BT izinleri eksikken engeller. (Gerekçe: bildirim yoksa `SosAlertNotifier.show()` hiçbir şey göstermez ve
   geri sayım sessizce yanlış SOS'a döner.)
2. **Yayın donanımı:** adaptör veya `FEATURE_BLUETOOTH_LE` yok → `UNSUPPORTED`; radyo açık + `bluetoothLeAdvertiser
   == null` → `UNSUPPORTED` (açık uyarı, `USER_START`'ı engeller); radyo açık + yayıncı var +
   `isMultipleAdvertisementSupported() == false` → `UNCERTAIN` (yumuşak uyarı, engellemez); radyo açık değil →
   `UNKNOWN`.
3. **Konum (kartın birebir okunuşu):** API 26–30'da gerçek Hazır/Eksik maddesi; eylem `ACCESS_FINE_LOCATION`
   isteği, kalıcı ret → uygulama ayarları. Nöbeti hiçbir zaman engellemez (`blocks` iki amaçta da boş).
   31+'da NOT_APPLICABLE ("Android 12 ve sonrasında gerekmez").
4. **`victim_home_placeholder`:** OSP-86 dokunmaz; kullanıcı Cansu'ya bildirecek (açık soru değil,
   koordinasyon maddesi; §4).
5. **Sessize alınmış SOS kanalı (inceleme D1, 2026-11-30):** uygulama bildirimleri açık olsa bile `sos_alerts`
   kanalı varsa ve önemi `IMPORTANCE_NONE` ise `NOTIFICATIONS` MISSING sayılır ve `USER_START`'ı engeller
   (`SERVICE_START` değişmez). Kanal henüz yoksa sessize alınmış sayılmaz; okunamazsa UNKNOWN (engellemez).
   Eylem: kanal ayarları → uygulama bildirim ayarları → uygulama bilgisi. Uygulama: `docs/osp-86-report.md` §5.

## Değişiklik günlüğü
- 78fef8a → 97256bb (OSP-92 + OSP-85 sonrası): navigasyon `VictimSosRoute`'u saran `VictimRoute`'a taşındı (SOS
  ekranı önceliği eklendi); yuva `VictimSosRoute` + `VictimHomeScreen`'den geçiyor; Başlat/Durdur
  `ReadinessViewModel`'de kaldı (gerekçe §3.4), OSP-92 debug yardımcıları olduğu gibi bırakıldı; ekran OSP-92
  bileşen ve paletini kullanıyor; `AppContainer`/`MainActivity` bağlantısı yeni kurucu ve `viewModel(factory)`
  desenine uyarlandı; manifest ve bağımlılık "değişiklik yok" iddiası yeniden doğrulandı; `victim_home_placeholder`
  notu eklendi; Soru 2 önerisi değişti (radyo açık + yayıncı null → `UNSUPPORTED`, engeller) ve tablo/§3.3/testler
  ona göre güncellendi; Soru 3 karttan sapmayı ve alternatifi açıkça yazıyor; kontrol noktalarına androidTest ve
  release derlemesi eklendi.
- Kararlar işlendi (2026-11-30): Soru 1–2 onaylandı ve "öneri" işaretleri kaldırıldı; Konum API 26–30'da
  `ACCESS_FINE_LOCATION` isteyen, hiç engellemeyen gerçek madde oldu (tablo, metin, evaluator/kapı/ViewModel
  testleri, emülatör API 30 adımı 9a); `victim_home_placeholder` koordinasyon maddesi oldu; §9 "Kararlar" oldu.
