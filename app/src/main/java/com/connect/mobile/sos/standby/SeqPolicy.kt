package com.connect.mobile.sos.standby

import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.SosState
import java.util.Random

/**
 * OSP-87 (#4, K2): seqNum'un tek yetkilisi (tasarım §4.3, D7, D11).
 * - İlk seq 0; seq yalnızca ProfileChanged, Heartbeat ve her SosActive geri yüklemesinde artar.
 * - 65535 bir kez yayınlanır; sonraki artışta yeni sessionId ile seq 0 (FakeSosController ile aynı).
 * - Oturum içinde ve yeniden başlatmalar arasında asla azalmaz.
 */
object SeqPolicy {
    const val INITIAL_SEQ = 0

    /** seq < 65535 → seq+1; seq == 65535 → yeni sessionId ile [INITIAL_SEQ]. Başlangıç zamanı korunur. */
    fun next(current: SosState.SosActive, newSessionId: () -> Long): SosState.SosActive =
        if (current.seq >= SosProtocol.UINT16_MAX) {
            current.copy(sessionId = newSessionId(), seq = INITIAL_SEQ)
        } else {
            current.copy(seq = current.seq + 1)
        }

    /** D7: her SosActive geri yüklemesi = next(geri yüklenen); next() döndürmedikçe aynı sessionId. */
    fun onRestore(restored: SosState.SosActive, newSessionId: () -> Long): SosState.SosActive =
        next(restored, newSessionId)

    /**
     * D10: sıfırdan farklı, işaretsiz 32 bitlik yeni sessionId (#4 üretir, #9 okur). FakeSosController ile
     * aynı algoritma: `nextInt()` işaretsiz UInt32'ye çevrilir, 0 gelirse yeniden çekilir.
     */
    fun newSessionId(random: Random): Long {
        var id: Long
        do {
            id = random.nextInt().toLong() and SosProtocol.UINT32_MAX
        } while (id == 0L)
        return id
    }
}
