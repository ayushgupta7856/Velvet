package com.velvet.app.core.data.repo

import com.velvet.app.core.data.db.ConversationStateEntity
import com.velvet.app.core.data.db.MemoryDao
import com.velvet.app.core.data.db.MessageDao
import com.velvet.app.core.data.db.MessageEntity
import com.velvet.app.core.data.db.StateDao
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ChatRepository @Inject constructor(
    private val messages: MessageDao,
    private val states: StateDao,
    private val memories: MemoryDao,
    private val json: Json,
) {
    private val listSer = ListSerializer(String.serializer())

    fun observeMessages(cid: String): Flow<List<MessageEntity>> = messages.observe(cid)
    fun observeState(cid: String) = states.observe(cid)
    fun observeStates() = states.observeAll()
    fun previews() = messages.previews()

    suspend fun state(cid: String): ConversationStateEntity = states.get(cid) ?: ConversationStateEntity(cid)
    suspend fun saveState(s: ConversationStateEntity) = states.upsert(s)
    suspend fun updateState(cid: String, block: (ConversationStateEntity) -> ConversationStateEntity) =
        states.upsert(block(state(cid)))

    suspend fun recent(cid: String, limit: Int) = messages.latest(cid, limit).reversed()
    suspend fun after(cid: String, id: Long) = messages.after(cid, id)
    suspend fun range(cid: String, after: Long, upTo: Long) = messages.range(cid, after, upTo)
    suspend fun get(id: Long) = messages.get(id)
    suspend fun count(cid: String) = messages.count(cid)

    suspend fun addUser(cid: String, text: String): Long =
        messages.insert(MessageEntity(characterId = cid, fromUser = true, text = text))

    suspend fun addGroupReply(groupId: String, speakerId: String, text: String): Long =
        messages.insert(MessageEntity(characterId = groupId, fromUser = false, text = text, speakerId = speakerId))

    suspend fun addReply(cid: String, text: String, proactive: Boolean = false, promptText: String? = null): Long =
        messages.insert(MessageEntity(characterId = cid, fromUser = false, text = text,
            alternates = json.encodeToString(listSer, listOf(text)), proactive = proactive, promptText = promptText))

    suspend fun setPromptText(id: Long, text: String?) = messages.setPromptText(id, text)

    suspend fun addVoice(cid: String, transcript: String, path: String, durationMs: Long, promptText: String? = null): Long =
        messages.insert(MessageEntity(characterId = cid, fromUser = false, text = transcript, kind = "voice",
            mediaPath = path, durationMs = durationMs, promptText = promptText))

    suspend fun addImage(cid: String, caption: String, path: String, fromUser: Boolean = false): Long =
        messages.insert(MessageEntity(characterId = cid, fromUser = fromUser, text = caption, kind = "image", mediaPath = path))

    fun alternates(m: MessageEntity): List<String> =
        runCatching { json.decodeFromString(listSer, m.alternates) }.getOrDefault(emptyList()).ifEmpty { listOf(m.text) }

    /** Adds a new alternate (keeps max 3) and selects it. */
    suspend fun addAlternate(m: MessageEntity, text: String) {
        val list = (alternates(m) + text).takeLast(3)
        messages.update(m.copy(text = text, alternates = json.encodeToString(listSer, list), selectedAlternate = list.lastIndex, promptText = null))
    }

    suspend fun selectAlternate(m: MessageEntity, index: Int) {
        val list = alternates(m)
        val i = index.coerceIn(0, list.lastIndex)
        messages.update(m.copy(text = list[i], selectedAlternate = i, promptText = null))
    }

    suspend fun editText(m: MessageEntity, text: String) = messages.update(m.copy(text = text, promptText = null))
    suspend fun delete(id: Long) = messages.delete(id)
    suspend fun deleteAfter(cid: String, id: Long) = messages.deleteAfter(cid, id)

    suspend fun clearChat(cid: String, keepMemories: Boolean) {
        messages.clear(cid)
        val s = state(cid)
        states.upsert(s.copy(summary = "", summarizedUpToId = 0, unread = 0, messagesSinceExtraction = 0, lastExtractedId = 0))
        if (!keepMemories) memories.clear(cid)
    }

    suspend fun forgetEverything(cid: String) {
        messages.clear(cid)
        memories.clear(cid)
        states.delete(cid)
    }

    suspend fun markRead(cid: String) = updateState(cid) { it.copy(unread = 0) }
    suspend fun toggleFavourite(cid: String) = updateState(cid) { it.copy(favourite = !it.favourite) }
}
