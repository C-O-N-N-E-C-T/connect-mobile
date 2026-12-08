# OSP-90 — Deprem İvmeölçer Sarsıntı Algılayıcısı ve Beyaz Listeli Bildirim Dinleyicisi

**Jira:** `OSP-90` (`FR-V-07`, `AC-22`, `NFR-SEC-03`, SoW `§29` / `§914`)  
**Sahip:** Ömer Faruk AKKUŞ  
**Durum:** Review düzeltmeleri tamamlandı ve fiziksel cihazda doğrulandı (`HONOR 400 / DNY-NX9`, Android 16 / SDK 36)

---

## 1. Kapsam ve Kilitli Dosya Sınırı

Bu kart, nöbet (`SosState.Standby`) açıkken iki bağımsız otomatik acil durum tetikleyicisini [SosController](../app/src/main/java/com/connect/mobile/sos/SosController.kt) (`OSP-84` / `OSP-87`) ile birleştirir:

1. **İvmeölçer şiddetli sarsıntı algılayıcısı (`ShakeDetector` + `AndroidShakeMonitor`):** Telefon şiddetli ve sürekli deprem sarsıntısı yaşadığında `SosEvent.Trigger(TriggerSource.SHAKE)` gönderir.
2. **Katı beyaz listeli deprem bildirimi dinleyicisi (`EarthquakeNotificationFilter` + `EarthquakeNotificationListener`):** Resmi erken uyarı / deprem bildirimi geldiğinde `SosEvent.Trigger(TriggerSource.NOTIFICATION)` gönderir.

### Manifest Değişikliği ve Kilitli Dosyalar (`ManifestComponentsTest`)
`gradle/libs.versions.toml` ve `app/build.gradle.kts` (`minSdk = 26`, `compileSdk = 37`, `targetSdk = 37`) dosyalarına **dokunulmaz**.
`AndroidManifest.xml` içine ekip onayıyla yalnızca 4 resmi paketi kapsayan `<queries>` bloğu eklenmiştir (`QUERY_ALL_PACKAGES` kullanılmaz; `ManifestComponentsTest.queriesBlockIsRestrictedToVerifiedEarthquakePackages` ile kilitlidir):
- `EarthquakeNotificationListener` manifestte `BIND_NOTIFICATION_LISTENER_SERVICE` ve `exported="false"` ile zaten kayıtlıdır.
- `WAKE_LOCK` izni `AndroidManifest.xml` içinde zaten tanımlıdır (`HIGH_SAMPLING_RATE_SENSORS` yasaklı listede olduğu için örnekleme hızı `>= 5_000 µs` / `<= 200 Hz` ile sınırlandırılır).
- `ReadinessScreen` (`OSP-86`) kullanıcının bildirim erişimini vermesi için `SettingsTarget.NOTIFICATION_LISTENER_DETAIL` / `NOTIFICATION_LISTENER_SETTINGS` zincirini zaten sağlar.

---

## 2. İvmeölçer Şiddetli Sarsıntı Algılayıcısı

### 2.1 Donanım, Yapılandırılabilir Örnekleme ve Pil-Dostu Ekran-Kapalı (Doze) Stratejisi
- **Yapılandırma (`ShakeMonitorConfig`):**
  - `samplingPeriodUs` (varsayılan `20_000` µs = 50 Hz; en küçük `5_000` µs = 200 Hz sınırı).
  - `maxReportLatencyUs` (varsayılan `1_000_000` µs = 1.0 sn non-wake-up donanım FIFO batching).
  - `wakeWindowMs` (varsayılan `15_000` ms = 15 sn sınırlı `PARTIAL_WAKE_LOCK` penceresi).
