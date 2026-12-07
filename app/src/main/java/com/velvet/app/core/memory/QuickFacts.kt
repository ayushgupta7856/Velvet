package com.velvet.app.core.memory

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * Instant memory: picks obvious facts out of his message the moment he sends it (name, job,
 * city, likes, people in his life, upcoming events). Works without the AI model, so memories
 * appear right away; the AI-based extraction adds more later in the background.
 */
object QuickFacts {
    data class Fact(val text: String, val type: String, val importance: Int, val followUpDay: Long?)

    private val rules: List<Pair<Regex, (MatchResult) -> Fact?>> = listOf(
        Regex("\\b(?:my name is|call me|i am called|mera naam)\\s+([A-Za-z][A-Za-z ]{1,24}?)(?:[.,!?]|\\s+(?:and|but|hai)\\b|$)", RegexOption.IGNORE_CASE) to
            { m -> Fact("His name is ${m.groupValues[1].trim()}", "fact", 5, null) },
        Regex("\\b(?:i work as|i'm working as|i am working as|my job is|i am an?|i'm an?)\\s+([a-z][a-z ]{2,30}?)(?:\\s+(?:at|in|for)\\s+([a-z0-9 &.]{2,30}))?(?:[.,!?]|$)", RegexOption.IGNORE_CASE) to
            { m -> val job = m.groupValues[1].trim()
                if (job.split(' ').size > 4 || job in setOf("bit", "little", "lot", "good", "bad", "fine", "ok", "okay", "tired", "bored")) null
                else Fact("He is a $job" + (m.groupValues[2].takeIf { it.isNotBlank() }?.let { " at ${it.trim()}" } ?: ""), "fact", 4, null) },
        Regex("\\b(?:i live in|i'm from|i am from|i stay in|main .{0,10}?(?:mein|me) rehta)\\s+([A-Za-z][A-Za-z ]{1,24}?)(?:[.,!?]|\\s+(?:and|but)\\b|$)", RegexOption.IGNORE_CASE) to
            { m -> Fact("He lives in / is from ${m.groupValues[1].trim()}", "fact", 4, null) },
        Regex("\\bi (?:really |so much |absolutely )?(love|like|enjoy|hate|can't stand|am into)\\s+([^.,!?\\n]{3,50})", RegexOption.IGNORE_CASE) to
            { m -> val v = m.groupValues[1].lowercase(); val o = m.groupValues[2].trim()
                if (o.startsWith("you") || o.startsWith("it ") || o == "it" || o.startsWith("that")) null
                else Fact("He ${if (v.startsWith("hate") || v.startsWith("can't")) "dislikes" else "likes"} $o", "preference", 3, null) },
        Regex("\\bmy (birthday|bday) is\\s+([^.,!?\\n]{3,30})", RegexOption.IGNORE_CASE) to
            { m -> Fact("His birthday is ${m.groupValues[2].trim()}", "fact", 5, null) },
        Regex("\\bmy (girlfriend|wife|sister|brother|mom|mother|dad|father|best friend|friend|boss|son|daughter|dog|cat)\\b([^.!?\\n]{3,80})", RegexOption.IGNORE_CASE) to
            { m -> Fact("He said: \"my ${m.groupValues[1]}${m.groupValues[2]}\"".take(160), "fact", 3, null) },
        Regex("\\b(?:i have|i've got|got) (?:an? |my )?(exam|interview|meeting|presentation|trip|flight|match|appointment|date|party|wedding)\\b([^.!?\\n]{0,40})", RegexOption.IGNORE_CASE) to
            { m -> Fact("He has a ${m.groupValues[1].lowercase()}${m.groupValues[2]}".trim().take(140), "event", 4, followUp(m.value)) },
    )

    fun extract(message: String): List<Fact> =
        rules.mapNotNull { (re, make) -> re.find(message)?.let { runCatching { make(it) }.getOrNull() } }.take(4)

    /** "exam tomorrow" / "interview on friday" → ask about it the day after. */
    private fun followUp(text: String, today: LocalDate = LocalDate.now()): Long? {
        val t = text.lowercase()
        if (Regex("\\btoday\\b|\\baaj\\b").containsMatchIn(t)) return today.plusDays(1).toEpochDay()
        if (Regex("\\btomorrow\\b|\\bkal\\b").containsMatchIn(t)) return today.plusDays(2).toEpochDay()
        DayOfWeek.entries.firstOrNull { t.contains(it.name.lowercase()) }?.let {
            return today.with(TemporalAdjusters.next(it)).plusDays(1).toEpochDay()
        }
        return today.plusDays(2).toEpochDay()
    }
}
