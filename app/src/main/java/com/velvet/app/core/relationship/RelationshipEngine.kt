package com.velvet.app.core.relationship

import com.velvet.app.core.data.db.ConversationStateEntity
import com.velvet.app.core.data.model.Category
import com.velvet.app.core.data.model.Persona
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

enum class Availability(val label: String) { ONLINE("Online"), AT_WORK("At work"), SLEEPING("Sleeping"), BUSY("Busy") }

/** Affection, mood and daily schedule. Pure logic, no I/O. */
@Singleton
class RelationshipEngine @Inject constructor() {

    private val positive = Regex("\\b(love|miss(ed)? you|thank|sweet|beautiful|cute|gorgeous|pretty|amazing|proud|hug|kiss|sorry|jaan|baby|darling|care)\\b", RegexOption.IGNORE_CASE)
    private val negative = Regex("\\b(hate|shut up|stupid|boring|annoying|ugly|leave me|go away|whatever|idiot)\\b", RegexOption.IGNORE_CASE)
    private val flirty = Regex("(😘|😏|😉|🔥|❤️|😍|\\bkiss|\\bhot\\b|\\bsexy\\b|\\bcuddle)", RegexOption.IGNORE_CASE)

    /** [lastActiveAt]: when he last texted her. While they're chatting she is simply online. */
    fun availability(p: Persona, now: LocalDateTime = LocalDateTime.now(), lastActiveAt: Long = 0L): Availability {
        if (lastActiveAt > 0 && System.currentTimeMillis() - lastActiveAt < 20 * 60_000L) return Availability.ONLINE
        val h = now.hour
        val s = p.schedule
        val sleep = s.sleep % 24
        val asleep = if (sleep > s.wake) h >= sleep || h < s.wake else h in sleep until s.wake
        return when {
            asleep -> Availability.SLEEPING
            h in s.workStart until s.workEnd -> if ((h + p.id.length) % 3 == 0) Availability.ONLINE else Availability.AT_WORK
            else -> Availability.ONLINE
        }
    }

    fun onUserMessage(state: ConversationStateEntity, text: String, now: Long = System.currentTimeMillis()): ConversationStateEntity {
        var delta = 1
        var mood = state.mood
        val pos = positive.findAll(text).count()
        val neg = negative.findAll(text).count()
        delta += pos * 2 - neg * 4
        mood = when {
            neg > 0 -> "annoyed"
            flirty.containsMatchIn(text) -> "playful"
            pos > 0 -> "happy"
            mood == "annoyed" || mood == "missing you" -> "happy"
            else -> mood
        }
        return state.copy(
            affection = (state.affection + delta).coerceIn(0, 100),
            mood = mood,
            lastInteraction = now,
            lastUserMessageAt = now,
            messagesSinceExtraction = state.messagesSinceExtraction + 1,
        )
    }

    /** Called when the chat opens: long silences change the mood. */
    fun onOpen(p: Persona, state: ConversationStateEntity, now: Long = System.currentTimeMillis()): ConversationStateEntity {
        if (state.lastUserMessageAt == 0L) return state
        val hours = (now - state.lastUserMessageAt) / 3_600_000
        val mood = when {
            hours >= 48 && p.categoryEnum in setOf(Category.GIRLFRIEND, Category.ADULT) -> "hurt and missing you"
            hours >= 24 -> "missing you"
            else -> state.mood
        }
        val affection = if (hours >= 72) (state.affection - 3).coerceAtLeast(0) else state.affection
        return state.copy(mood = mood, affection = affection)
    }

    fun affectionLabel(a: Int) = when {
        a >= 85 -> "deeply attached"
        a >= 65 -> "very close"
        a >= 45 -> "close"
        a >= 25 -> "getting to know each other"
        else -> "a bit distant"
    }

    fun promptBlock(p: Persona, state: ConversationStateEntity, now: LocalDateTime = LocalDateTime.now()): String {
        val time = now.format(DateTimeFormatter.ofPattern("EEEE h:mm a"))
        val avail = when (availability(p, now, state.lastUserMessageAt)) {
            Availability.SLEEPING -> "It's late and you're in bed, a little sleepy, but you still text him back."
            Availability.AT_WORK -> "You're at work right now (${p.occupation}), texting him on a break."
            Availability.BUSY -> "You're a bit busy."
            Availability.ONLINE -> "You're free right now."
        }
        val since = if (state.lastUserMessageAt > 0) {
            val h = (System.currentTimeMillis() - state.lastUserMessageAt) / 3_600_000
            when {
                h >= 48 -> "He hasn't texted you for ${h / 24} days. React to that like a real person would (e.g. \"Oh so you remember me now?\") before softening."
                h >= 20 -> "You haven't talked since yesterday."
                else -> ""
            }
        } else "This is your first conversation with him."
        return "It is $time. $avail Your relationship: ${affectionLabel(state.affection)} (affection ${state.affection}/100). Your current mood: ${state.mood}. $since".trim()
    }
}