- **Pil ve Ekran-Kapalı Stratejisi (`AndroidShakeMonitor`):**
  - Sürekli wake-up ivmeölçer (`getDefaultSensor(TYPE_ACCELEROMETER, true)`) bilinçli olarak **kullanılmaz**; aksi hâlde donanım FIFO'su saniyede 1–2 kez CPU'yu uyandırıp pil tüketir.
  - Tüm cihazlarda non-wake-up `TYPE_ACCELEROMETER` (uykuda CPU uyandırmadan sensör-hub tamponuna yazar) + düşük güçlü donanım uyandırma tetikleyicileri **`Sensor.TYPE_MOTION_DETECT` (wake-up)** ve **`Sensor.TYPE_SIGNIFICANT_MOTION`** (`TriggerEventListener`) birlikte kaydedilir. Hareketsiz durumda ikisi de sıfır CPU uyandırması üretir.
  - Herhangi bir uyandırma tetikleyicisi ateşlendiğinde yalnızca `wakeWindowMs` (15 sn) süre sınırlı `PARTIAL_WAKE_LOCK` (`connect:shake-eval`) alınır, `manager.flush(listener)` ile biriken FIFO örnekleri `ShakeDetector`'a kronolojik olarak boşaltılır ve kilit dolmadan 1 sn önce (`14 sn`) ateşlenen tetikleyici uyanıkken yeniden kurulur.
  - **Fail-closed hareketsizlik kuralı:** Uyandırma anında *"öncesinde hareketsizdi"* varsayımı **asla yapılmaz**; `ShakeDetector` yalnızca gerçek gelen örneklerle hareketsizliği doğrular.
- **Yalnızca `Standby` Durumunda Etkin:** `VictimSosService`, `SosController.state` akışını `distinctUntilChanged` ile izleyip sensörü **yalnızca `SosState.Standby` iken** kaydeder; `Off`, `Countdown`, `SosActive` veya `onDestroy()` anında sensör, trigger ve WakeLock serbest bırakılır.
- **Sensör Yoksa Güvenli No-Op:** İvmeölçersiz cihazda uygulama çökmeden çalışmaya devam eder.

### 2.2 5 Katmanlı Hareketsizlik-Ön-Koşullu Sismik Süzgeç (`ShakeDetector` — saf Kotlin)
Berkeley MyShake / Google EEW yaklaşımını izleyen 5 katmanlı yapı, günlük hareketlerin büyük çoğunluğunu (yürüme, merdiven, koşu, masadan alma, kırmızı ışık sonrası toprak yol) azaltırken hem `0.25–0.40g` gerçek AFAD kuvvetli yer hareketi kayıtlarını hem tek yönlü (`1B`) 1 Hz yüksek bina salınımlarını yakalar:

1. **Katman 1 — `dt`-Duyarlı `0.35–5.5 Hz` Bant Geçiren Filtre:**
   - Yüksek geçiren (`0.35 Hz`) sabit yerçekimini çıkarıp 1 Hz yüksek bina salınımını geçirir; alçak geçiren (`5.5 Hz`) 8–15 Hz yol/motor gürültüsünü bastırır. Gerçek `dt` ile hesaplandığı için 25/50/100 Hz hızlarda tutarlıdır; `> 1_000 ms` örnek boşluğunda filtre ve hareketsizlik hazırlığı **fail-closed** sıfırlanır.
