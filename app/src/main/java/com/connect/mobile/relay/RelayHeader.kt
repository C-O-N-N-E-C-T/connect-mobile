package com.connect.mobile.relay

/**
 * OSP-100 (S6-1, FR-RL-03): aktarıcının okuyabildiği şifresiz yönlendirme/biçim başlığı. Yalnızca
 * manufacturerData[0..9] ("CN" + yük baytları 0–7) içindeki alanlardır; gövde (yük baytları 8–17: kişi sayısı,
 * pil, sağlık vb.) bu sınıfa hiç girmez, aktarıcı onları okumadan bayt bayt kopyalar (K2, AC-18).
 *
 * @property version başlıktaki 4 bitlik protokol sürümü.
 * @property segIdx segment sırası (tek pakette 0).
 * @property segTotal toplam segment (tek pakette 1).
 * @property sessionId işaretsiz 32 bitlik oturum kimliği (Long içinde, 0..4294967295).
 * @property seq işaretsiz 16 bitlik sıra numarası.
 * @property ttl kalan iletme hakkı (routing baytının üst 4 biti).
 * @property hop şimdiye kadarki aktarım sayısı (routing baytının alt 4 biti, K14).
 */
data class RelayHeader(
    val version: Int,
    val segIdx: Int,
    val segTotal: Int,
    val sessionId: Long,
    val seq: Int,
    val ttl: Int,
    val hop: Int,
) {
    /** Bu paket örneğinin yineleme anahtarı (S6-2 dedup önbelleği kullanır). */
    val key: RelayKey get() = RelayKey(sessionId = sessionId, seq = seq, segIdx = segIdx)
}

/**
 * Bir paket "örneğinin" kimliği. [RelayHeader.hop] bilerek anahtarda YOK: aynı paketin farklı aktarıcılardan
 * farklı hop değerleriyle gelen kopyaları aynı örnek sayılır ve ikinci kez iletilmez (yayın fırtınası önlenir).
 */
data class RelayKey(val sessionId: Long, val seq: Int, val segIdx: Int)
