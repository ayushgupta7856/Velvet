package com.velvet.app.core.llm

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class Role(val wire: String) { SYSTEM("system"), USER("user"), ASSISTANT("assistant") }

data class ChatTurn(val role: Role, val content: String)

data class SamplingSettings(
    val temperature: Float = 0.85f,
    val topP: Float = 0.92f,
    val minP: Float = 0.05f,
    val repeatPenalty: Float = 1.1f,
    val repeatLastN: Int = 256,
    val maxTokens: Int = 220,
)

data class LoadConfig(val path: String, val contextLength: Int, val threads: Int, val batchThreads: Int = 0)

data class GenerationStats(
    val promptMs: Float = 0f,
    val tokensPerSecond: Float = 0f,
    val promptTokens: Int = 0,
    val reusedTokens: Int = 0,
    val contextLength: Int = 0,
    val firstTokenMs: Float = 0f,
    val generated: Int = 0,
    val fromCheckpoint: Boolean = false,
)

sealed interface EngineState {
    data object Unloaded : EngineState
    data object Loading : EngineState
    data class Ready(val modelPath: String, val contextLength: Int) : EngineState
    data class Failed(val message: String) : EngineState
}

class LlmException(message: String) : Exception(message)

/**
 * The on-device chat model. Implementations must never send text off the device.
 * Swap the implementation (e.g. for an iOS/MLC backend) behind this interface.
 */
interface LlmEngine {
    val state: StateFlow<EngineState>
    val lastStats: StateFlow<GenerationStats>

    suspend fun load(config: LoadConfig)
    suspend fun unload()
    val isLoaded: Boolean
    val contextLength: Int

    /** Formats the conversation with the model's own chat template. */
    suspend fun formatPrompt(turns: List<ChatTurn>, addAssistantPrefix: Boolean = true): String
    suspend fun countTokens(text: String): Int
    /** Text the template pre-fills for the assistant (e.g. an empty think block); "" if none. */
    suspend fun assistantPrefix(): String

    /**
     * Streams text chunks. Cancelling the collector stops generation.
     * [stable] is the start of the prompt that the next prompt of the same chat will repeat
     * (system prompt + older history); [prompt] is the rest. With a [chatKey] the engine keeps a
     * checkpoint after the stable part (in memory and on disk), so the next message of that chat
     * only reads the new part. One-off prompts pass stable = "" and chatKey = null.
     */
    fun generate(prompt: String, sampling: SamplingSettings, stable: String = "", chatKey: String? = null): Flow<String>
    fun stop()
    suspend fun resetCache()
    /** True if this chat's model state is already saved (in memory or on disk). */
    suspend fun hasCheckpoint(chatKey: String): Boolean = false
    /** Writes the in-memory chat state to disk now. */
    suspend fun saveCheckpoint() {}
}
