package com.connect.mobile.ui.sos

/**
 * OSP-92 (#7): SOS ekranlarının zaman hesapları. Saf fonksiyonlar; Android'e bağımlı değil, JVM'de test edilir.
 */

/**
 * Geri sayımda kalan süre (ms). [deadlineElapsedMs] ve [nowElapsedMs] monoton saattir
 * (SystemClock.elapsedRealtime), duvar saati değişse de sonuç kaymaz. Süre dolmuşsa 0 döner.
 */
fun countdownRemainingMs(deadlineElapsedMs: Long, nowElapsedMs: Long): Long =
    (deadlineElapsedMs - nowElapsedMs).coerceAtLeast(0L)

/**
 * Aktif SOS'ta geçen süre (ms). Başlangıç duvar saatinde kalıcı tutulur (sosDurationMin için); saat geri
 * alınmışsa negatif olmaz, 0'a sabitlenir.
 */
fun elapsedSinceMs(startedAtEpochMs: Long, nowEpochMs: Long): Long =
    (nowEpochMs - startedAtEpochMs).coerceAtLeast(0L)

/** Süreyi `mm:ss` (1 saatten uzunsa `h:mm:ss`) biçiminde yazar. Negatif değer `00:00` olur. */
fun formatDuration(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}
