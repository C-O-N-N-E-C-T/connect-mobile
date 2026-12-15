# OSP-104 (S6-5) — Aktarıcı onay ekranı: telefon testi (T-5.17)

Bu belge, Jira OSP-104'teki **T-5.17** elle telefon testinin nasıl yapılacağını anlatır. Testi **Ömer, S6-6 (OSP-105)
kapsamında** yapar (AC-S6-6.11). Otomatik testler (JVM + emülatör) bu maddeleri kapsamaz: gerçek TalkBack sesi, cihaz dili
ve gerçek pil seviyesi yalnızca telefonda doğrulanabilir.

Kapsanan kabul kriterleri: **AC-S6-5.2** (beş risk maddesi, EN ve TR, onay kutusundan önce) ve **AC-S6-5.6** (durum kartı
her durumu doğru metinle gösterir ve değişiklikleri TalkBack'e duyurur). Diğer AC'ler için ek kontroller de aşağıda.

## 1. Ön koşullar

- **APK:** S6-6'da test edilecek ortak APK (`main`, OSP-104 ve **S6-4 / OSP-103** birleşmiş). `./gradlew :app:installDebug`.
- **Telefon:** gerçek Android cihaz, tercihen Android 12+ (API 31+). Android 13+ ise bildirim izni de istenir.
- **Bilgisayar:** `adb` bağlı (pil seviyesini taklit etmek için). USB hata ayıklama açık.
- **Başlangıç durumu:** temiz onay. Uygulama verisini sil (**Ayarlar → Uygulamalar → CONNECT → Depolama → Verileri temizle**)
  ya da `adb shell pm clear com.connect.mobile`. Bu, onayı ve anahtarı sıfırlar (AC-08: ilk kurulumda onay yok, kapalı).
- **Bluetooth açık**, uygulamaya henüz Bluetooth izni verilmemiş olması tercih edilir (izin akışını da görmek için).

> **S6-4 öncesi uyarı:** S6-4 birleşmeden önce uygulama `FakeRelayController` kullanır. Bu sahte denetleyici tarama/yayın
> yapmaz ve pil/Bluetooth/kendi SOS'u olaylarını almaz. Bu durumda yalnızca **A** bölümündeki adımlar anlamlıdır;
> **B** bölümündeki "Duraklatıldı …" durumları ancak gerçek denetleyiciyle (S6-4) görülür. T-5.17 bu yüzden S6-6'dadır.

## 2. Pil seviyesini taklit etme

```bash
adb shell dumpsys battery unplug          # şarjı kesik say
adb shell dumpsys battery set level 14    # pili %14 göster
adb shell dumpsys battery set level 25    # %25'e çıkar
adb shell dumpsys battery reset           # TEST BİTİNCE: gerçek değere dön
```

Uygulama pil yüzdesini ekran öne geldiğinde ve anahtara dokunulduğunda okur. Değeri değiştirdikten sonra aktarıcı
penceresini kapatıp açın ya da uygulamayı arka plana alıp geri getirin.

## 3. Test adımları

Her adımı **önce cihaz dili Türkçe**, sonra **İngilizce** iken yapın (Ayarlar → Sistem → Diller). Dil değişince
uygulamayı yeniden açın. Beklenen metinler aşağıda iki dilde verilmiştir.

### A. Onay ve kontrol ekranı (S6-4 olmadan da doğrulanır)

| # | Adım | Beklenen (TR / EN) | Sonuç |
|---|---|---|---|
| A1 | Mod seçiminde **Afetzede** → ana ekranın altındaki tam genişlik kutu **Aktarıcı modu** / **Relay mode** | Kutu görünür; altında "Başkalarının SOS'unun kurtarıcılara ulaşmasına yardım et" / "Help others' SOS reach rescuers" | |
| A2 | Kutuya dokun | Alttan pencere açılır. Başlık "Aktarıcı modu" / "Relay mode", ardından giriş metni ve **sarı kutuda 5 madde**. Anahtar **yok**. | |
| A3 | Beş maddeyi oku (kaydırarak) | Sırayla: 1) şifresiz iletim, cihaz içindeki sağlık bilgisini okumaz/saklamaz; 2) yakındaki herkes alabilir; 3) **%20 veya üzerinde başlar, %15'in altında durur**; 4) garanti yok; 5) kendi SOS'unuz başlarsa aktarım duraklar. Hiçbiri katlanmış değil. | |
| A4 | Onay kutusu ve düğme | Kutu **işaretsiz**; "Kabul et ve devam et" / "Agree and continue" **pasif**. Kutu maddelerin **altında**. | |
| A5 | **Kapat** / **Close** → pencereyi yeniden aç | Onay sayfası yeniden gelir (kapatmak onay vermez). | |
| A6 | Kutuyu işaretle → **Kabul et ve devam et** | Kontrol sayfası: "SOS sinyallerini aktar" / "Relay SOS signals" anahtarı **kapalı**; durum kartı "Durum: Kapalı" / "Status: Off". | |
| A7 | Bluetooth iznini vermeden anahtarı aç (izin yoksa) | Anahtar açılmaz; "Duraklatıldı: Bluetooth izni gerekli" / "Paused: Bluetooth permission needed" ve **İzin ver** / **Grant permission** düğmesi. | |
| A8 | **İzin ver** → sistem diyaloğunda **İzin verme**; tekrar dene ve yine reddet | İkinci retten sonra (sistem artık sormaz) düğme **Ayarları aç** / **Open settings** olur ve uygulama ayarlarını açar. Ayarlardan izni verip dönünce izin uyarısı kaybolur. **Ek:** ilk diyaloğu geri tuşuyla kapatın — düğme hâlâ **İzin ver** kalmalı (yanlış "kalıcı ret" olmamalı). Bilinen sınır: diyalog art arda iki kez geri tuşuyla kapatılırsa **Ayarları aç** çıkabilir. | |
| A8a | (Android 13+) Bluetooth izni verili, **yalnız bildirim izni** kapalı (Ayarlar → Uygulamalar → CONNECT → Bildirimler) | Durum "Duraklatıldı: bildirim izni gerekli" / "Paused: notification permission needed" (Bluetooth izni yazmamalı). | |
| A9 | Pil **%14** (bölüm 2) → anahtarı aç | Anahtar açılmaz; sarı kutu: "Aktarıcı modunu açmak için pili en az %20'ye şarj edin (şu an %14)." / "Charge to at least 20% to turn on relay mode (now 14%)." Durum kartında "Pil: %14" / "Battery: 14%". | |
| A10 | Pil **%25** → anahtarı aç | Anahtar açılır; sarı kutu kaybolur; durum "Aktarılıyor – N sinyal iletildi" / "Relaying – signals forwarded: N". | |
| A10a | Pencere açıkken Bluetooth'u **bildirim panelinden** kapat → anahtarı açmayı dene → paneli kapatmadan Bluetooth'u panelden yeniden aç | Kapalıyken "Duraklatıldı: Bluetooth kapalı" uyarısı çıkar; panelden açınca uyarı **ekrandan kaybolur** (uygulamaya geri dönmek gerekmez). | |
| A11 | Uygulamayı tamamen kapat (son uygulamalardan kaydır) ve yeniden aç → pencereyi aç | Onay korunur (onay sayfası gelmez), anahtar **açık** görünür (AC-S6-5.5). S6-4 ile durum da "Aktarılıyor" olmalı (S6-4 öncesi "Kapalı" görünür, beklenen). | |
| A12 | **Onayı geri çek** / **Withdraw consent** → diyalogda **Vazgeç** / **Cancel** | Hiçbir şey değişmez. | |
| A13 | **Onayı geri çek** → diyalogda **Onayı geri çek** | Onay sayfasına dönülür, kutu işaretsiz; aktarım durur. | |
| A14 | **Aktarıcı modu ne demek** / **What relay mode means** (onay varken) | Beş madde yeniden gösterilir; **Kapat** ile kontrol sayfasına dönülür. | |
| A15 | **Nöbet (Standby) açıkken** aktarıcı penceresini açın, telefonu **sertçe sallayın** (geri sayım tetiklenir) | Aktarıcı penceresi kapanır, "İyi misiniz?" ekranı en önde. **İyiyim** sonrası ana ekran; pencere kendiliğinden açılmaz. | |
| A16 | Nöbet (Standby) açıkken ana ekran | Aktarıcı kutusu hâlâ görünür. Geri sayım / aktif SOS sırasında kutu **görünmez**. | |
| A17 | Ayarlar → Erişilebilirlik → **Yazı boyutu en büyük** (veya %200) | Pencere kaydırılabilir; tüm metinler okunur, "Kabul et" ve "Onayı geri çek" ulaşılabilir ve dokunulabilir. | |

