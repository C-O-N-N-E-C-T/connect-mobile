package com.connect.mobile.data.victims.retention

import com.connect.mobile.data.victims.VictimRepository
import java.util.concurrent.TimeUnit

/**
 * OSP-85: yerel kayıt saklama süresi (30 gün). Saf hesap; JVM testinde sınır değerleri doğrulanır.
 *
 * Sınır: last_seen_at < now − 30 gün olan satır silinir (katı küçüktür). Tam 30 gün önce görülen
 * kalır, 30 gün + 1 ms önce görülen silinir.
 */
object RetentionPolicy {
    const val RETENTION_DAYS: Long = 30
    val RETENTION_MS: Long = TimeUnit.DAYS.toMillis(RETENTION_DAYS)

    fun cutoffEpochMs(nowEpochMs: Long): Long = nowEpochMs - RETENTION_MS
}

/**
 * OSP-85: açılışta ve günlük işte çağrılan temizlik. Saat enjekte edilir (testte sabit). DB dosyası hiç
 * yoksa hiçbir şey yapmaz: yalnızca temizlik için DB ve anahtar oluşturmak (ör. Afetzede modunda
 * gereksiz Keystore işlemi) istenmez.
 *
 * TODO(OSP-85 sonrası): duvar saati kullanılıyor; cihaz saati ileri alınırsa kayıtlar erken silinebilir,
 * geri alınırsa geç silinir. OSP-73'teki monoton saat/çapa yaklaşımı burada da değerlendirilmeli.
 */
class RetentionPurger(
    private val repository: VictimRepository,
    private val databaseExists: () -> Boolean,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** Silinen afetzede sayısı (DB yoksa 0). */
    suspend fun purgeNow(): Int {
        if (!databaseExists()) return 0
        return repository.purgeExpiredRecords(RetentionPolicy.cutoffEpochMs(nowMs()))
    }
}
