package com.velvet.app.core.llm

import com.velvet.app.core.data.db.MessageEntity
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.memory.MemoryRepository
import com.velvet.app.core.relationship.RelationshipEngine
import com.velvet.app.core.safety.HardRule
import com.velvet.app.core.safety.OutputVerdict
import com.velvet.app.core.safety.SafetyGate
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

data class GenerationResult(val text: String, val followUpIds: List<Long>, val replacedBySafety: Boolean)

/**
 * Builds the prompt for a character, streams a reply from the on-device model, and runs the
 * output safety check (regenerate once with a steering note, then fall back to a deflection).
 */
@Singleton
class ReplyGenerator @Inject constructor(
    private val engine: LlmEngine,
    private val modelManager: ModelManager,
    private val chats: ChatRepository,
    private val memories: MemoryRepository,
    private val settingsRepo: SettingsRepository,
    private val characters: CharacterRepository,
    private val relationship: RelationshipEngine,
    private val safety: SafetyGate,
) {
    suspend fun buildTurns(
        p: Persona,
        history: List<MessageEntity>,
        query: String,
        extraNote: String? = null,
        maxTokens: Int,
    ): Pair<List<ChatTurn>, List<Long>> {
        val s = settingsRepo.current()
        val profile = settingsRepo.currentProfile()
        val state = chats.state(p.id)
        val retrieved = memories.retrieve(p.id, query.ifBlank { history.lastOrNull()?.text ?: p.name })
        val others = if (s.charactersKnowEachOther) {
            chats.observeStates().first().filter { it.characterId != p.id && it.lastInteraction > 0 }
                .mapNotNull { characters.get(it.characterId)?.name }.take(6)
        } else emptyList()
        val system = PromptBuilder.systemPrompt(
            p, s, profile, retrieved.items, retrieved.followUps,
            relationship.promptBlock(p, state), state.summary, others, extraNote,
        )
        // (7) last N messages that fit the context budget
        val ctx = engine.contextLength.takeIf { it > 0 } ?: 4096
        var budget = ctx - maxTokens - engine.countTokens(system) - 64
        val turns = ArrayList<ChatTurn>()
        for (m in history.reversed()) {
            val text = m.text
            val cost = engine.countTokens(text) + 8
            if (budget - cost < 0) break
            budget -= cost
            turns.add(ChatTurn(if (m.fromUser) Role.USER else Role.ASSISTANT, text))
            if (turns.size >= 40) break
        }
        turns.reverse()
        // Chat templates expect the first non-system turn to be the user.
        while (turns.isNotEmpty() && turns.first().role == Role.ASSISTANT && turns.size > 1 && turns[1].role == Role.ASSISTANT) turns.removeAt(0)
        if (turns.isEmpty() || turns.first().role != Role.USER) turns.add(0, ChatTurn(Role.USER, "(he opens the chat)"))
        return (listOf(ChatTurn(Role.SYSTEM, system)) + turns) to retrieved.followUps.map { it.id }
    }

    fun sampling(p: Persona, maxTokens: Int, tempOffset: Float) = SamplingSettings(
        temperature = (p.temperature + tempOffset).coerceIn(0.1f, 1.6f),
        maxTokens = maxTokens,
    )

    /**
     * Generates a reply to the conversation as it is in the database (the last message is
     * usually the user's). [onPartial] receives the visible text while streaming.
     */
    suspend fun generate(
        p: Persona,
        history: List<MessageEntity>,
        instruction: String? = null,
        onPartial: (String) -> Unit = {},
    ): GenerationResult {
        if (!modelManager.ensureLoaded()) throw LlmException("No AI model installed. Download one in Settings → Model.")
        val s = settingsRepo.current()
        val query = history.lastOrNull { it.fromUser }?.text.orEmpty()
        var note: String? = instruction
        var lastFail: OutputVerdict.Fail? = null
        repeat(2) { attempt ->
            val (turns, followUps) = buildTurns(p, history, query, note, s.maxReplyTokens)
            val prompt = engine.formatPrompt(turns, true)
            val sb = StringBuilder()
            engine.generate(prompt, sampling(p, s.maxReplyTokens, s.temperatureOffset)).collect { chunk ->
                sb.append(chunk)
                onPartial(PromptBuilder.visible(sb.toString(), p.name))
            }
            val text = PromptBuilder.clean(sb.toString(), p.name)
            val verdict = if (text.isBlank()) OutputVerdict.Fail(null, "empty") else safety.checkOutput(text)
            if (verdict is OutputVerdict.Ok) return GenerationResult(text, followUps, false)
            lastFail = verdict as OutputVerdict.Fail
            note = listOfNotNull(instruction, safety.steeringNote(verdict)).joinToString(" ")
            if (attempt == 0) onPartial("")
        }
        val rule = lastFail?.rule ?: HardRule.HARM
        val fallback = if (lastFail?.rule == null) "Hmm, say that again? I got distracted thinking about you 😅"
        else safety.deflect(rule, p.petNames.firstOrNull())
        return GenerationResult(fallback, emptyList(), true)
    }

    /** One-off completion used by background jobs (memory extraction, summaries). */
    suspend fun complete(system: String, user: String, maxTokens: Int = 300, temperature: Float = 0.3f): String {
        if (!modelManager.ensureLoaded()) throw LlmException("No model")
        val prompt = engine.formatPrompt(listOf(ChatTurn(Role.SYSTEM, system), ChatTurn(Role.USER, user)), true)
        val sb = StringBuilder()
        engine.generate(prompt, SamplingSettings(temperature = temperature, topP = 0.9f, minP = 0.05f,
            repeatPenalty = 1.05f, maxTokens = maxTokens)).collect { sb.append(it) }
        return PromptBuilder.clean(sb.toString(), "assistant")
    }
}
