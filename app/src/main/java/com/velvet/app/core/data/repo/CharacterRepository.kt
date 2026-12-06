package com.velvet.app.core.data.repo

import android.content.Context
import com.velvet.app.BuildConfig
import com.velvet.app.core.data.db.CustomCharacterDao
import com.velvet.app.core.data.db.CustomCharacterEntity
import com.velvet.app.core.data.model.Persona
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Loads personas from assets/characters/ *.json (built-ins; adult ones exist only in the
 * "full" flavor) plus user-made custom characters from the database.
 */
@Singleton
class CharacterRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json,
    private val customDao: CustomCharacterDao,
    private val settings: SettingsRepository,
) {
    val builtIn: List<Persona> by lazy {
        val names = context.assets.list("characters").orEmpty().filter { it.endsWith(".json") }.sorted()
        names.mapNotNull { file ->
            runCatching {
                context.assets.open("characters/$file").bufferedReader().use { json.decodeFromString(Persona.serializer(), it.readText()) }
            }.getOrNull()
        }.filter { it.age >= 21 && (BuildConfig.ADULT_ENABLED || !it.isAdult) }
    }

    /** Characters visible to the user right now (respects adult toggle and "hide adult"). */
    val visible: Flow<List<Persona>> = combine(customDao.observe(), settings.settings) { custom, s ->
        val all = builtIn + custom.mapNotNull { decode(it) }
        all.filter { p ->
            when {
                !p.isAdult -> true
                !s.adultAllowed -> false
                s.hideAdultCharacters -> false
                else -> true
            }
        }
    }

    suspend fun get(id: String): Persona? =
        builtIn.firstOrNull { it.id == id } ?: customDao.all().firstOrNull { it.id == id }?.let { decode(it) }

    suspend fun saveCustom(p: Persona) =
        customDao.upsert(CustomCharacterEntity(p.id, json.encodeToString(Persona.serializer(), p.copy(custom = true))))

    suspend fun deleteCustom(id: String) = customDao.delete(id)

    private fun decode(e: CustomCharacterEntity) =
        runCatching { json.decodeFromString(Persona.serializer(), e.json) }.getOrNull()
}
