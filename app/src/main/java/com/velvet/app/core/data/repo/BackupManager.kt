package com.velvet.app.core.data.repo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.room.withTransaction
import com.velvet.app.core.data.db.ConversationStateEntity
import com.velvet.app.core.data.db.CustomCharacterEntity
import com.velvet.app.core.data.db.MemoryEntity
import com.velvet.app.core.data.db.MessageEntity
import com.velvet.app.core.data.db.VelvetDatabase
import com.velvet.app.core.data.model.UserProfile
import com.velvet.app.core.llm.LlmEngine
import com.velvet.app.core.security.KeystoreCrypto
import com.velvet.app.core.security.PasswordCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.system.exitProcess

@Serializable private data class BMessage(val id: Long, val c: String, val u: Boolean, val t: String, val alt: String, val sel: Int, val at: Long, val p: Boolean,
                                          val k: String = "text", val m: String? = null, val d: Long = 0, val s: String? = null)
@Serializable private data class BState(val c: String, val aff: Int, val mood: String, val last: Long, val lastU: Long, val sum: String,
                                        val sumId: Long, val fav: Boolean, val pro: Boolean)
@Serializable private data class BMemory(val c: String, val t: String, val type: String, val imp: Int, val at: Long, val f: Long?, val fu: Boolean,
                                         val pin: Boolean, val emb: String?)
@Serializable private data class BCustom(val id: String, val json: String, val at: Long)
@Serializable private data class BGroup(val id: String, val name: String, val members: String, val at: Long)
@Serializable private data class Backup(val version: Int = 1, val created: Long, val profile: UserProfile,
                                        val messages: List<BMessage>, val states: List<BState>, val memories: List<BMemory>,
                                        val custom: List<BCustom>, val groups: List<BGroup> = emptyList())

/** Encrypted backup/restore (password-protected file) and "Delete all data". */
@Singleton
class BackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: VelvetDatabase,
    private val settings: SettingsRepository,
    private val engine: LlmEngine,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun export(uri: Uri, password: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val msgs = db.messages().all()
            val b = Backup(
                created = System.currentTimeMillis(),
                profile = settings.currentProfile(),
                messages = msgs.map { BMessage(it.id, it.characterId, it.fromUser, it.text, it.alternates, it.selectedAlternate, it.createdAt, it.proactive, it.kind, it.mediaPath, it.durationMs, it.speakerId) },
                states = db.states().all().map { BState(it.characterId, it.affection, it.mood, it.lastInteraction, it.lastUserMessageAt, it.summary, it.summarizedUpToId, it.favourite, it.proactiveEnabled) },
                memories = db.memories().all().map { BMemory(it.characterId, it.text, it.type, it.importance, it.createdAt, it.followUpDay, it.followedUp, it.pinned,
                    it.embedding?.let { e -> Base64.encodeToString(e, Base64.NO_WRAP) }) },
                custom = db.customCharacters().all().map { BCustom(it.id, it.json, it.createdAt) },
                groups = db.groups().observe().first().map { BGroup(it.id, it.name, it.memberIds, it.createdAt) },
            )
            val bytes = PasswordCrypto.encrypt(json.encodeToString(Backup.serializer(), b).toByteArray(), password)
            context.contentResolver.openOutputStream(uri, "w")!!.use { it.write(bytes) }
            msgs.size
        }
    }

    suspend fun restore(uri: Uri, password: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val blob = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val plain = try { PasswordCrypto.decrypt(blob, password) } catch (e: Exception) { throw IllegalArgumentException("Wrong password or not a Velvet backup") }
            val b = json.decodeFromString(Backup.serializer(), String(plain))
            db.withTransaction {
                db.messages().deleteAll(); db.states().deleteAll(); db.memories().deleteAll(); db.customCharacters().deleteAll(); db.groups().deleteAll()
                db.messages().insertAll(b.messages.map { MessageEntity(it.id, it.c, it.u, it.t, it.alt, it.sel, it.at, it.p,
                    kind = if (it.m != null && java.io.File(it.m).exists()) it.k else "text", mediaPath = it.m, durationMs = it.d, speakerId = it.s) })
                db.states().upsertAll(b.states.map { ConversationStateEntity(it.c, it.aff, it.mood, it.last, it.lastU, it.sum, it.sumId, favourite = it.fav, proactiveEnabled = it.pro,
                    lastExtractedId = b.messages.filter { m -> m.c == it.c }.maxOfOrNull { m -> m.id } ?: 0) })
                db.memories().insertAll(b.memories.map { MemoryEntity(characterId = it.c, text = it.t, type = it.type, importance = it.imp, createdAt = it.at,
                    followUpDay = it.f, followedUp = it.fu, pinned = it.pin, embedding = it.emb?.let { e -> Base64.decode(e, Base64.NO_WRAP) }) })
                b.custom.forEach { db.customCharacters().upsert(CustomCharacterEntity(it.id, it.json, it.at)) }
                b.groups.forEach { db.groups().upsert(com.velvet.app.core.data.db.GroupEntity(it.id, it.name, it.members, it.at)) }
            }
            settings.saveProfile(b.profile)
            engine.resetCache()
            b.messages.size
        }
    }

    /** Removes chats, memories, profile, settings and the database key, then restarts the app. */
    suspend fun deleteAllData(alsoModels: Boolean): Unit = withContext(Dispatchers.IO) {
        runCatching { engine.unload() }
        runCatching { db.clearAllTables() }
        db.close()
        context.deleteDatabase(VelvetDatabase.NAME)
        KeystoreCrypto.destroy(context)
        settings.clearAll()
        if (alsoModels) File(context.filesDir, "models").deleteRecursively()
        context.cacheDir.deleteRecursively()
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (intent != null) context.startActivity(intent)
        exitProcess(0)
    }

    fun databaseSizeBytes(): Long = context.getDatabasePath(VelvetDatabase.NAME).let { f ->
        listOf(f, File(f.path + "-wal"), File(f.path + "-shm")).sumOf { if (it.exists()) it.length() else 0L }
    }
}
