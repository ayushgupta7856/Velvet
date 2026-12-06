package com.velvet.app.core.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [MessageEntity::class, ConversationStateEntity::class, MemoryEntity::class, CustomCharacterEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class VelvetDatabase : RoomDatabase() {
    abstract fun messages(): MessageDao
    abstract fun states(): StateDao
    abstract fun memories(): MemoryDao
    abstract fun customCharacters(): CustomCharacterDao

    companion object {
        const val NAME = "velvet.db"
    }
}
