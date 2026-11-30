package com.connect.mobile.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * OSP-85: kurtarıcının bir afetzedeye eklediği saha notu (`field_notes`). Aynı afetzedeye birden çok not
 * eklenebilir. id istemcide üretilen UUID metnidir: çevrimdışı oluşturulan not Sprint 6'da tekrar
 * gönderilse bile sunucuda aynı kimlikle tekilleşir (idempotent senkron); otomatik artan sayı cihazlar
 * arasında çakışırdı.
 *
 * Afetzede satırı silinince notları da CASCADE ile silinir.
 */
@Entity(
    tableName = "field_notes",
    foreignKeys = [
        ForeignKey(
            entity = DiscoveredVictimEntity::class,
            parentColumns = ["session_id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["session_id"])],
)
data class FieldNoteEntity(
    @PrimaryKey
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "session_id") val sessionId: Long,
    @ColumnInfo(name = "note_text") val noteText: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "sync_status", defaultValue = SyncStatus.DEFAULT)
    val syncStatus: SyncStatus = SyncStatus.PENDING,
)
