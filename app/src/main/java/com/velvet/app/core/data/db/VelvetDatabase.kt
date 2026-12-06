package com.velvet.app.core.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [MessageEntity::class, ConversationStateEntity::class, MemoryEntity::class, CustomCharacterEntity::class, GroupEntity::class],
    version = 4,
    exportSchema = true,
)
abstract class VelvetDatabase : RoomDatabase() {
    abstract fun messages(): MessageDao
    abstract fun states(): StateDao
    abstract fun memories(): MemoryDao
    abstract fun customCharacters(): CustomCharacterDao
    abstract fun groups(): GroupDao

    companion object {
        const val NAME = "velvet.db"
    }
}