2. **Katman 2 — Gerçek Gözlemlenmiş Yüzey Hareketsizliği (`10 × 1000 ms = 10 sn`, `rms <= 0.12 m/s²`), Yönelim Kararlılığı (`<= 12°`) & Saf Dönme Vetosu (`std(|a|) >= 0.08 m/s²`):**
   - Algılayıcı yalnızca sarsıntı öncesinde gerçek örneklerle en az `10 sn` yüzey hareketsizliği (`rms <= 0.12 m/s²`, serbest düşme 0) gözlemlerse hazırlanır ve o anki yerçekimi birim vektörünü kilitler (`90 sn` değerlendirme bütçesi — 6 Şubat 2023 gibi uzun kırılmalı depremlerde 30 sn'den uzun hafif ön titreşim ardından gelen ana S-dalgasını kaçırmaz). Bu eşik masa/komodin gürültüsünü (`~0.01–0.05 m/s²`) geçirirken elde tutulan telefondaki el titremesini eler.
   - Otururken ayağa kalkma veya telefonu masadan/elden `> 12°` çevirme durumunda hazırlık anında iptal edilir. Ayrıca elde bilek çevirme/salınımında yerçekimi yataya sahte ivme gibi yansırken ham vektör uzunluğu `|a|` sabit (`std(|a|) ≈ 0`) kaldığından `minRawMagnitudeStd = 0.08 m/s²` şartı saf dönme yanlış alarmlarını eler.
3. **Katman 3 — Yerçekimine Dik Yatay S-Dalgası Enerjisi (`3 × 1000 ms = 3.0 sn`):**
   - Kilitlenen yerçekimi vektörüne dik yatay bileşende `minHorizontalRms = 0.90 m/s²`, `minHorizontalPeak = 1.50 m/s²`, yatay/dikey oranı `H/V >= 1.15` ve `zeroCrossings >= 2` aranır.
   - Telefon eğik şarj standında dursa bile çalışır; tek yönlü (`1B`) yüksek bina salınımını engellemez, dikey baskın yürüyüş/elde sallama/araç süspansiyon zıplamasını ise bastırır.
4. **Katman 4 — Düzenli Yürüyüş/Merdiven Ritmi Vetosu (`300–720 ms` Dikey Otokorelasyon `<= 0.62`, `rms_v > 0.50 m/s²`):**
   - 3 saniyelik sarsıntı tamponunda `1.39–3.33 Hz` insan adım aralığı gecikmelerinde, anlamlı dikey adım enerjisi (`rms_v > 0.50 m/s²`) bulunduğunda yerçekimi eksenindeki dikey bileşen normalize otokorelasyonu hesaplanır. Sol/sağ adım işaret iptali yaşayan elde sallama ve ceket cebi yürüyüşü dahil düzenli yürüyüş/merdiven ritmi reddedilir; yatay `~2 Hz` 5 katlı bina rezonansları, yatay masa salınımları, düzensiz gerçek depremler (`TK.4624`, ölçekli `TK.0120`) ve `1.0 Hz` yüksek bina salınımı geçer.
5. **Katman 5 — Serbest Düşme Vetosu (`|a| < 3.5 m/s²`, `>= 2` örnek/pencere) + Soğuma (`15_000 ms`):**
   - Fırlatma, merdivenden yuvarlanma ve koşudaki balistik uçuş fazlarını eler; tetik sonrası `15 sn` soğuma ve yeni hareketsizlik şartı uygular.

### 2.3 Bilinen Fiziksel Sınırlar ve Donanım/OEM Notları (Şeffaflık)
- **Tek-ivmeölçer sınırı:** Hiçbir tek-ivmeölçerli algoritma tüm yanlış alarmları **%100 sıfırlamaz** (ör. telefonu masadan eğmeden düz tutup 3–4 sn yatay sallamak ya da kırmızı ışıkta 10 sn bekledikten sonra çok sert yatay savrulmalı bozuk bir yola girmek fiziksel olarak yatay deprem sinyaline benzer; son güvenlik ağı `45 sn` sesli/titreşimli "İyiyim" iptal ekranıdır).
- **Tek yönlü yüksek bina eşiği:** `1.0 Hz` tek yönlü sinüzoidal yüksek bina salınımı `~0.22g` üzerindeki sürekli genliklerde tetikler; daha düşük genlikli uzun periyotlu salınımlar yanlış alarm dengesi gereği eşik altında kalır.
- **Donanım ve ekran-kapalı uyandırma sınırı:** Fiziksel testte (`HONOR 400`, Android 16 / MagicOS) `TYPE_SIGNIFICANT_MOTION` (`sns_smd`) sensörünün tek başına masa üzerindeki yatay sarsıntıda CPU'yu uyandırmadığı doğrudan gözlemlendi; bu nedenle `Sensor.TYPE_MOTION_DETECT` (`wakeUp = true`, Android CDD gereği ~5 sn kesintisiz harekette uyanır, hareketsizken sıfır CPU uyandırması üretir) ana uyandırıcı olarak eklendi, `TYPE_SIGNIFICANT_MOTION` yedek olarak bırakıldı. `TYPE_MOTION_DETECT` sensörü bulunmayan veya non-wake-up ivmeölçer FIFO tamponu `10 sn` hareketsizliği tutamayacak kadar küçük olan cihazlarda ekran kapalıyken algılama sınırlı kalır.
- **Sürekli hareket hâlinde pil davranışı:** Telefon masada/komodinde hareketsizken uyandırma tetikleyicileri **%0 CPU uyandırması** üretir. Ekran kapalıyken uzun süre kesintisiz yürüme/yolculuk sırasında `TYPE_MOTION_DETECT` periyodik yeniden kurma nedeniyle değerlendirme penceresini tekrarlı açabilir; ileriki iyileştirmede hareketsizlik (`TYPE_STATIONARY_DETECT`) geri çekilmesi değerlendirilebilir.
- **OEM arka plan kısıtlaması (`HONOR MagicOS` vb.):** Uygulama alta alındığında OEM'in agresif pil yöneticisi arka plan sensör akışını duraklatabilir; kesintisiz arka plan nöbeti için kullanıcının **Pil optimizasyonu istisnası** ve OEM **Uygulama başlatma → Elle yönet (Arka planda çalış)** ayarını açık bırakması gerekir (ekran açıkken başka uygulamadaysa Android'in standart `setFullScreenIntent` kuralı gereği üstten yüksek öncelikli heads-up bildirim, ekran kilitli/kapalıyken doğrudan tam ekran uyarı gösterilir).
- **Test verisi kaynağı ve lisansı:** `app/src/test/resources/seismic/` altındaki gerçek 6 Şubat 2023 Mw 7.7 kuvvetli yer hareketi kayıtları (`TK.4624`, `TK.0120`) ORFEUS European Strong-Motion Database (ESM, `https://esm-db.eu`) / AFAD-TADAS Türk Ulusal Kuvvetli Yer Hareketi Ağı kaynaklı olup **CC BY 4.0** lisansı ile atıflı kullanılmıştır.

