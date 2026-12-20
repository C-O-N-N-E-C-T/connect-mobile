package com.connect.mobile.relay

/** relay_off `why` (§6.4). */
enum class RelayOffWhy(val key: String) {
    USER("user"),
    CONSENT_WITHDRAWN("consent_withdrawn"),

    /** Telefonun kendi SOS'u (K4); dönüşte `resume` yazılır. */
    SOS("sos"),
    MODE_CHANGE("mode_change"),

    /** Servis ya da süreç bizim isteğimiz olmadan öldü; süreç ölümünde yeniden başlarken yazılır. */
    SERVICE_KILLED("service_killed"),
}

/** suspend `why` (§6.4). Kendi SOS'unun burada karşılığı YOKTUR: [RelayOffWhy.SOS] yazılır. */
enum class RelaySuspendWhy(val key: String) {
    BATTERY_LOW("battery_low"),
    BATTERY_UNKNOWN("battery_unknown"),
    BT_OFF("bt_off"),
    PERMISSION("permission"),
    ADV_ERROR("adv_error"),
    SCAN_ERROR("scan_error"),
    ;

    companion object {
        /** [SuspendReason.OWN_SOS] için null. */
        fun of(reason: SuspendReason): RelaySuspendWhy? = when (reason) {
            SuspendReason.BATTERY_LOW -> BATTERY_LOW
            SuspendReason.BATTERY_UNKNOWN -> BATTERY_UNKNOWN
            SuspendReason.BLUETOOTH_OFF -> BT_OFF
            SuspendReason.PERMISSION_MISSING -> PERMISSION
            SuspendReason.ADVERTISER_ERROR -> ADV_ERROR
            SuspendReason.SCANNER_ERROR -> SCAN_ERROR
            SuspendReason.OWN_SOS -> null
        }
    }
}

/**
 * OSP-103 (S6-4, K9): aktarıcı günlüğü, şema §6.4 (`relay_log.jsonl`; gerçeği relay/system/JsonlRelayLog). Her olay
 * için bir yöntem; parametreler yalnızca başlık alanları, rssi, nedenler ve sayaçlardır. Paketin gövde baytları (8–17)
 * bu arayüzden GEÇEMEZ (NFR-SEC-07; JsonlRelayLogTest yansıma ve kaynak metniyle denetler). `bat` her yerde bu telefonun
 * KENDİ pilidir.
 *
 * Yöntemler bloklamaz ve farklı iş parçacıklarından çağrılabilir.
 */
interface RelayLog {
    /** Aktarıcı Active oldu (Off'tan). [cfg] çalışan motorun ayarlarıdır ([RelayRunner.activeRun]). */
    fun relayOn(bat: Int?, cfg: RelayConfig)

    fun relayOff(why: RelayOffWhy)

    /** Active → Suspended. */
    fun suspended(why: RelaySuspendWhy, bat: Int?)

    /** Suspended → Active. */
    fun resumed(bat: Int?)

    /** rx act=fwd; [hop] ve [ttl] gelen paketindir. */
    fun rxForwarded(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int, rssi: Int)

    /** rx act=drop, başlığı okunabilmiş tek bir örnek. */
    fun rxDropped(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int, rssi: Int, why: String)

    /** rx act=drop, başlıksız ve toplu (ör. `parse:MAGIC`, `internal_error`): pencere başına neden başına bir satır. */
    fun rxDroppedTotal(why: String, n: Int)

    /** rx act=drop why=exp_filter, toplu: pencere başına (örnek, hop) başına bir satır. Yalnızca debug deneylerinde. */
    fun rxFiltered(sid: Long, seq: Int, seg: Int, hop: Int, n: Int)

    /** Bir örneğin penceredeki [n] yinelemesi; [hops] sıralı ve farklı hop değerleri. */
    fun dup(sid: Long, seq: Int, seg: Int, n: Int, hops: List<Int>)

    /** İletme döngüsü başladı; [hop] ve [ttl] GİDEN değerlerdir. */
    fun cycle(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int)

    /** Bir yayın penceresi bitti; [n] deneme sırası, [air] onStarted(SUCCESS) görüldü mü. */
    fun tx(sid: Long, seq: Int, seg: Int, n: Int, air: Boolean)

    /** Bekleyen döngünün seq'i yenisiyle değişti (K7). */
    fun replaced(sid: Long, seg: Int, old: Int, new: Int)

    companion object {
        val NONE: RelayLog = object : RelayLog {
            override fun relayOn(bat: Int?, cfg: RelayConfig) = Unit
            override fun relayOff(why: RelayOffWhy) = Unit
            override fun suspended(why: RelaySuspendWhy, bat: Int?) = Unit
            override fun resumed(bat: Int?) = Unit
            override fun rxForwarded(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int, rssi: Int) = Unit
            override fun rxDropped(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int, rssi: Int, why: String) = Unit
            override fun rxDroppedTotal(why: String, n: Int) = Unit
            override fun rxFiltered(sid: Long, seq: Int, seg: Int, hop: Int, n: Int) = Unit
            override fun dup(sid: Long, seq: Int, seg: Int, n: Int, hops: List<Int>) = Unit
            override fun cycle(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int) = Unit
            override fun tx(sid: Long, seq: Int, seg: Int, n: Int, air: Boolean) = Unit
            override fun replaced(sid: Long, seg: Int, old: Int, new: Int) = Unit
        }
    }
}
