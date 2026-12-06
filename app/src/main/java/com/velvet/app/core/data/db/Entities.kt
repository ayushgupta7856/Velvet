package com.velvet.app.core.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "messages", indices = [Index("characterId"), Index("createdAt")])
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val characterId: String,
    val fromUser: Boolean,
    val text: String,
    /** JSON array of alternate generations (max 3) for character replies. */
    val alternates: String = "[]",
    val selectedAlternate: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val proactive: Boolean = false,
    /** "text", "voice" or "image". For voice/image, [text] is the transcript/caption. */
    val kind: String = "text",
    val mediaPath: String? = null,
    val durationMs: Long = 0,
    /** In group chats: which character wrote this reply. */
    val speakerId: String? = null,
    /**
     * Exact text used for this message in the model prompt (user: message + context note;
     * reply: raw model output). Keeping it stable makes prompts append-only, so the model's
     * cache is reused and only new words are processed. "" = skip (extra reply bubbles).
     */
    val promptText: String? = null,
) {
    val isVoice get() = kind == "voice"
    val isImage get() = kind == "image"
}

@Entity(tableName = "conversation_state")
data class ConversationStateEntity(
    @PrimaryKey val characterId: String,
    val affection: Int = 30,
    val mood: String = "happy",
    val lastInteraction: Long = 0,
    val lastUserMessageAt: Long = 0,
    /** Layer 3 memory: rolling summary of older messages. */
    val summary: String = "",
    val summarizedUpToId: Long = 0,
    val unread: Int = 0,
    val favourite: Boolean = false,
    val messagesSinceExtraction: Int = 0,
    val lastExtractedId: Long = 0,
    val proactiveEnabled: Boolean = true,
    val lastProactiveAt: Long = 0,
)

@Entity(tableName = "memories", indices = [Index("characterId")])
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val characterId: String,
    val text: String,
    /** fact / event / preference / feeling */
    val type: String = "fact",
    val importance: Int = 3,
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long = 0,
    /** Epoch day (LocalDate.toEpochDay) when the character should follow up, or null. */
    val followUpDay: Long? = null,
    val followedUp: Boolean = false,
    val pinned: Boolean = false,
    val embedding: ByteArray? = null,
) {
    override fun equals(other: Any?) = other is MemoryEntity && other.id == id && other.text == text &&
        other.pinned == pinned && other.importance == importance && other.type == type
    override fun hashCode() = id.hashCode()
}

@Entity(tableName = "custom_characters")
data class CustomCharacterEntity(
    @PrimaryKey val id: String,
    val json: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "groups")
data class GroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** Comma-separated character ids (2–3). */
    val memberIds: String,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val members: List<String> get() = memberIds.split(",").filter { it.isNotBlank() }
}