### 2.4 Mimari Karar (ADR): Çoklu-Telefon Bulut/BLE Konsensüsü Yerine Yerel İvmeölçer + Resmi Bildirim Dinleyici
- **Çevrimdışı dayanıklılık (`AC-01`):** Depremde şebeke çökerse bulut konsensüsü geri sayım ulaştıramaz.
- **Tek cihaz (cold-start) gerçeği:** Enkazda veya kırsalda CONNECT yüklü tek telefon varsa "bölgede N telefon daha sallansın" kuralı asla dolmaz.
- **Konum gizliliği (`AC-22`):** Afetzede modu hesapsız ve konum toplamadan çalışır.
- **Birleşik çözüm:** İnternet varsa resmi bildirim/erken uyarı `EarthquakeNotificationListener` üzerinden gelir; internet yoksa yerel ivmeölçer devreye girer. Tetik doğrudan SOS değil `45 sn` sesli/titreşimli **"İyiyim / Yardım Lazım"** geri sayımı başlatır.

---

## 3. Katı Beyaz Listeli Deprem Bildirimi Dinleyicisi (`AC-22`)

### 3.1 Fiziksel Cihazda Doğrulanmış Paket, İmza (SHA-256) ve Kanal Beyaz Listesi

Tüm resmi paketler **Google Play Store** üzerinden fiziksel cihaza (**HONOR DNY-NX9, Android 16 / SDK 36**) kurulup `apksigner verify --print-certs` (build-tools `37.0.0`) ve `adb shell dumpsys notification --noredact` ile canlı doğrulandı:

