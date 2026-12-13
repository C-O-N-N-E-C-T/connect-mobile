package com.connect.mobile.rescuer.scan

import com.connect.mobile.protocol.RejectReason

/**
 * OSP-89 (FR-R-14): Kurtarıcı BLE taramasında ilk yakalama, güncelleme ve red olaylarını
 * deneysel yerel log dosyasına (veya testte sahte alıcıya) aktaran arayüz.
 *
 * Sağlık alanları veya kişisel veri içermez; yalnızca anonim oturum/sıra/sinyal zaman
 * damgalarını ve yapılandırılmış red nedenlerini kaydeder.
 */
interface ObservationLogSink {
    fun recordCapture(
        eventKind: CaptureEventKind,
        sessionId: Long,
        seqNum: Int,
        segIdx: Int,
        rssi: Int,
        hopCount: Int,
        wallTimeMs: Long,
        elapsedTimeMs: Long,
    )

    fun recordRejected(
        reason: RejectReason,
        companyId: Int,
        payloadSize: Int,
        wallTimeMs: Long,
        elapsedTimeMs: Long,
    )

    companion object {
        val NO_OP: ObservationLogSink = object : ObservationLogSink {
            override fun recordCapture(
                eventKind: CaptureEventKind,
                sessionId: Long,
                seqNum: Int,
                segIdx: Int,
                rssi: Int,
                hopCount: Int,
                wallTimeMs: Long,
                elapsedTimeMs: Long,
            ) = Unit

            override fun recordRejected(
                reason: RejectReason,
                companyId: Int,
                payloadSize: Int,
                wallTimeMs: Long,
                elapsedTimeMs: Long,
            ) = Unit
        }
    }
}