### B. Durum duyuruları ve askı metinleri (S6-4 gerçek denetleyicisi gerekir)

| # | Adım | Beklenen (TR / EN) | Sonuç |
|---|---|---|---|
| B1 | Onay ver, pil %25, anahtarı aç | "Aktarılıyor – N sinyal iletildi" / "Relaying – signals forwarded: N" | |
| B2 | Pil **%14** (`set level 14`) | Durum "Duraklatıldı: pil %14 (%20'de devam eder)" / "Paused: battery 14% (resumes at 20%)" | |
| B3 | Pil **%18** | Hâlâ duraklatılmış (15–19 arası histerezis, K5); kendiliğinden başlamaz. | |
| B4 | Pil **%20** | Kendiliğinden devam eder: "Aktarılıyor …" | |
| B5 | Bluetooth'u kapat | "Duraklatıldı: Bluetooth kapalı" / "Paused: Bluetooth is off" | |
| B6 | Kendi SOS'unuzu başlatın (basılı tut) | "SOS'unuz sürerken duraklatıldı" / "Paused during your SOS" (pencere SOS sırasında kapalıdır; SOS bitince açıp bakın ya da S6-4 log'una bakın). | |

### C. TalkBack (her iki dilde)

TalkBack'i açın (Ayarlar → Erişilebilirlik → TalkBack). Sağa kaydırarak öğeleri sırayla gezin.