| Kaynak | Paket Adı | İmza / Sistem Doğrulaması (`AndroidNotificationPackageVerifier`) | Kanal / Ek Koşul |
| :--- | :--- | :--- | :--- |
| **AFAD Acil Çağrı** | `tr.gov.icisleri.afad` (`v1.2.8`) | SHA-256: `2c838aefface6f2b38ea298172343f5b3536bba1e8c7407250d14a57868507fd` (V3.0) | İmza eşleşmesi zorunlu |
| **Deprem AFAD** | `com.afad.deprembilgisistemi` (`v1.0.1`) | SHA-256: `dd0505fdd4759c25f4a0e085a869af3c94fa809dfcbb11fb7a52d7a2ea1fef66` (V3.0) | İmza eşleşmesi zorunlu (`high_importance_channel` tek kanal doğrulandı; hatalı `io.crossplatform.afad.deprem` kaldırıldı) |
| **Kandilli (Rasathane)** | `edu.boun.rasathane` (`v1.0.12`) | SHA-256: `97395bd0bb2b48c44660bd959c13f1453294e6e24371c55ba2c5d78bcc087d16` (V3.0) | İmza eşleşmesi zorunlu |
| **Google Deprem Uyarıları** | `com.google.android.gms` | `FLAG_SYSTEM` veya `FLAG_UPDATED_SYSTEM_APP` zorunlu (canlı `pkgFlags` doğrulandı) | Yalnızca canlı doğrulanan `eew_alert_v2` ve `eew_notification_v2` **birebir** eşleşmesi kabul edilir; sessiz `eew_update` (`mSound=null`) ve diğer tüm kanallar hariç |
| **Sadece Debug Testi** | `com.android.shell` | Yalnızca `BuildConfig.DEBUG == true` | `tag == "connect_test_earthquake"`; **release derlemede kapalıdır** |

#### `minSdk = 26` İmza Doğrulama Uyumluluğu
- **API 28+ (Android 9+):** `PackageManager.hasSigningCertificate(pkg, expectedSha256, CERT_INPUT_SHA256)` kullanılır (APK Signature Scheme v3 sertifika geçmişini / anahtar rotasyonunu otomatik destekler; API 30+ görünürlüğü `<queries>` bloğu ile sağlanır).
- **API 26–27 (Android 8 / 8.1 yedeği):** `GET_SIGNATURES` üzerinden SHA-256 hesaplanıp `MessageDigest.isEqual` ile sabit-zamanlı karşılaştırılır.

### 3.2 Açık Ürün Kararı (Ekiple Konuşulmalı)
- **AFAD / Kandilli uzak veya küçük depremler:** Gerçek cihazda `com.afad.deprembilgisistemi` uygulamasının yalnızca tek genel yüksek öncelikli kanal (`high_importance_channel`) oluşturduğu doğrulandı. `AC-22` gereği bildirim metni (`EXTRA_TEXT`) okunmadığı için büyüklük/mesafe ayrımı yapılmaz; gece uzak/küçük deprem bildirimiyle yanlış alarm riski ekiple ürün kararı olarak değerlendirilmelidir.

### 3.3 `AC-22` Gizlilik ve Yetki Sınırı
- `onNotificationPosted` içinde **yalnızca** `packageName`, `channelId`, `tag`, `key` ve `flags` (`FLAG_GROUP_SUMMARY`, `FLAG_ONGOING_EVENT`) meta verisi okunur.
- `EXTRA_TITLE`, `EXTRA_TEXT`, `EXTRA_BIG_TEXT`, `NotificationCompat.getExtras`, `RemoteInput` veya ham `sbn`/`notification.toString()` **asla okunmaz, saklanmaz, loglanmaz**.
- Beyaz liste dışındaki uygulamaların bildirimleri ilk kontrolde sessizce atlanır; kabul edilen bildirimde dahi loga yalnızca sabit enum adı (`OFFICIAL_AGENCY` / `GMS_EARTHQUAKE_ALERT`) yazılır.

---

