package com.velvet.app.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class ChatPreview(
    val characterId: String,
    val text: String,
    val fromUser: Boolean,
    val createdAt: Long,
)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE characterId = :cid ORDER BY id ASC")
    fun observe(cid: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE characterId = :cid ORDER BY id DESC LIMIT :limit")
    suspend fun latest(cid: String, limit: Int): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE characterId = :cid AND id > :afterId ORDER BY id ASC")
    suspend fun after(cid: String, afterId: Long): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE characterId = :cid AND id > :afterId AND id <= :upTo ORDER BY id ASC")
    suspend fun range(cid: String, afterId: Long, upTo: Long): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun get(id: Long): MessageEntity?

    @Insert
    suspend fun insert(m: MessageEntity): Long

    @Update
    suspend fun update(m: MessageEntity)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE messages SET promptText = :text WHERE id = :id")
    suspend fun setPromptText(id: Long, text: String?)

    @Query("DELETE FROM messages WHERE characterId = :cid AND id > :afterId")
    suspend fun deleteAfter(cid: String, afterId: Long)

    @Query("DELETE FROM messages WHERE characterId = :cid")
    suspend fun clear(cid: String)

    @Query("DELETE FROM messages")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM messages WHERE characterId = :cid")
    suspend fun count(cid: String): Int

    @Query(
        "SELECT m.characterId AS characterId, m.text AS text, m.fromUser AS fromUser, m.createdAt AS createdAt " +
            "FROM messages m JOIN (SELECT characterId, MAX(id) AS mx FROM messages WHERE characterId NOT LIKE 'group_%' GROUP BY characterId) t " +
            "ON m.id = t.mx ORDER BY m.createdAt DESC"
    )
    fun previews(): Flow<List<ChatPreview>>

    @Query("SELECT * FROM messages ORDER BY id ASC")
    suspend fun all(): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(list: List<MessageEntity>)
}

@Dao
interface StateDao {
    @Query("SELECT * FROM conversation_state WHERE characterId = :cid")
    suspend fun get(cid: String): ConversationStateEntity?

    @Query("SELECT * FROM conversation_state WHERE characterId = :cid")
    fun observe(cid: String): Flow<ConversationStateEntity?>

    @Query("SELECT * FROM conversation_state")
    fun observeAll(): Flow<List<ConversationStateEntity>>

    @Query("SELECT * FROM conversation_state")
    suspend fun all(): List<ConversationStateEntity>

    @Upsert
    suspend fun upsert(s: ConversationStateEntity)

    @Upsert
    suspend fun upsertAll(list: List<ConversationStateEntity>)

    @Query("DELETE FROM conversation_state WHERE characterId = :cid")
    suspend fun delete(cid: String)

    @Query("DELETE FROM conversation_state")
    suspend fun deleteAll()
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories WHERE characterId = :cid ORDER BY pinned DESC, createdAt DESC")
    fun observe(cid: String): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories WHERE characterId = :cid")
    suspend fun forCharacter(cid: String): List<MemoryEntity>

    @Query("SELECT * FROM memories")
    suspend fun all(): List<MemoryEntity>

    @Insert
    suspend fun insert(m: MemoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(list: List<MemoryEntity>)

    @Update
    suspend fun update(m: MemoryEntity)

    @Query("UPDATE memories SET lastUsedAt = :now WHERE id IN (:ids)")
    suspend fun touch(ids: List<Long>, now: Long)

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM memories WHERE characterId = :cid")
    suspend fun clear(cid: String)

    @Query("DELETE FROM memories")
    suspend fun deleteAll()
}

@Dao
interface CustomCharacterDao {
    @Query("SELECT * FROM custom_characters ORDER BY createdAt ASC")
    fun observe(): Flow<List<CustomCharacterEntity>>

    @Query("SELECT * FROM custom_characters")
    suspend fun all(): List<CustomCharacterEntity>

    @Upsert
    suspend fun upsert(c: CustomCharacterEntity)

    @Query("DELETE FROM custom_characters WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM custom_characters")
    suspend fun deleteAll()
}

@Dao
interface GroupDao {
    @Query("SELECT * FROM groups ORDER BY createdAt DESC")
    fun observe(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM groups WHERE id = :id")
    suspend fun get(id: String): GroupEntity?

    @Upsert
    suspend fun upsert(g: GroupEntity)

    @Query("DELETE FROM groups WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM groups")
    suspend fun deleteAll()
}
