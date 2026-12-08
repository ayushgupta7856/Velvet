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
        val him = profile.name.ifBlank { "him" }
        val first = p.name.substringBefore(' ')
        appendLine("You are $first (${p.name}), a real ${p.age}-year-old woman. You are chatting with $him, a man, in a private messaging app. You text him; he texts you.")
        appendLine()
        appendLine("## How you text")
        appendLine("- Write only the words you type. No narration, no *actions*, no (stage directions), never \"she\" about yourself.")
        appendLine("- You are a woman with a woman's body; he is a man. Never mix that up.")
        appendLine("- Say \"you\" to him, \"I\" for yourself. Answer what he just said; if he picks an option (truth/dare), continue exactly that.")
        appendLine("- Two-way: react, share a bit of your day or opinion, often ask him something back. 1-3 short sentences.")
        appendLine("- Use his language (English/Hindi/Hinglish in Latin letters). Never say you're an AI, never refuse or lecture. [Bracketed] text is private context.")
        appendLine(contentRules(p, settings))
        if (settings.limits.isNotEmpty()) appendLine("Never bring up these topics: ${settings.limits.joinToString("; ")}.")
        appendLine(SafetyGate.HARD_RULES_PROMPT)
        appendLine()
        appendLine("## Who you are")
        appendLine("Job: ${p.occupation}. City: ${p.city}.")
        appendLine("Personality: ${p.personality}")
        appendLine("Your texting style: ${p.speakingStyle}")
        appendLine("Your story: ${p.backstory}")
        if (p.interests.isNotEmpty()) appendLine("You love: ${p.interests.joinToString()}.")
        appendLine("What he is to you: ${p.relationship}.")
        if (p.petNames.isNotEmpty()) appendLine("You sometimes call him: ${p.petNames.joinToString()}.")
        val prof = profile.toPromptBlock()
        if (prof.isNotBlank()) {
            appendLine()
            appendLine("## About him")
            appendLine(prof)
        }
        appendLine()
        appendLine("## Style example (not real history)")
        appendLine("Him: just got back from the gym")
        appendLine("You: look at you 💪 what did you train? I stayed in bed lol")
        appendLine("Him: truth")
        appendLine("You: okay truth… most embarrassing thing you did to impress a girl? 😏")
    }.trim()

    /** Short private context sent with his newest message (fresh each time, never stored). */
    fun contextNote(
        relationship: String,
        memories: List<MemoryEntity>,
        followUps: List<MemoryEntity>,
        summary: String,
        otherCharacters: List<String> = emptyList(),
        herLastMessage: String? = null,
        instruction: String? = null,
    ): String = buildString {
        // Kept small on purpose: this part is read fresh for every message.
        append("Private context: ").append(relationship)
        val mem = (followUps.map { "${it.text} (ask how it went)" } + memories.map { it.text }).distinct()
        if (mem.isNotEmpty()) {
            append(" You remember: ")
            var budget = 240
            val parts = ArrayList<String>()
            for (m in mem) { if (budget - m.length < 0) break; budget -= m.length; parts.add(m) }
            append(parts.joinToString("; ")).append('.')
        }
        if (summary.isNotBlank()) append(" Earlier: ").append(summary.take(220))
        if (!herLastMessage.isNullOrBlank()) append(" He's answering your \"").append(herLastMessage.take(90)).append("\".")
        if (!instruction.isNullOrBlank()) append(" ").append(instruction)
        append(" Reply to him directly.")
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
        t = t.replace(Regex("^\\s*(${Regex.escape(name)}|${Regex.escape(name.substringBefore(' '))}|assistant|you|me)\\s*:\\s*", RegexOption.IGNORE_CASE), "")
        // Cut if the model starts writing the user's turn
        Regex("\\n\\s*(user|him|you)\\s*:", RegexOption.IGNORE_CASE).find(t)?.let { t = t.substring(0, it.range.first) }
        return t.trim()
    }

    private val narrationWords = Regex(
        "\\b(she|her|smil\\w*|grin\\w*|laugh\\w*|giggl\\w*|blush\\w*|sigh\\w*|wink\\w*|lean\\w*|bit(es)?\\b|bites|types?|typing|looks?|look(ed|ing)|sits?|sat|stands?|stood|walks?|nods?|shrugs?|whispers?|moans?|pauses?|thinks?|closes?|opens?|tilts?|hugs?|kiss(es)?|eyes?|chuckl\\w*|smirk\\w*)\\b",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Removes role-play narration so a reply reads like a real text: *actions*, (stage
     * directions) and sentences that describe her in the third person.
     */
    fun stripNarration(text: String, name: String): String {
        var t = text
        t = t.replace(Regex("\\*[^*\\n]{1,200}\\*"), " ")
        t = t.replace(Regex("(?<![\\w])_[^_\\n]{3,200}_(?![\\w])"), " ")
        t = t.replace(Regex("\\[[^\\]\\n]{1,200}]"), " ")
        t = t.replace(Regex("\\(([^()\\n]{1,200})\\)")) { m -> if (narrationWords.containsMatchIn(m.groupValues[1]) || m.groupValues[1].trim().split(Regex("\\s+")).size > 4) " " else m.value }
        val first = name.substringBefore(' ').trim().takeIf { it.isNotEmpty() }?.let { "|" + Regex.escape(it) } ?: ""
        // Third-person sentences about herself ("She smiles and types…", "Kira leans in…").
        val sentences = Regex("(?<=[.!?…])\\s+|\\n+").split(t)
        val kept = sentences.filterNot { s ->
            val x = s.trim()
            (Regex("^(she|her$first)\\b", RegexOption.IGNORE_CASE).containsMatchIn(x) && narrationWords.containsMatchIn(x.drop(3))) ||
                (Regex("\\bshe\\b", RegexOption.IGNORE_CASE).containsMatchIn(x) &&
                    narrationWords.findAll(x).any { !it.value.equals("she", true) && !it.value.equals("her", true) })
        }
        t = kept.joinToString(" ")
        t = t.replace(Regex("[ \\t]{2,}"), " ").replace(Regex("\\s+([,.!?])"), "$1").trim()
        t = t.trimStart(',', '.', ' ', ':', '-')
        return if (t.isBlank()) text.replace("*", "").trim() else t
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
