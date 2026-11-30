package com.connect.mobile.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.connect.mobile.data.db.entity.FieldNoteEntity
import kotlinx.coroutines.flow.Flow

/** OSP-85: saha notları. Not yalnızca eklenir; aynı afetzedeye birden çok not olabilir. */
@Dao
interface FieldNoteDao {
    /** Afetzede satırı yoksa yabancı anahtar ihlali (SQLiteConstraintException) fırlatır. */
    @Insert
    suspend fun insert(note: FieldNoteEntity)

    /** Eskiden yeniye; aynı milisaniyede eklenenler id ile sabit sıralanır. */
    @Query("SELECT * FROM field_notes WHERE session_id = :sessionId ORDER BY created_at ASC, id ASC")
    fun observeFor(sessionId: Long): Flow<List<FieldNoteEntity>>

    @Query("SELECT * FROM field_notes WHERE session_id = :sessionId ORDER BY created_at ASC, id ASC")
    suspend fun notesFor(sessionId: Long): List<FieldNoteEntity>
}
