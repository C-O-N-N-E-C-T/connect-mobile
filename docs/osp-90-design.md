# OSP-90 — Deprem İvmeölçer Sarsıntı Algılayıcısı ve Beyaz Listeli Bildirim Dinleyicisi

**Jira:** `OSP-90` (`FR-V-07`, `AC-22`, `NFR-SEC-03`, SoW `§29` / `§914`)  
**Sahip:** Ömer Faruk AKKUŞ  
**Durum:** Tasarım (Adım 1)

---

## 1. Kapsam ve Kilitli Dosya Sınırı

Bu kart, nöbet (`SosState.Standby`) açıkken iki bağımsız otomatik acil durum tetikleyicisini [SosController](file:///c:/Users/faruk/Documents/projects/connect/connect-mobile/app/src/main/java/com/connect/mobile/sos/SosController.kt) (`OSP-84` / `OSP-87`) ile birleştirir:

1. **İvmeölçer şiddetli sarsıntı algılayıcısı (`ShakeDetector` + `AndroidShakeMonitor`):** Telefon şiddetli ve sürekli deprem sarsıntısı yaşadığında `SosEvent.Trigger(TriggerSource.SHAKE)` gönderir.
2. **Katı beyaz listeli deprem bildirimi dinleyicisi (`EarthquakeNotificationFilter` + `EarthquakeNotificationListener`):** Resmi erken uyarı / deprem bildirimi geldiğinde `SosEvent.Trigger(TriggerSource.NOTIFICATION)` gönderir.

### Kilitli Dosyalar (`ManifestComponentsTest`)
`AndroidManifest.xml`, `gradle/libs.versions.toml` ve `app/build.gradle.kts` dosyalarına **dokunulmaz**:
- `EarthquakeNotificationListener` manifestte `BIND_NOTIFICATION_LISTENER_SERVICE` ve `exported="false"` ile zaten kayıtlıdır.
- `ReadinessScreen` (`OSP-86`) kullanıcının bildirim erişimini vermesi için `SettingsTarget.NOTIFICATION_LISTENER_DETAIL` / `NOTIFICATION_LISTENER_SETTINGS` zincirini zaten sağlar.

---

## 2. İvmeölçer Şiddetli Sarsıntı Algılayıcısı

### 2.1 Donanım ve Yaşam Döngüsü Kuralları
- **Sensör:** `Sensor.TYPE_ACCELEROMETER`
- **Örnekleme ve Pil Koruması:** `samplingPeriodUs = 20_000` (50 Hz), `maxReportLatencyUs = 500_000` (0.5 sn donanım FIFO batching).
- **Yalnızca `Standby` Durumunda Etkin:** `VictimSosService`, `SosController.state` akışını `distinctUntilChanged` ile izleyip sensörü **yalnızca `SosState.Standby` iken** kaydeder; `Off`, `Countdown`, `SosActive` veya `onDestroy()` anında `unregisterListener` çağrılır.
- **Sensör Yoksa Güvenli No-Op:** İvmeölçersiz cihazda uygulama çökmeden çalışmaya devam eder.

### 2.2 5 Katmanlı Yanlış-Alarm Filtresi (`ShakeDetector` — saf Kotlin)
Günlük hareketleri (telefon düşmesi, merdivenden yuvarlanma, masa darbesi, yürüme/koşma, araç titreşimi) elemek için her `500 ms` alt-pencere aşağıdaki 5 katmandan geçer:

1. **Katman 1 — Yüksek Geçiren Yerçekimi Filtresi:**  
   Birinci derece yüksek geçiren filtre (`alpha = 0.85`) ile sabit yerçekimi bileşeni (`~9.81 m/s²`) çıkarılır, net doğrusal ivme `(dx, dy, dz)` elde edilir. İlk örnekte yönelim sıçramasını önlemek için yerçekimi doğrudan ilk örneğe kilitlenir; **`> 1_000 ms` örnek boşluğunda** (ör. Doze sonrası) filtre sıfırlanır.
2. **Katman 2 — Kesintisiz Süre (`6 × 500 ms = 3.0 sn`):**  
   Tek seferlik darbe, düşme veya kısa çarpma anlık tepe üretir; tetik için **ardışık 6 alt-pencerenin tamamı** (`3.0 sn`) eşiği geçmelidir. Bir alt-pencere başarısız olursa sayaç `0`'a düşer.
3. **Katman 3 — Güçlü Doğrusal İvme RMS Eşiği (`>= 4.5 m/s²`):**  
   Hafif masa titreşimi ve araç sarsıntısını eleyen enerji alt sınırı.
4. **Katman 4 — Çok Eksenli Salınım Doğrulaması:**  
   - En az **2 farklı eksende** ayrı ayrı `RMS >= 1.5 m/s²` olmalıdır (yürüme/koşma gibi tek eksen baskın hareketleri eler),
   - Alt-pencerede toplam işaret değişimi (**zero-crossing**) sayısı **`>= 4`** olmalıdır (ani ivme sıçraması yerine çift yönlü sismik salınım gerektirir).
5. **Katman 5 — Serbest Düşme Vetosu (`|a| < 2.5 m/s²`, `>= 3` örnek/pencere):**  
   Telefonun fırlatılması veya merdivenden yuvarlanması sırasında havada oluşan `~0 g` serbest düşme örnekleri alt-pencerede tespit edilirse o pencere reddedilir ve sayaç sıfırlanır. Depremde cihaz yer/yüzey temasını koruduğundan bu veto gerçek depremi engellemez.
6. **Tetik Sonrası Soğuma (`15_000 ms`):**  
   Aynı sarsıntı döngüsü içinde art arda tetik üretmemek için `15 sn` soğuma süresi uygulanır.

### 2.3 Mimari Karar (ADR): Çoklu-Telefon Bulut/BLE Konsensüsü Yerine Yerel İvmeölçer + Resmi Bildirim Dinleyici
- **Çevrimdışı dayanıklılık (`AC-01`):** Depremde şebeke çökerse bulut konsensüsü geri sayım ulaştıramaz.
- **Tek cihaz (cold-start) gerçeği:** Enkazda veya kırsalda CONNECT yüklü tek telefon varsa "bölgede N telefon daha sallansın" kuralı asla dolmaz.
- **Konum gizliliği (`AC-22`):** Afetzede modu hesapsız ve konum toplamadan çalışır.
- **Birleşik çözüm:** İnternet varsa milyarlarca cihazlı konsensüsü/resmi teyidi `EarthquakeNotificationListener` (Google EEW + AFAD + Kandilli) sağlar; internet yoksa veya bildirim gelmezse yerel ivmeölçer devreye girer. Yanlış alarm durumunda doğrudan SOS değil `45 sn` sesli/titreşimli **"İyiyim / Yardım Lazım"** geri sayımı açılır; kişi iptal edemezse (ör. enkaz altında baygınsa) süre sonunda otomatik `SosActive` BLE yayını başlar.

---

## 3. Katı Beyaz Listeli Deprem Bildirimi Dinleyicisi (`AC-22`)

### 3.1 Doğrulanmış Paket Beyaz Listesi (`EarthquakeNotificationFilter`)
Yalnızca resmi ve doğrulanmış erken uyarı kaynakları kabul edilir:

| Kaynak | Paket Adı | Ek Koşul |
| :--- | :--- | :--- |
| **AFAD Acil Çağrı** | `tr.gov.icisleri.afad` | Üçüncü parti değil |
| **Deprem AFAD** | `io.crossplatform.afad.deprem` | Üçüncü parti değil |
| **Kandilli Rasathanesi** | `edu.boun.rasathane` | Üçüncü parti değil |
| **Google Android Deprem Uyarıları** | `com.google.android.gms` | `channelId` (büyük/küçük harf duyarsız) `earthquake`, `eew` veya `seismic` içermelidir; sıradan Play Services bildirimleri **reddedilir** |
| **Sadece Debug Emülatör Testi** | `com.android.shell` | Yalnızca `BuildConfig.DEBUG == true` ve `tag == "connect_test_earthquake"` ise kabul edilir; **release derlemede tamamen kapalıdır** |

### 3.2 Yanlış Tetik ve Yinelenme Koruması
- `FLAG_GROUP_SUMMARY` (grup özeti) ve `isOngoing` (kalıcı durum bildirimi) reddedilir.
- Aynı bildirim anahtarı (`key`) için **`30_000 ms`** yinelenme bastırma uygulanır.

### 3.3 `AC-22` Gizlilik ve Yetki Sınırı
- `onNotificationPosted` içinde **yalnızca** `packageName`, `channelId`, `tag`, `key` ve `flags` (`FLAG_GROUP_SUMMARY`, `FLAG_ONGOING_EVENT`) meta verisi okunur.
- `EXTRA_TITLE`, `EXTRA_TEXT`, `EXTRA_BIG_TEXT` veya mesaj gövdesi **asla okunmaz, saklanmaz, ağa gönderilmez, loglanmaz**.
- Beyaz liste dışındaki uygulamaların bildirimleri ilk kontrolde sessizce atlanır (loglanmaz bile).

---

## 4. Güvenlik, Thread ve Eşzamanlılık Tasarımı

- **`AndroidShakeMonitor`:**
  - Sensör olaylarını ana thread'i veya Compose çizimini bloklamamak için özel bir `HandlerThread("ConnectShakeMonitor")` üzerinde işler.
  - `start()` / `stop()` çağrıları tek `lock` altında ve `HandlerThread` yaşam döngüsüyle sızdırmasız yönetilir; `onDestroy()`'da sensör ve `HandlerThread.quitSafely()` temizlenir.
- **`EarthquakeNotificationListener`:**
  - Sistem Binder iş parçacığında yalnızca `O(1)` saf bellek içi filtreleme + bloklamayan `Channel.trySend` tabanlı `SosController.send(SosEvent.Trigger(TriggerSource.NOTIFICATION))` çağrısı yapar; sıfır disk/DB I/O ve sıfır PII logu içerir.
- **`VictimSosService`:**
  - Mevcut `scope` üzerinde `state.map { it == SosState.Standby }.distinctUntilChanged()` toplayarak yalnızca gerçekten `Standby`'a girerken/çıkarken sensörü açıp kapatır.

---

## 5. Doğrulama Planı

1. **JVM Birim Testleri (`android.*` bağımsız):**
   - `ShakeDetectorTest`: sentetik 3 eksenli deprem sinüzoidi → **tetikler**; telefon düşmesi + tek darbe, yürüme/koşma, araç titreşimi, yerçekimi yön değişimi, uzun boşluk (`>1 sn`), soğuma (`15 sn`) → **tetiklemez**.
   - `EarthquakeNotificationFilterTest`: doğrulanmış 3 resmi paket + GMS deprem kanalı → **tetikler**; sıradan GMS, WhatsApp/SMS, `FLAG_GROUP_SUMMARY`, `isOngoing`, release modda `com.android.shell`, 30 sn yinelenme → **reddeder**.
   - `NotificationPrivacyTest` / `TriggerPurityTest`: kaynak taramasıyla `EXTRA_TITLE` / `EXTRA_TEXT` / `EXTRA_BIG_TEXT` okunmadığı ve saf katmanda `android.*` / `androidx.*` import'u olmadığı doğrulanır.
2. **Android Lint & Release Derlemesi:**
   - `ManifestComponentsTest`, `lintDebug`, `assembleDebug`, `assembleRelease`.
3. **Emülatörde Canlı Doğrulama:**
   - Virtual Sensors ile güçlü sarsıntı simülasyonu → geri sayım tetiklenir.
   - `adb shell cmd notification post -t connect_test_earthquake ...` → bildirim üzerinden geri sayım tetiklenir.
