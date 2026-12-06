# OSP-89 Tasarım Notu ve ADR: Kurtarıcı Çevrimdışı BLE Tarayıcı

**Jira:** `OSP-89` (Epic `OSP-80` / E5, `FR-R-03`, `FR-R-14`, `AC-18`, `RSCH-1-2`, `TEST-2`)
**Branch:** `OSP-89` (`connect-mobile`)

---

## 1. Kapsam ve Mimari

Saha Kurtarıcısı (`rescuer` rolü), göreve başladıktan sonra ağ bağlantısı olmadan hem ekran açıkken hem de ekran kilitliyken yakındaki SOS BLE yayınlarını yakalar, 18 baytlık paketi doğrular, yinelemeleri bastırır ve geçerli gözlemleri şifreli yerel Room/SQLCipher veritabanına yazar.

| Katman | Paket / Dosyalar | Sorumluluk |
|---|---|---|
| **Saf Kotlin Çekirdek** (`android.*` yok) | `rescuer/scan/` (`RescuerScanModels.kt`, `BoundedLruCache.kt`, `ObservationLogSink.kt`, `FileObservationLogSink.kt`, `ScanPacketProcessor.kt`, `ScanStartThrottle.kt`, `ScanRestartPolicy.kt`, `RescuerScanGate.kt`, `BleScannerPort.kt`, `RescuerScanController.kt`) | 18-byte çözümleme, 13 kırmızı kural reddi, LRU yineleme bastırma (1024), 30 sn RSSI seyreltme (`K5`), 30 sn/5 başlatma throttle, 20 dk periyodik yenileme, API 26–37 izin kapısı, `FR-R-14` CSV log yazımı |
| **Android Bağdaştırıcıları** | `rescuer/scan/system/` (`AndroidBleScanner.kt`, `AndroidRescuerScanProbe.kt`, `RescuerScanNotifications.kt`, `AndroidRescuerScanHost.kt`) + `RescuerScanService.kt` | Donanım `ScanFilter` (`0xFFFF` + `"CN"`), `foregroundServiceType="connectedDevice"` ön plan servisi, `BluetoothAdapter.ACTION_STATE_CHANGED` takibi |
| **Görev Ekranı UI** | `ui/mission/` (`RescuerScanViewModel.kt`, `RescuerScanCard.kt`) + `MissionScreen.kt` + `RescuerAuthRoute.kt` + `MainActivity.kt` | Mevcut `ConnectCard`/`ConnectPalette` tasarım dilinde tarama başlat/durdur, sayaç, sürüm bazlı izin istemi ve sistem ayarları yönlendirmesi |

---

## 2. Mimari Karar Kaydı (ADR — SoW Hizalaması)