## 4. Güvenlik, Thread ve Eşzamanlılık Tasarımı

- **`AndroidShakeMonitor`:**
  - Sensör olaylarını özel arka plan `HandlerThread("ConnectShakeMonitor")` üzerinde işler.
  - Tüm `SensorManager` (`registerListener`, `unregisterListener`, `requestTriggerSensor`, `cancelTriggerSensor`, `flush`) ve `PowerManager.WakeLock` IPC çağrıları `synchronized(lock)` **dışında** yapılır.
  - `stop()` ve `onDestroy()`'da bekleyen yeniden-kurma callback'leri, sensör dinleyicileri, trigger sensörü, WakeLock ve `HandlerThread` sızdırmasız temizlenir.
- **`EarthquakeNotificationListener`:**
  - Sistem Binder iş parçacığında yalnızca `O(1)` bellek içi filtreleme + bloklamayan `SosController.send(...)` yapar; sıfır disk/DB I/O içerir.
- **`VictimSosService`:**
  - `state.map { it == SosState.Standby }.distinctUntilChanged()` toplayarak yalnızca gerçekten `Standby`'a girerken/çıkarken sensörü açıp kapatır.

---

## 5. Doğrulama Sonuçları

1. **JVM Birim Testleri (`.\gradlew testDebugUnitTest --tests "com.connect.mobile.sos.trigger.*" --tests "com.connect.mobile.security.ManifestComponentsTest"`):**
   - `ShakeDetectorTest` (14 test):
     - **Gerçek AFAD 6 Şubat 2023 Mw 7.7 Kuvvetli Yer Hareketi Kayıtları (ESM / TK ağı):**
       - `TK.4624` (Kahramanmaraş, `0.365g` — düz, 40° eğik stand ve 25 Hz alt-örnekleme) → **tetikler**.
       - `TK.4624` `0.25g` ölçekli gerçek dalga formu → **tetikler**; `0.10g` ölçekli → **tetiklemez**.
       - `TK.0120` (Adana, `0.114g` uzak/hasarsız istasyon — düz & eğik) → **tetiklemez**; `0.40g` ölçekli geç gelen ana S-dalgası (`t=56..61s`, `>30 sn` ön titreşim sonrası) → **tetikler**.
     - **Tek yönlü yüksek & orta katlı bina salınımı:** 12 sn hareketsizlik sonrası 1B `1.0 Hz 0.25g` yüksek bina (düz & eğik), `2.0 Hz 0.30g` 5 katlı bina rezonansı (düz & eğik) ve `2.2 Hz` yatay masa salınımı → **tetikler**.
     - **Karşıt günlük hareket tuzakları:** hareket hâlinde yürüme/merdiven/koşu, 12 sn oturup kalkarak yürümeye başlama (yönelim değişimi), 12 sn hareketsizlikten yönelim değişmeden düzenli 2 Hz yürüyüş/merdiven ritmine geçiş (otokorelasyon + H/V), **kırmızı ışıkta 12 sn bekleyip toprak yola girme** (düz & eğik tutucu), uyku sonrası hareketsizlik verisi olmadan uyanma (**fail-closed**), **elde tutma mikro-titremesi ve ±15°/18° bilek çevirme (saf dönme vetosu)**, masadan eline alıp sallama, düşme/çarpma, `>1 sn` boşluk, `NaN`/`Infinity` → **tetiklemez**; soğuma + taze hareketsizlik ve `ShakeMonitorConfig` sınırları doğrulandı.
   - `EarthquakeNotificationFilterTest` (10 test): `tr.gov.icisleri.afad`, `com.afad.deprembilgisistemi`, `edu.boun.rasathane` + `com.google.android.gms` için yalnızca **birebir** `eew_alert_v2` ve `eew_notification_v2` → **tetikler**; `eew_update`, gevşek alt-string kanallar (`earthquake_alerts`, `ANDROID_EEW_CHANNEL` vb.), `io.crossplatform.afad.deprem`, WhatsApp/Gmail, sıradan GMS, sahte/eşleşmeyen imza, `FLAG_GROUP_SUMMARY`, `isOngoing`, release'de `com.android.shell`, 30 sn yinelenme → **reddeder**; davranışsal `dispatch()` gizlilik testi ve `sha256HexToBytes` doğrulaması.
   - `TriggerPurityAndPrivacyTest` (2 test): saf katmanda `android.*`/`androidx.*` yokluğu + genişletilmiş statik gizlilik taraması.
   - `ManifestComponentsTest` (9 test): manifest izin/bileşen kilidi ve `<queries>` bloğunun yalnızca 4 doğrulanmış paketle sınırlı olması (`QUERY_ALL_PACKAGES` yok).
