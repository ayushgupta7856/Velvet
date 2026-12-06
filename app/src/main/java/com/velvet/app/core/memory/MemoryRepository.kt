package com.velvet.app.core.memory

import com.velvet.app.core.data.db.MemoryDao
import com.velvet.app.core.data.db.MemoryEntity
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.exp

data class RetrievedMemories(val items: List<MemoryEntity>, val followUps: List<MemoryEntity>)

/** Layer 2 memory: per-character facts with embedding search. */
@Singleton
class MemoryRepository @Inject constructor(
    private val dao: MemoryDao,
    private val embedder: Embedder,
) {
    fun observe(cid: String) = dao.observe(cid)

    suspend fun add(cid: String, text: String, type: String = "fact", importance: Int = 3,
                    followUpDay: Long? = null, pinned: Boolean = false): Long {
        val clean = text.trim().take(300)
        if (clean.isEmpty()) return -1
        val emb = embedder.embed(clean)
        // Merge near-duplicates (cosine > 0.9 = update instead of add)
        val existing = dao.forCharacter(cid)
        val dup = existing.maxByOrNull { Embedder.cosine(emb, Embedder.fromBytes(it.embedding)) }
        if (dup != null && Embedder.cosine(emb, Embedder.fromBytes(dup.embedding)) > 0.9f) {
            dao.update(dup.copy(text = clean, importance = maxOf(dup.importance, importance),
                followUpDay = followUpDay ?: dup.followUpDay, pinned = dup.pinned || pinned,
                embedding = Embedder.toBytes(emb)))
            return dup.id
        }
        return dao.insert(MemoryEntity(characterId = cid, text = clean, type = type, importance = importance.coerceIn(1, 5),
            followUpDay = followUpDay, pinned = pinned, embedding = Embedder.toBytes(emb)))
    }

    suspend fun update(m: MemoryEntity, newText: String) =
        dao.update(m.copy(text = newText, embedding = Embedder.toBytes(embedder.embed(newText))))

    suspend fun setPinned(m: MemoryEntity, pinned: Boolean) = dao.update(m.copy(pinned = pinned))
    suspend fun delete(id: Long) = dao.delete(id)
    suspend fun markFollowedUp(ids: List<Long>) = ids.forEach { id ->
        dao.all().firstOrNull { it.id == id }?.let { dao.update(it.copy(followedUp = true)) }
    }

    /**
     * Top-k by similarity, weighted by importance and recency; plus pinned memories and
     * anything with a follow-up due today.
     */
    suspend fun retrieve(cid: String, query: String, k: Int = 5): RetrievedMemories {
        val all = dao.forCharacter(cid)
        if (all.isEmpty()) return RetrievedMemories(emptyList(), emptyList())
        val today = LocalDate.now().toEpochDay()
        val followUps = all.filter { !it.followedUp && it.followUpDay != null && it.followUpDay <= today && it.followUpDay >= today - 3 }
        val q = embedder.embed(query)
        val now = System.currentTimeMillis()
        val scored = all.filter { it !in followUps }.map { m ->
            val sim = Embedder.cosine(q, Embedder.fromBytes(m.embedding))
            val ageDays = (now - maxOf(m.createdAt, m.lastUsedAt)) / 86_400_000.0
            val recency = exp(-ageDays / 30.0).toFloat()
            val score = sim * 0.65f + (m.importance / 5f) * 0.25f + recency * 0.10f + if (m.pinned) 0.3f else 0f
            m to score
        }.sortedByDescending { it.second }
        val top = scored.take(k).map { it.first }
        dao.touch(top.map { it.id } + followUps.map { it.id }, now)
        return RetrievedMemories(top, followUps)
    }
}
