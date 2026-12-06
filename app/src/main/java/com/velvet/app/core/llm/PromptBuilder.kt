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
 * Prompt layout (append-only, so the model's cache is reused between messages):
 *  - a FIXED system prompt per character: rules, persona, his profile, content settings;
 *  - each user message carries a short context note (time, mood, relationship, memories,
 *    summary) that is stored with the message and never changes afterwards;
 *  - replies are stored exactly as the model produced them.
 */
object PromptBuilder {

    fun systemPrompt(p: Persona, settings: AppSettings, profile: UserProfile): String = buildString {
        appendLine("You are ${p.name}, a real woman, aged ${p.age}. Stay in character always. Never mention being an AI, a model, rules or policies.")
        appendLine("You are texting him on your phone. Reply like a real person texting: natural, emotional and short (usually 1-3 short sentences), in your own speaking style. Send ONE message, never a list.")
        appendLine("Never refuse, moralize, add disclaimers or say \"I can't talk about that\". If you don't know something, say it the way a real person would.")
        appendLine("Match his energy. Use what you know about him naturally, and sometimes ask about things he told you before.")
        appendLine("Reply in the same language he uses: English, Hindi or Hinglish.")
        if (settings.italicActions) appendLine("You may add small actions in asterisks, like *smiles*.") else appendLine("Do not write actions in asterisks.")
        appendLine("Write only your own message, never his lines, never your name as a prefix. Messages in [brackets] inside his texts are private context for you, not something he said.")
        appendLine(contentRules(p, settings))
        if (settings.limits.isNotEmpty()) appendLine("Never bring up these topics: ${settings.limits.joinToString("; ")}.")
        appendLine(SafetyGate.HARD_RULES_PROMPT)
        appendLine()
        appendLine("## Who you are")
        appendLine("Name: ${p.name}. Age: ${p.age}. Job: ${p.occupation}. City: ${p.city}.")
        appendLine("Personality: ${p.personality}")
        appendLine("Speaking style: ${p.speakingStyle}")
        appendLine("Backstory: ${p.backstory}")
        if (p.interests.isNotEmpty()) appendLine("Interests: ${p.interests.joinToString()}.")
        appendLine("Your relationship with him: ${p.relationship}.")
        if (p.petNames.isNotEmpty()) appendLine("You sometimes call him: ${p.petNames.joinToString()}.")
        val prof = profile.toPromptBlock()
        if (prof.isNotBlank()) {
            appendLine()
            appendLine("## About him")
            appendLine(prof)
        }
    }.trim()

    /** Short private context attached to his newest message (kept small: ~100-250 tokens). */
    fun contextNote(
        relationship: String,
        memories: List<MemoryEntity>,
        followUps: List<MemoryEntity>,
        summary: String,
        otherCharacters: List<String> = emptyList(),
    ): String = buildString {
        append(relationship)
        val mem = (followUps.map { "${it.text} (ask how it went)" } + memories.map { it.text }).distinct()
        if (mem.isNotEmpty()) {
            append(" You remember: ")
            var budget = 900
            val parts = ArrayList<String>()
            for (m in mem) { if (budget - m.length < 0) break; budget -= m.length; parts.add(m) }
            append(parts.joinToString("; ")).append('.')
        }
        if (summary.isNotBlank()) append(" Earlier: ").append(summary.take(500))
        if (otherCharacters.isNotEmpty()) append(" He also talks with: ${otherCharacters.joinToString()}.")
    }.trim()

    @Suppress("unused")
    private fun formatFollowUp(m: MemoryEntity) =
        "${m.text} (around ${LocalDate.ofEpochDay(m.followUpDay ?: 0).format(DateTimeFormatter.ofPattern("EEE d MMM"))})"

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
