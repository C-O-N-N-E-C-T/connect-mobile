package com.connect.mobile.sos.broadcast

import com.connect.mobile.protocol.SosProtocol

/**
 * OSP-88 (K1, tasarım §4.1.1–4.1.2): `AdvertisingSetParameters` için saf tanım. Android bağdaştırıcısı
 * (`system/AndroidBleAdvertiser`) bu alanları Builder'a BİREBİR uygular; böylece "legacy, bağlanılamaz,
 * taranamaz, TX alanı yok, TX_POWER_HIGH" kuralı JVM'de test edilir (review R11).
 */
data class LegacySetParameters(
    val legacyMode: Boolean,
    val connectable: Boolean,
    val scannable: Boolean,
    val interval: Int,
    val txPowerLevel: Int,
    val includeTxPower: Boolean,
)

/** `AdvertiseData` için saf tanım: yalnızca 0xFFFF üretici verisi; ad ve TX gücü yok. */
class LegacyAdvertiseData(
    val companyId: Int,
    val manufacturerData: ByteArray,
    val includeDeviceName: Boolean,
    val includeTxPowerLevel: Boolean,
) {
    /**
     * Bizim eklediğimiz AD yapılarının toplam baytı: üretici AD = uzunluk (1) + tür 0xFF (1) + şirket kimliği
     * (2) + veri. Ad ve TX gücü eklenmediği için başka yapı yoktur. Flags AD'si (3 bayt) SAYILMAZ: bağlanılamaz
     * legacy sette Android'in eklemediği düşünülür [verify, §7.2 adım 12/13]; eklerse ve sığmazsa Android'in
     * IllegalArgumentException'ı geçici hatadır (R4), kalıcı değil.
     */
    fun totalBytes(): Int = SosProtocol.MANUFACTURER_AD_HEADER_BYTES + manufacturerData.size
}

object LegacyAdvertisement {
    /** K1 + Q1: legacy PDU, bağlanılamaz, taranamaz, TX alanı yok; aralık evreden, TX gücü çağırandan. */
    fun parameters(params: AdvParams): LegacySetParameters = LegacySetParameters(
        legacyMode = true,
        connectable = false,
        scannable = false,
        interval = params.phase.interval,
        txPowerLevel = params.txPowerLevel,
        includeTxPower = false,
    )

    fun data(manufacturerData: ByteArray): LegacyAdvertiseData = LegacyAdvertiseData(
        companyId = SosProtocol.COMPANY_ID,
        manufacturerData = manufacturerData,
        includeDeviceName = false,
        includeTxPowerLevel = false,
    )

    /** Review R4: Android'e gitmeden önceki kendi boyut denetimimiz (legacy en çok 31 bayt). */
    fun fits(manufacturerData: ByteArray): Boolean = data(manufacturerData).totalBytes() <= SosProtocol.LEGACY_ADV_MAX_BYTES
}
