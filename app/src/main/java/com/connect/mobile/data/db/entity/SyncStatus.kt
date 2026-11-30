package com.connect.mobile.data.db.entity

/**
 * OSP-85: yerel satırın sunucuya gönderilme durumu. Room enum'ları adıyla TEXT olarak saklar
 * ('PENDING' / 'SYNCED'); okunabilir olduğu ve backend'e (#14) aynı metinle taşınabildiği için tamsayı
 * kod yerine ad seçildi. Yeni satır her zaman [PENDING] başlar; Sprint 6 senkronu başarıyla gönderdiği
 * satırı [SYNCED] yapar.
 */
enum class SyncStatus {
    PENDING,
    SYNCED,
    ;

    companion object {
        /** Şema varsayılanı (`@ColumnInfo(defaultValue = ...)`); enum adıyla birebir aynı olmalı. */
        const val DEFAULT = "PENDING"
    }
}
