package com.connect.mobile.protocol

/**
 * OSP-84 (#1): isteğe bağlı sağlık/demografik bilgiler (Byte 15..17).
 *
 * KVKK (AC-21, AC-27): bir alanın null olması "rıza yok" demektir; rıza biti ve veri bitleri 0 gider.
 * consentMask ayrıca saklanmaz, alanlardan türetilir; böylece "rıza var ama veri bitleri yayında"
 * ya da tersi gibi tutarsız bir paket kurulamaz. Boş küme (emptySet) "rıza verildi, işaretli durum yok"
 * anlamına gelir ve null'dan farklıdır.
 */
data class HealthInfo(
    val bloodType: BloodType? = null,
    val ageGroup: AgeGroup? = null,
    val gender: Gender? = null,
    val allergies: Set<Allergy>? = null,
    val chronicConditions: Set<ChronicCondition>? = null,
) {
    /** Rıza maskesi: yalnızca tanımlı bit0..4; bit5..7 her zaman 0. */
    val consentMask: Int
        get() {
            var mask = 0
            if (bloodType != null) mask = mask or ConsentBit.BLOOD_TYPE.bit
            if (ageGroup != null) mask = mask or ConsentBit.AGE_GROUP.bit
            if (gender != null) mask = mask or ConsentBit.GENDER.bit
            if (allergies != null) mask = mask or ConsentBit.ALLERGIES.bit
            if (chronicConditions != null) mask = mask or ConsentBit.CHRONIC.bit
            return mask
        }

    companion object {
        /** İlk kurulum varsayılanı: tüm rızalar kapalı, Byte 15..17 = 00 00 00. */
        val NONE = HealthInfo()
    }
}

/**
 * OSP-84 (#1): çözülmüş / kodlanacak tek SOS paketi (spesifikasyon v2.3, 18 bayt).
 *
 * İşaretsiz alanlar Kotlin'de Int/Long olarak taşınır (UInt değil): Room ve Postgres kolonları işaretli
 * tiplerdir ve sessionId (UInt32) ancak Long'a sığar. Kurucu, çözücünün red kurallarına denk aralıkları
 * zorlar; yani geçerli bir [SosPacket] her zaman çözücünün kabul edeceği bir yük üretir. version alanı
 * yoktur: v1 dışındaki paketler zaten reddedilir, kodlayıcı her zaman [SosProtocol.VERSION] yazar.
 */
data class SosPacket(
    /** Her SOS aktivasyonunda SecureRandom ile yenilenen anonim kimlik: 1..0xFFFFFFFF (0 geçersiz). */
    val sessionId: Long,
    /** 0..65535; artırma yetkisi tek yerdedir (#4 servisi). Röleler bu alana dokunmaz. */
    val seqNum: Int,
    /** Kalan atlama hakkı 0..15 (4 bit); başlangıç [SosProtocol.DEFAULT_TTL]. */
    val ttl: Int = SosProtocol.DEFAULT_TTL,
    /** Mevcut atlama sayısı 0..[SosProtocol.MAX_HOPS]; ttl ile birlikte 0 olamaz. */
    val hopCount: Int = 0,
    /** Bildirilen kişi sayısı 1..255. */
    val headcount: Int = 1,
    /** Pil yüzdesi 0..100 (yuvarlama yok). */
    val batteryPct: Int,
    /** SOS aktif süresi (dakika) 0..65535. */
    val sosDurationMin: Int = 0,
    /** Ham basınç 0..0xFFFE ya da N/A için 0xFFFF; dönüşüm için [SosProtocol.baroRawFromHpa]. */
    val baroPressureRaw: Int = SosProtocol.BARO_NOT_AVAILABLE,
    val activityState: ActivityState = ActivityState.INCONCLUSIVE,
    val baroCalibrated: Boolean = false,
    val health: HealthInfo = HealthInfo.NONE,
    /** Segment sırası 0..2; tek pakette her zaman 0. */
    val segIdx: Int = 0,
    /** Segment toplamı 1..3; tek pakette her zaman 1. */
    val segTotal: Int = 1,
) {
    init {
        require(sessionId in 1L..SosProtocol.UINT32_MAX) { "sessionId 1..0xFFFFFFFF olmalı: $sessionId" }
        require(seqNum in 0..SosProtocol.UINT16_MAX) { "seqNum 0..65535 olmalı: $seqNum" }
        require(ttl in 0..SosProtocol.NIBBLE_MAX) { "ttl 0..15 olmalı: $ttl" }
        require(hopCount in 0..SosProtocol.MAX_HOPS) { "hopCount 0..${SosProtocol.MAX_HOPS} olmalı: $hopCount" }
        require(!(ttl == 0 && hopCount == 0)) { "ttl ve hopCount aynı anda 0 olamaz" }
        require(headcount in 1..SosProtocol.HEADCOUNT_MAX) { "headcount 1..255 olmalı: $headcount" }
        require(batteryPct in 0..SosProtocol.BATTERY_MAX) { "batteryPct 0..100 olmalı: $batteryPct" }
        require(sosDurationMin in 0..SosProtocol.UINT16_MAX) { "sosDurationMin 0..65535 olmalı: $sosDurationMin" }
        require(baroPressureRaw in 0..SosProtocol.UINT16_MAX) { "baroPressureRaw 0..0xFFFF olmalı: $baroPressureRaw" }
        require(segTotal in 1..SosProtocol.SEG_TOTAL_MAX) { "segTotal 1..3 olmalı: $segTotal" }
        require(segIdx in 0 until segTotal) { "segIdx 0..segTotal-1 olmalı: $segIdx / $segTotal" }
    }

    /** Rıza maskesi (Byte 15); sağlık alanlarından türetilir. */
    val consentMask: Int get() = health.consentMask

    /** hPa cinsinden basınç; N/A ise null. */
    val baroPressureHpa: Double? get() = SosProtocol.baroHpaFromRaw(baroPressureRaw)
}
