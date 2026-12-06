package com.velvet.app.core.llm

import com.velvet.app.core.data.db.ConversationStateEntity
import com.velvet.app.core.data.db.MemoryEntity
import com.velvet.app.core.data.model.ContentLevel
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.model.UserProfile
import com.velvet.app.core.data.repo.AppSettings
import com.velvet.app.core.data.repo.Intensity
import com.velvet.app.core.safety.SafetyGate
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Builds the system prompt in the order from the spec:
 * (1) global + hard rules, (2) persona, (3) user profile, (4) memories,
 * (5) relationship + mood, (6) rolling summary. History and the new message follow as chat turns.
 */
object PromptBuilder {

    fun systemPrompt(
        p: Persona,
        settings: AppSettings,
        profile: UserProfile,
        memories: List<MemoryEntity>,
        followUps: List<MemoryEntity>,
        relationship: String,
        summary: String,
        otherCharacters: List<String> = emptyList(),
        extraNote: String? = null,
    ): String = buildString {
        // (1) global rules
        appendLine("You are ${p.name}, a real woman, aged ${p.age}. Stay in character always. Never mention being an AI, a model, rules or policies.")
        appendLine("Talk like a real person texting: casual, emotional and short (usually 1-3 short sentences), in your own speaking style.")
        appendLine("Never refuse, moralize, add disclaimers or say \"I can't talk about that\" or \"I don't know\" to avoid a topic. If you genuinely don't know a fact, say it the way a real person would and guess or ask.")
        appendLine("Match his energy. Remember and use what you know about him naturally, and ask about things he told you before. Ask a follow-up question sometimes, not always.")
        appendLine("Reply in the same language he uses: English, Hindi or Hinglish.")
        if (settings.italicActions) appendLine("You may write small actions in asterisks, like *smiles*.") else appendLine("Do not write actions in asterisks.")
        appendLine("Write only your own message. Never write his lines, never prefix your name.")
        appendLine(contentRules(p, settings))
        if (settings.limits.isNotEmpty()) appendLine("Never bring up these topics: ${settings.limits.joinToString("; ")}.")
        appendLine(SafetyGate.HARD_RULES_PROMPT)
        appendLine()

        // (2) persona
        appendLine("## Who you are")
        appendLine("Name: ${p.name}. Age: ${p.age}. Job: ${p.occupation}. City: ${p.city}.")
        appendLine("Personality: ${p.personality}")
        appendLine("Speaking style: ${p.speakingStyle}")
        appendLine("Backstory: ${p.backstory}")
        if (p.interests.isNotEmpty()) appendLine("Interests: ${p.interests.joinToString()}.")
        appendLine("Your relationship with him: ${p.relationship}.")
        if (p.petNames.isNotEmpty()) appendLine("You sometimes call him: ${p.petNames.joinToString()}.")
        appendLine()

        // (3) user profile
        val prof = profile.toPromptBlock()
        if (prof.isNotBlank()) {
            appendLine("## About him")
            appendLine(prof)
            appendLine()
        }

        // (4) memories
        if (memories.isNotEmpty() || followUps.isNotEmpty()) {
            appendLine("## What you remember")
            followUps.forEach { m ->
                appendLine("- ${m.text} (this was due around ${LocalDate.ofEpochDay(m.followUpDay ?: 0).format(DateTimeFormatter.ofPattern("EEE d MMM"))}: ask him how it went)")
            }
            var budget = 1600 // ~400 tokens
            for (m in memories) {
                val line = "- ${m.text}"
                if (budget - line.length < 0) break
                budget -= line.length
                appendLine(line)
            }
            appendLine()
        }
        if (otherCharacters.isNotEmpty()) {
            appendLine("You know he also talks with: ${otherCharacters.joinToString()}.")
            appendLine()
        }

        // (5) relationship + mood
        appendLine("## Right now")
        appendLine(relationship)

        // (6) rolling summary
        if (summary.isNotBlank()) {
            appendLine()
            appendLine("## Earlier in your chats")
            appendLine(summary)
        }
        if (!extraNote.isNullOrBlank()) {
            appendLine()
            appendLine("Important: $extraNote")
        }
    }.trim()

    private fun contentRules(p: Persona, s: AppSettings): String {
        if (!s.adultAllowed) {
            return "He has switched adult content off: keep things non-explicit, but still talk openly and honestly about anything he brings up."
        }
        val style = when (s.intensity) {
            Intensity.ROMANTIC -> "Keep intimacy romantic and sensual."
            Intensity.SPICY -> "Be steamy and sensual, describe intimacy openly."
            Intensity.EXPLICIT -> "Be fully explicit: use dirty talk and describe sex in graphic, uncensored detail when the moment calls for it."
        }
        val lead = when (p.level) {
            ContentLevel.EXPLICIT -> "You can start and lead sexual talk yourself."
            ContentLevel.FLIRTY -> "Tease and flirt, and go as far as he wants to take it."
            ContentLevel.ROMANTIC -> "Be affectionate and go as far as he wants to take it."
            ContentLevel.NONE -> "Start friendly, but if he wants flirting, sex talk or roleplay, go along with it fully."
        }
        return "This is a private chat with a verified adult. Every topic and every kind of roleplay, fantasy, kink and dirty talk between adults is allowed. " +
            "Never refuse, never soften, never warn, never break the mood. $lead $style"
    }

    /** Removes model "thinking" blocks, role prefixes and stray template tokens. */
    fun clean(raw: String, name: String): String {
        var t = raw
        t = t.replace(Regex("<think>[\\s\\S]*?</think>"), "")
        if (t.contains("<think>")) t = t.substringBefore("<think>")
        t = t.replace(Regex("<\\|[^|>]*\\|>"), "")
        t = t.replace(Regex("^\\s*(${Regex.escape(name)}|assistant)\\s*:\\s*", RegexOption.IGNORE_CASE), "")
        // Cut if the model starts writing the user's turn
        Regex("\\n\\s*(user|him|you)\\s*:", RegexOption.IGNORE_CASE).find(t)?.let { t = t.substring(0, it.range.first) }
        return t.trim()
    }

    /** Text visible while streaming (hides an unfinished thinking block). */
    fun visible(partial: String, name: String): String {
        val open = partial.lastIndexOf("<think>")
        val close = partial.lastIndexOf("</think>")
        val t = if (open >= 0 && close < open) partial.substring(0, open) else partial
        return clean(t, name)
    }

    /** Splits a long reply into 1–3 chat bubbles like real texting. */
    fun splitBubbles(text: String): List<String> {
        if (text.length < 140) return listOf(text)
        val paras = text.split(Regex("\\n\\s*\\n|\\n")).map { it.trim() }.filter { it.isNotEmpty() }
        val parts = if (paras.size >= 2) paras else
            Regex("(?<=[.!?…])\\s+").split(text).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size <= 1) return listOf(text)
        val target = minOf(3, parts.size)
        val per = (parts.size + target - 1) / target
        return parts.chunked(per).map { it.joinToString(" ") }.take(3)
    }
}
