package com.connect.mobile.protocol

/*
 * OSP-84 (#1): paketin bit alanlarındaki kodların tip güvenli karşılıkları (spesifikasyon v2.3 bölüm 2–3).
 * Kodlar Room (#2) ve backend (#14) kolonlarında da aynen saklanacağı için Int'tir. Her enum'un
 * fromCode() fonksiyonu geçersiz kodda null döner; çözücü bu durumda ilgili red kodunu üretir.
 */

/** Byte 14 [7..6]: olası aktivite. 0b11 geçersizdir (ACTIVITY_INVALID); Sprint 5 varsayılanı INCONCLUSIVE. */
enum class ActivityState(val code: Int) {
    INCONCLUSIVE(0),
    DETECTED(1),
    NOT_DETECTED(2),
    ;

    companion object {
        fun fromCode(code: Int): ActivityState? = entries.firstOrNull { it.code == code }
    }
}

/** Byte 16 [7..4]: kan grubu. 0 = belirtilmedi; 8'den büyük kod BLOOD_RANGE ile reddedilir. */
enum class BloodType(val code: Int) {
    UNSPECIFIED(0),
    A_POS(1),
    A_NEG(2),
    B_POS(3),
    B_NEG(4),
    AB_POS(5),
    AB_NEG(6),
    O_POS(7),
    O_NEG(8),
    ;

    companion object {
        fun fromCode(code: Int): BloodType? = entries.firstOrNull { it.code == code }
    }
}

/** Byte 16 [3..0]: yaş grubu. 0 = belirtilmedi; 5'ten büyük kod AGE_RANGE ile reddedilir. */
enum class AgeGroup(val code: Int) {
    UNSPECIFIED(0),
    AGE_0_2(1),
    AGE_3_12(2),
    AGE_13_17(3),
    AGE_18_64(4),
    AGE_65_PLUS(5),
    ;

    companion object {
        fun fromCode(code: Int): AgeGroup? = entries.firstOrNull { it.code == code }
    }
}

/** Byte 17 [7..6]: cinsiyet. 2 bitin dört değeri de geçerlidir. */
enum class Gender(val code: Int) {
    UNSPECIFIED(0),
    FEMALE(1),
    MALE(2),
    OTHER(3),
    ;

    companion object {
        fun fromCode(code: Int): Gender? = entries.firstOrNull { it.code == code }
    }
}

/** Byte 17 [5..3]: birbirinden bağımsız alerji bayrakları (birden fazlası aynı anda seçilebilir). */
enum class Allergy(val bit: Int) {
    /** Penisilin ve diğer antibiyotikler. */
    ANTIBIOTICS(0x01),

    /** NSAİİ (ağrı kesiciler). */
    NSAID(0x02),

    /** Lateks. */
    LATEX(0x04),
    ;

    companion object {
        /** Kümedeki bayrakların 3 bitlik birleşimi. */
        fun toFlags(set: Set<Allergy>): Int = set.fold(0) { acc, a -> acc or a.bit }

        /** 3 bitlik değerden küme; tanımsız üst bitler yok sayılır. */
        fun fromFlags(flags: Int): Set<Allergy> = entries.filterTo(LinkedHashSet()) { flags and it.bit != 0 }
    }
}

/** Byte 17 [2..0]: birbirinden bağımsız kronik durum bayrakları. */
enum class ChronicCondition(val bit: Int) {
    /** Diyabet / insülin kullanımı. */
    DIABETES_INSULIN(0x01),

    /** Kan sulandırıcı kullanımı. */
    ANTICOAGULANT(0x02),

    /** Böbrek hastalığı / diyaliz (ezilme sendromu riski). */
    KIDNEY_DIALYSIS(0x04),
    ;

    companion object {
        fun toFlags(set: Set<ChronicCondition>): Int = set.fold(0) { acc, c -> acc or c.bit }

        fun fromFlags(flags: Int): Set<ChronicCondition> =
            entries.filterTo(LinkedHashSet()) { flags and it.bit != 0 }
    }
}

/** Byte 15 consentMask bitleri (AC-27). bit5..7 reserved: kodlayıcı 0 yazar, çözücü yok sayar. */
enum class ConsentBit(val bit: Int) {
    BLOOD_TYPE(0x01),
    AGE_GROUP(0x02),
    GENDER(0x04),
    ALLERGIES(0x08),
    CHRONIC(0x10),
    ;

    companion object {
        /** Tanımlı beş rıza bitinin maskesi (0x1F). */
        const val DEFINED_MASK: Int = 0x1F
    }
}