| # | Adım | Beklenen | Sonuç |
|---|---|---|---|
| C1 | Onay sayfasını baştan sona gez | Okuma sırası: başlık ("başlık" olarak) → giriş → **5 risk maddesi** → onay kutusu ("işaretlenmedi", etiketiyle) → "Kabul et" (pasifken "devre dışı"). **Riskler kutudan önce okunur.** | |
| C2 | Kontrol sayfasında anahtarı gez | "SOS sinyallerini aktar, anahtar, kapalı" gibi tek öğe olarak okunur. | |
| C3 | Pil %25 → %14 (B2) ya da A9'da engel mesajı | Durum/engel değişikliği **odağı taşımadan kibarca duyurulur** (live region: polite). | |
| C4 | Kayıt hatası (elle tetiklenemez) | — Otomatik testte kapsandı (`RelayScreenTest.storeWriteFailureShowsSaveError`). | n/a |

## 4. Sonuçların kaydı

- Her satırın "Sonuç" sütununa ✓ / ✗ ve kısa not. ✗ varsa ekran görüntüsü ve `adb logcat -d > osp104-logcat.txt`.
- Rapor: cihaz modeli, Android sürümü, APK'nın commit'i, test tarihi, dil sırası, TalkBack sürümü.
- Ekran görüntüleri: A2–A3 (TR + EN), A6, A9, B2 (TR + EN). DoD'deki "EN/TR screenshots" da bunlarla kapanabilir.
- Sonuç S6-6 raporuna (AC-S6-6.11) eklenir; OSP-104 PR'ında bu belgeye bağlantı verilir.

## 5. Test sonrası temizlik

```bash
adb shell dumpsys battery reset
```

TalkBack'i ve yazı boyutunu eski haline getirin. Onay verildiyse uygulama içinden **Onayı geri çek** ile kapatın.
