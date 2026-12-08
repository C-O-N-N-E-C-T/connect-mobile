package com.connect.mobile.victim.profile

import com.connect.mobile.sos.broadcast.PacketInputs
import com.connect.mobile.sos.broadcast.PacketInputsSource

/**
 * OSP-91 ↔ OSP-88 (K3): BLE paketinin profil girdileri.
 *
 * Her çağrıda depodan güncel profil okunur; önbellek yoktur. Böylece geri çekilen rıza ya da silinen profil, bir
 * sonraki pakette asla eski değerle gitmez. Kayıt yoksa varsayılan profil kullanılır: 1 kişi, tüm rıza bitleri 0
 * ([PacketInputs.NO_PROFILE] ile aynı). Acil durum kişisi pakete hiç girmez ([VictimProfile.toHealthInfo]).
 *
 * Okuma hata verirse istisna yayıncıya geçer; yayıncı bu durumda sağlık baytlarını göndermez (AC-27).
 */
class ProfilePacketInputs(private val store: VictimProfileStore) : PacketInputsSource {
    override suspend fun current(): PacketInputs {
        val profile = store.read() ?: VictimProfile.DEFAULT
        return PacketInputs(headcount = profile.headcount, health = profile.toHealthInfo())
    }
}