2. **Android Lint & Derleme:**
   - `.\gradlew lintDebug` (SARIF raporunda `sos/trigger`, `VictimSosService` ve `<queries>` için **0 uyarı**), `.\gradlew assembleDebug`, `.\gradlew compileReleaseKotlin` — tümü **BUILD SUCCESSFUL**.
3. **Fiziksel Cihaz Doğrulaması (`HONOR 400 / DNY-NX9`, Android 16 / SDK 36):**
   - [x] **Canlı Play Store APK İmza & Sistem Testi (`AndroidNotificationPackageVerifierTest` — 3/3 GEÇTİ, `0.021s`, 0 atlama):** `<queries>` üzerinden 3 resmi uygulama gerçek V3.0 SHA-256 ile kabul, sahte SHA-256 ile reddedildi; `com.google.android.gms` sistem uygulaması olarak doğrulandı; kendi paketimiz ve `io.crossplatform.afad.deprem` reddedildi.
   - [x] **Canlı Kanal Doğrulaması (`adb shell dumpsys notification --noredact`):** `com.google.android.gms` için `eew_alert_v2` ve `eew_notification_v2` kabul, sessiz `eew_update` (`mSound=null`) hariç olarak teyit edildi; `com.afad.deprembilgisistemi` tek kanal (`high_importance_channel`).
   - [x] **Canlı Sensör Kaydı & Bildirim Tetikleyici:** Standby açılışında non-wake-up `lsm6dso Accelerometer` (`FIFO max=10000 / reserved=3000`) + `motion_detect_wakeup` + `sns_smd Wakeup` birlikte `result=OK` ile bağlandı; yanlış etiketli bildirimler elendi (`0` PII logu); `connect_test_earthquake` ile geri sayım alarmı (`id=9201`) tetiklendi ve sensörler serbest bırakıldı.
   - [x] **Gerçek Cihaz Saha Testleri (`HONOR 400 / DNY-NX9`, pilde / kablosuz & kablolu):**
     - **Ekran açık (kablolu & kablosuz):** 15 sn masa hareketsizliği sonrası yatay sarsıntıda geri sayım anında tetiklendi.
     - **Ekran kapalı + uygulama alta alınmış + kablosuz (pilde):** `TYPE_MOTION_DETECT` (`motion_detect_wakeup`) uyandırdı (`connect:shake-eval` WakeLock + FIFO flush) ve doğrudan kilit ekranında tam ekran geri sayım uyarısı açıldı *(Pil istisnası + HONOR "Uygulama başlatma: Elle yönet / Arka planda çalış" açıkken)*.
     - **Başka uygulamada / ana ekranda (ekran açık, uygulama alta alınmış):** Üstten yüksek öncelikli heads-up geri sayım bildirimi geldi (standart Android `setFullScreenIntent` davranışı).
     - **Cepte yürüme + koşma:** Hiç yanlış alarm tetiklenmedi (`0` yanlış alarm).
   - *(Not: API 26–27 `GET_SIGNATURES` yedek dalı `compileReleaseKotlin` ve `lintDebug` ile doğrulandı; fiziksel API 26–27 cihaz mevcut olmadığından yalnızca API 36 fiziksel cihazda canlı koşuldu.)*
