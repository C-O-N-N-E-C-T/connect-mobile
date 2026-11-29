package com.connect.mobile.protocol

import kotlin.math.roundToLong

/**
 * OSP-84 (#1): CONNECT tek paketli 18 baytlık BLE SOS sözleşmesinin (spesifikasyon v2.3) sabitleri.
 *
 * Bu paket saf Kotlin'dir (android.* içe aktarımı yok, ProtocolPurityTest bunu denetler) ki aynı kurallar
 * JVM birim testlerinde ve ileride backend'in (#14) okuduğu ortak test vektörleriyle birebir doğrulanabilsin.
 * Bayt sırası big-endian'dır. Sabitler protocol/test-vectors.json içindeki "constants" ile aynı olmalıdır.
 */
object SosProtocol {
    /** Bluetooth SIG test/geliştirme şirket kimliği (K1). Gerçek dağıtımda SIG'den alınan kimlik gelecek. */
    const val COMPANY_ID: Int = 0xFFFF

    /** "CN" sihirli baytları: 0xFFFF kullanan başka test cihazlarıyla karışmayı önler. */
    const val MAGIC_0: Int = 0x43
    const val MAGIC_1: Int = 0x4E
    const val MAGIC_SIZE: Int = 2

    /** Başlıktaki 4 bitlik protokol sürümü; çözücü yalnızca bunu kabul eder. */
    const val VERSION: Int = 1

    /** Magic hariç sabit yük boyutu (15 bayt ana SOS + 3 bayt isteğe bağlı sağlık). */
    const val PAYLOAD_SIZE: Int = 18

    /** Manufacturer Specific Data içinde şirket kimliğinden sonra gelen bayt sayısı: "CN" + 18. */
    const val MANUFACTURER_DATA_SIZE: Int = MAGIC_SIZE + PAYLOAD_SIZE

    /** Onaylı karar: azami atlama sayısı tek sabittir; röle (E4) de bunu kullanacak. */
    const val MAX_HOPS: Int = 5

    /** Yeni paketin başlangıç TTL'i; maxHops ile aynı tutulur (onaylı karar). */
    const val DEFAULT_TTL: Int = MAX_HOPS

    /** TTL ve hopCount 4'er bit olduğu için alabilecekleri en büyük ham değer. */
    const val NIBBLE_MAX: Int = 0x0F

    /** Basınç ofseti: yüksek rakımlı şehirlerde (Van, Erzurum, Kars) taşma olmasın diye 500 hPa çıkarılır. */
    const val BARO_OFFSET_HPA: Double = 500.0

    /** Barometre yok / ölçülmedi (Sprint 5 varsayılanı); ekranda "Belirsiz" olarak gösterilir. */
    const val BARO_NOT_AVAILABLE: Int = 0xFFFF

    /** Geçerli en büyük ham basınç değeri (1155.34 hPa); 0xFFFF N/A için ayrılmıştır. */
    const val BARO_MAX_RAW: Int = 0xFFFE

    /** Ham basınç değerinin hPa karşılığı için bölen (0.01 hPa hassasiyet). */
    const val BARO_SCALE: Double = 100.0

    /** Legacy BLE reklam paketinin azami boyutu. */
    const val LEGACY_ADV_MAX_BYTES: Int = 31

    /** Android'in otomatik eklediği Flags AD yapısı: uzunluk + tip 0x01 + bayraklar. */
    const val FLAGS_AD_BYTES: Int = 3

    /** Manufacturer AD başlığı: uzunluk + tip 0xFF + 2 bayt şirket kimliği. */
    const val MANUFACTURER_AD_HEADER_BYTES: Int = 4

    /** Toplam yayın: 3 + 4 + 2 + 18 = 27 bayt (31 bayt sınırında 4 bayt güvenli pay). */
    const val TOTAL_ADV_BYTES: Int = FLAGS_AD_BYTES + MANUFACTURER_AD_HEADER_BYTES + MANUFACTURER_DATA_SIZE

    /** Segment alanları 2'şer bit: tek pakette segIdx = 0, segTotal = 1; 2–3 ileride genişletmeye açık. */
    const val SEG_TOTAL_MAX: Int = 3

    /** UInt16 alanlarının (seqNum, sosDurationMin, baroPressure) üst sınırı. */
    const val UINT16_MAX: Int = 0xFFFF

    /** UInt32 sessionId üst sınırı; Kotlin'de işaretsiz değer Long içinde taşınır. */
    const val UINT32_MAX: Long = 0xFFFF_FFFFL

    /** Kişi sayısı UInt8: 1..255 (0 geçersiz). */
    const val HEADCOUNT_MAX: Int = 0xFF

    /** Pil yüzdesi 0..100; yuvarlama yapılmaz, BatteryManager değeri aynen yazılır. */
    const val BATTERY_MAX: Int = 100

    /**
     * "CN" sihirli baytlarının YENİ bir kopyası. Her çağrıda kopya döner ki çağıran (#9 yayın, #10
     * ScanFilter) diziyi değiştirse bile ortak sabit bozulmasın.
     */
    fun magic(): ByteArray = byteArrayOf(MAGIC_0.toByte(), MAGIC_1.toByte())

    /** #10 ScanFilter için magic maskesi (iki bayt da birebir eşleşmeli); her çağrıda yeni kopya. */
    fun magicMask(): ByteArray = byteArrayOf(0xFF.toByte(), 0xFF.toByte())

    /**
     * hPa → ham değer: round((hPa - 500.0) * 100). Yuvarlama zorunludur; örneğin 1155.34 hPa için çarpım
     * 65533.999… çıkar ve kesme (toInt) yanlışlıkla 65533 verirdi. Sensör yoksa (null), NaN/sonsuz ya da
     * 500.00–1155.34 hPa aralığı dışındaysa N/A (0xFFFF) döner; taşma ile yanlış basınç yayınlanmaz.
     */
    fun baroRawFromHpa(hPa: Double?): Int {
        if (hPa == null || !hPa.isFinite()) return BARO_NOT_AVAILABLE
        val raw = ((hPa - BARO_OFFSET_HPA) * BARO_SCALE).roundToLong()
        return if (raw in 0L..BARO_MAX_RAW.toLong()) raw.toInt() else BARO_NOT_AVAILABLE
    }

    /** Ham değer → hPa. 0xFFFF (N/A) ya da geçersiz aralık null döner. */
    fun baroHpaFromRaw(raw: Int): Double? =
        if (raw in 0..BARO_MAX_RAW) BARO_OFFSET_HPA + raw / BARO_SCALE else null
}
