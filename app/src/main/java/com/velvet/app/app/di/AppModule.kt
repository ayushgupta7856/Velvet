package com.velvet.app.app.di

import android.content.Context
import androidx.room.Room
import com.velvet.app.core.data.db.VelvetDatabase
import com.velvet.app.core.llm.LlamaCppEngine
import com.velvet.app.core.llm.LlmEngine
import com.velvet.app.core.security.KeystoreCrypto
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): VelvetDatabase {
        System.loadLibrary("sqlcipher")
        val factory = SupportOpenHelperFactory(KeystoreCrypto.databasePassphrase(context))
        return Room.databaseBuilder(context, VelvetDatabase::class.java, VelvetDatabase.NAME)
            .openHelperFactory(factory)
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
    }

    @Provides fun messageDao(db: VelvetDatabase) = db.messages()
    @Provides fun stateDao(db: VelvetDatabase) = db.states()
    @Provides fun memoryDao(db: VelvetDatabase) = db.memories()
    @Provides fun customDao(db: VelvetDatabase) = db.customCharacters()
    @Provides fun groupDao(db: VelvetDatabase) = db.groups()

    @Provides
    @Singleton
    fun json(): Json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class EngineModule {
    @Binds
    @Singleton
    abstract fun llmEngine(impl: LlamaCppEngine): LlmEngine
}