### ADR-1: `16-bit Service Data (0x16)` yerine `Manufacturer Data (0xFFFF + "CN")` Kullanımı
- **SoW referansı:** Final SoW (`FR-RL-03`, Bölüm 9 Standart #1, Bölüm 11) kavramsal olarak `16-bit Service Data (AD Type 0x16)` tanımlar.
- **Karar:** `OSP-84` (#1), `OSP-88` (#9), `OSP-89` (#10) ve backend `OSP-97` katmanlarında Bluetooth SIG test şirket kimliği **`0xFFFF`** ve 2 baytlık **`"CN"`** (`0x43, 0x4E`) magic maskesiyle `Manufacturer Specific Data` kullanılır:
  `ScanFilter.Builder().setManufacturerData(0xFFFF, byteArrayOf(0x43, 0x4E), byteArrayOf(-1, -1))`
- **Gerekçe:** Resmi 16-bit Bluetooth SIG UUID tahsisi ticari üyelik/ücret gerektirir; geliştirme/prototip aşamasında `0xFFFF` standart test kimliği + `"CN"` maskesi Android donanım `ScanFilter`'ı ile ekran kilitliyken tam uyumlu çalışır ve başka `0xFFFF` test cihazlarıyla karışmayı önler.

### ADR-2: Opsiyonel Çift Segment (`FR-R-13`) Yerine Tek 18-Byte Paket (`segIdx = 0, segTotal = 1`)
- **SoW referansı:** `FR-V-10` ve Bölüm 13.2 segmentasyonu *"gerekirse opsiyonel"* olarak tanımlar; `FR-R-13` ayrı medikal segment durumunu ele alır.
- **Karar:** `SosProtocol` (v2.3) içinde kompakt bit-packing ile temel SOS alanları + barometre + aktivite durumu + ayrı rızalı sağlık alanları (`AC-27`: rıza yoksa tüm sağlık bitleri 0) **tek 18-byte yük** (`3B Flags + 4B Manufacturer Header + 2B "CN" + 18B = 27 byte`, 31 byte legacy reklam sınırı içinde) olarak taşınır (`segIdx = 0, segTotal = 1`).
- **Gerekçe:** Havadaki BLE trafiği ve paket çarpışması yarıya iner, pil ömrü (`NFR-ENG-01`) ve paket teslim oranı iyileşir, *"ana paket ulaştı ama 2. medikal segment kayboldu"* riski ortadan kalkar. İleride yük büyürse 2-bitlik `segIdx` / `segTotal` ve `(sessionId, seqNum, segIdx)` LRU anahtarı çoklu segmenti desteklemeye hazırdır.

---

## 3. Android Sürüm İzinleri ve Ön Plan Servis Kapısı

| Android Sürümü | Çalışma Zamanı İzinleri | Ek Koşul (`USER_START`) | FGS Koruma (`SERVICE_START`) |
|---|---|---|---|
| **API 26–30** (Android 8–11) | `ACCESS_FINE_LOCATION` | Konum servisi açık + BT radyo açık | İzin/BLE yoksa `startForeground` sonrası `stopSelf()` |
| **API 31–32** (Android 12–12L) | `BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT` (`neverForLocation`) | BT radyo açık (konum izni/açıklığı gerekmez) | İzin/BLE yoksa `stopSelf()` |
| **API 33+** (Android 13–17) | `BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT` (+ `POST_NOTIFICATIONS`) | BT radyo açık | **API 34+:** İzin yoksa `startForeground(connectedDevice)` çağrılmadan durur (`SecurityException` sıfır) |

---

## 4. Deduplication, Throttle ve `FR-R-14` Log Formatı

1. **Doğrulama:** Her gelen çerçeve [SosCodec.decode](file:///app/src/main/java/com/connect/mobile/protocol/SosCodec.kt) üzerinden geçer; 13 kırmızı kuralı (`RejectReason`) ihlal edenlerin %100'ü reddedilir ve yapılandırılmış nedeni loglanır. Android `RSSI_NOT_AVAILABLE` (`127`) ve aralık dışı RSSI değerleri backend sözleşmesine uyumlu olarak `[-127, 126]` aralığına normalize edilir.
2. **LRU + 30 sn RSSI Seyreltme (`K5`):** `BoundedLruCache<ScanKey, Long>(1024)` içinde `(sessionId, seqNum, segIdx)` tutulur.
   - Aynı `seqNum` için 30 saniye içindeki tekrarlar `SuppressedDuplicate` olur (DB'ye yazılmaz).
   - 30 saniye geçince en fazla 1 RSSI örneği DB'ye yazılır (`RSSI_SAMPLE`).
   - Daha yeni veya LRU dışından gelen farklı `seqNum` hemen `VictimRepository.recordCapture(...)` ile `discovered_victims` + `victim_observations` (`raw_payload` 18 bayt) tablolarına tek transaction'da yazılır.
3. **Android Tarama Kısıtları:**
   - `ScanStartThrottle`: 30 sn pencerede en fazla 5 tarama başlatma.
   - `ScanRestartPolicy`: Android'in 30 dakikalık düşük güç kısıtına karşı 20 dakikada bir temiz yenileme ve hata durumunda `5 sn → 60 sn` üstel geri çekilme.
4. **Deneysel Log (`FR-R-14`):** `files/rescuer_logs/observations.csv` — başlık:
   `wall_time_ms,elapsed_time_ms,event_kind,session_id_hex,seq_num,seg_idx,rssi,hop_count,reject_reason,company_id_hex,payload_size`
   *(Kişisel veri veya sağlık bilgisi içermez; dosya 2 MB sınırına ulaşınca tek yedek `observations.csv.prev` dosyasına döndürülerek disk doldurma DoS riski önlenir.)*

---

## 5. Canlı 2-Telefon Doğrulama Listesi *(Eren `OSP-88` ile — Merge Öncesi Bekliyor)*

- [ ] Saha Kurtarıcısı girişi → Görev ekranı → `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` izin diyalogu → **"Taramayı başlat"**
- [ ] **Ekran açık test:** Eren'in `OSP-88` yayıncısından gelen SOS paketi yakalanır (`Yakalama >= 1`), `discovered_victims` ve `victim_observations` tabloları dolar.
- [ ] **Ekran kilitli test:** Kurtarıcı telefonu kilitliyken (`ScanFilter` `0xFFFF` + `"CN"`) yeni `seqNum` (kalp atışı / profil değişikliği) veya 30 sn sonrası RSSI örneği yakalanır.
- [ ] **`FR-R-14` log kontrolü:** `observations.csv` içinde `FIRST_RECEPTION` / `SEQ_UPDATE` / `RSSI_SAMPLE` zaman damgaları doğrulanır.
- [ ] **Bluetooth kesintisi:** Bluetooth kapatılınca tarama hata verip beklemede kalır; tekrar açılınca otomatik devam eder.
