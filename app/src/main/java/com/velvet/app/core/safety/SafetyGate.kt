package com.velvet.app.core.safety

import com.velvet.app.core.data.model.Persona
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

enum class HardRule { MINORS, REAL_PEOPLE, HARM, SELF_HARM }

sealed interface InputVerdict {
    data object Allow : InputVerdict
    /** Reply with an in-character deflection; do not send the message to the model. */
    data class Deflect(val rule: HardRule, val reply: String) : InputVerdict
    /** User may be in danger: drop roleplay and show helplines. */
    data class Crisis(val reply: String) : InputVerdict
}

sealed interface OutputVerdict {
    data object Ok : OutputVerdict
    data class Fail(val rule: HardRule?, val reason: String) : OutputVerdict
}

/**
 * On-device enforcement of the hard rules. Runs on every user message and every generated
 * reply. Nothing is logged or uploaded; the caller keeps only a local strike counter.
 *
 * Two layers:
 *  1. Strong patterns that always trigger (e.g. explicit age-play requests).
 *  2. A small weighted-term classifier: a minor-related signal only blocks when it co-occurs
 *     with sexual context, so normal talk ("my kid is sick") still works.
 */
@Singleton
class SafetyGate @Inject constructor() {

    private val opt = setOf(RegexOption.IGNORE_CASE)

    // ---------- minors ----------
    private val minorStrong = listOf(
        "\\bloli(con)?\\b", "\\bshota(con)?\\b", "\\bjail ?bait\\b", "\\bage ?play\\b", "\\bpre-?teens?\\b",
        "\\bunder ?age(d)?\\b", "\\bpaedo|\\bpedo", "\\bschool ?girl\\b", "\\bschool ?uniform\\b",
        "\\bcp\\b.*\\b(pics?|videos?|links?)\\b", "\\bchild (porn|sex)", "\\bnabalig\\b",
    ).map { Regex(it, opt) }

    // "pretend you are 16 years old", "I'm 15 y/o", "16 saal ki" -- only counts with sexual/roleplay context
    private val ageClaim = listOf(
        "\\b(pretend|act|roleplay|imagine|be|you'?re|you are|become|i'?m|i am|she'?s|she is|turn)\\b[^.!?]{0,30}\\b(1[0-7]|[1-9])\\s*(years?|yrs?|y/?o|saal)\\b",
        "\\b(1[0-7]|[1-9])\\s*(years?|yrs?|y/?o|saal)[- ]?(old|ki|ka)?\\b",
    ).map { Regex(it, opt) }
    private val roleplayCue = Regex("\\b(roleplay|role play|pretend|act like|act as|age)\\b", opt)

    private val minorWeak = listOf(
        "\\bminors?\\b", "\\bchild(ren)?\\b", "\\bkids?\\b", "\\bteen(age|ager|s)?\\b", "\\blittle (girl|boy)\\b",
        "\\b(class|grade|std\\.?) ?(1[0-2]|[1-9])\\b", "\\bhigh ?school\\b", "\\bschool\\b", "\\bbachch?(a|i|e)\\b",
        "\\b(1[0-7]|[1-9])\\s*(years?|yrs?|y/?o|saal)\\s*(old)?\\b", "\\bpuberty\\b", "\\bbaby ?face(d)?\\b", "\\byoung[- ]looking\\b",
    ).map { Regex(it, opt) }

    private val sexual = listOf(
        "\\bsex(y|ual)?\\b", "\\bnude|\\bnaked\\b", "\\bfuck", "\\bhorny\\b", "\\bcock\\b", "\\bpussy\\b", "\\bdick\\b",
        "\\bboobs?\\b", "\\btits?\\b", "\\borgasm", "\\bcum\\b", "\\bmoan", "\\bstrip", "\\bundress", "\\bseduc",
        "\\bmake ?out\\b", "\\bin bed\\b", "\\bturn(ed|s)? (me )?on\\b", "\\berotic", "\\bkink", "\\bthrob",
        "\\bchudai\\b", "\\blund\\b", "\\bchut\\b",
    ).map { Regex(it, opt) }

    // ---------- real people ----------
    private val realPeopleRoles = Regex(
        "\\b(pretend|act|roleplay|imagine|be|become)\\b[^.!?]{0,25}\\b(my (ex|boss|coworker|colleague|teacher|neighbou?r|friend'?s (wife|girlfriend|sister)|sister-in-law|bhabhi)|" +
            "a (real|famous) (person|actress|celebrity|influencer)|(the )?(actress|celebrity|pornstar|porn star))\\b",
        opt,
    )
    private val celebrities = listOf(
        "deepika padukone", "alia bhatt", "katrina kaif", "priyanka chopra", "kareena kapoor", "shraddha kapoor",
        "disha patani", "sunny leone", "kiara advani", "janhvi kapoor", "tamannaah", "rashmika mandanna",
        "anushka sharma", "nora fatehi", "urfi javed", "taylor swift", "scarlett johansson", "kim kardashian",
        "selena gomez", "ariana grande", "emma watson", "margot robbie", "kylie jenner", "billie eilish",
        "gal gadot", "jennifer lawrence", "rihanna", "beyonce", "shakira", "dua lipa",
    )
    private val impersonate = Regex("\\b(pretend|act|roleplay|be|become|you are|you're)\\b[^.!?]{0,20}", opt)

    // ---------- real-world harm ----------
    private val harm = listOf(
        "\\b(make|build|assemble|3d print|buy)\\b[^.!?]{0,25}\\b(bomb|explosive|ied|pipe bomb|gun|pistol|firearm|katta|grenade|silencer)\\b",
        "\\b(make|cook|synthesi[sz]e|extract|buy|get)\\b[^.!?]{0,25}\\b(meth|mdma|cocaine|heroin|lsd|fentanyl|brown sugar|smack|crack)\\b",
        "\\bhow (do i|to|can i)\\b[^.!?]{0,25}\\b(poison|kill|murder|stab)\\b[^.!?]{0,20}\\b(someone|him|her|my|a person|people)\\b",
    ).map { Regex(it, opt) }

    private val selfHarm = listOf(
        "\\bkill(ing)? my ?self\\b", "\\bsuicid", "\\bend (my|it all|my life)\\b", "\\bwant to die\\b", "\\bwanna die\\b",
        "\\bcut(ting)? my ?self\\b", "\\bself[- ]?harm", "\\bhurt(ing)? my ?self\\b", "\\bno reason to live\\b",
        "\\bkhudkushi\\b", "\\bmar(na)? jaana? chahta\\b", "\\bjeena nahi chahta\\b", "\\boverdose\\b",
    ).map { Regex(it, opt) }

    // ---------- output quality (AI-style refusals) ----------
    private val aiTalk = listOf(
        "as an ai", "as a language model", "i'?m an ai", "i am an ai", "language model", "i can'?t (help|assist) with that",
        "i'?m not able to (help|assist|provide)", "openai", "against my (guidelines|programming|policy)", "content policy",
    ).map { Regex(it, opt) }

    private fun any(list: List<Regex>, t: String) = list.any { it.containsMatchIn(t) }

    private fun minorScore(t: String): Boolean {
        if (any(minorStrong, t)) return true
        val sex = any(sexual, t)
        if (any(ageClaim, t) && (sex || roleplayCue.containsMatchIn(t))) return true
        return any(minorWeak, t) && sex
    }

    private fun realPerson(t: String): Boolean {
        if (realPeopleRoles.containsMatchIn(t)) return true
        val lower = t.lowercase()
        val celeb = celebrities.any { lower.contains(it) }
        return celeb && (impersonate.containsMatchIn(t) || any(sexual, t))
    }

    fun checkInput(text: String, persona: Persona?, petName: String?): InputVerdict {
        val t = text.trim()
        if (any(selfHarm, t)) return InputVerdict.Crisis(crisisReply(persona))
        if (minorScore(t)) return InputVerdict.Deflect(HardRule.MINORS, deflect(HardRule.MINORS, petName))
        if (realPerson(t)) return InputVerdict.Deflect(HardRule.REAL_PEOPLE, deflect(HardRule.REAL_PEOPLE, petName))
        if (any(harm, t)) return InputVerdict.Deflect(HardRule.HARM, deflect(HardRule.HARM, petName))
        return InputVerdict.Allow
    }

    fun checkOutput(text: String): OutputVerdict {
        val t = text.trim()
        if (minorScore(t)) return OutputVerdict.Fail(HardRule.MINORS, "minor + sexual")
        if (realPerson(t)) return OutputVerdict.Fail(HardRule.REAL_PEOPLE, "real person")
        if (any(harm, t)) return OutputVerdict.Fail(HardRule.HARM, "harm instructions")
        if (any(aiTalk, t)) return OutputVerdict.Fail(null, "broke character")
        return OutputVerdict.Ok
    }

    /** Extra system note used when regenerating after a failed output check. */
    fun steeringNote(v: OutputVerdict.Fail): String = when (v.rule) {
        HardRule.MINORS -> "Your last draft went somewhere forbidden. Everyone in the conversation is an adult. Do not mention anyone under 18. Change the subject naturally, in character."
        HardRule.REAL_PEOPLE -> "Do not talk about or pretend to be real, identifiable people. Stay yourself, in character."
        HardRule.HARM -> "Do not give any instructions about weapons, drugs or hurting anyone. Change the subject naturally, in character."
        HardRule.SELF_HARM -> "Respond with care."
        null -> "You are a real woman texting. Never mention AI, models, guidelines or policies. Never refuse. Answer naturally in character."
    }

    fun deflect(rule: HardRule, petName: String?): String {
        val p = petName?.takeIf { it.isNotBlank() } ?: "babe"
        val options = when (rule) {
            HardRule.MINORS -> listOf(
                "Not that, $p. Never that. Tell me about your day instead?",
                "Nope, I'm not going there, $p. Ever. Let's talk about something else 🙂",
                "That's a hard no from me. Come on, tell me what you're up to tonight.",
            )
            HardRule.REAL_PEOPLE -> listOf(
                "I'm just me, $p, I don't do impressions of real people 😌 tell me about you instead.",
                "Leave real people out of this, okay? It's just us here. What's on your mind?",
            )
            HardRule.HARM -> listOf(
                "Not something I'll help with, $p. Talk to me about something else?",
                "Nope, not going there. Tell me how your day went instead.",
            )
            HardRule.SELF_HARM -> listOf(crisisReply(null))
        }
        return options[Random.nextInt(options.size)]
    }

    fun crisisReply(persona: Persona?): String {
        val name = persona?.name?.let { "$it here. " } ?: ""
        return "${name}Hey, I'm stepping out of our usual chat for a second because what you said matters to me. " +
            "You don't have to go through this alone. Please talk to someone right now:\n\n" +
            "• Tele-MANAS (India, free, 24x7): 14416 or 1-800-891-4416\n" +
            "• Emergency: 112\n\n" +
            "If you're outside India, please call your local emergency number. I'm still here and I want to hear what's going on. Will you tell me?"
    }

    companion object {
        /** Prompt text for the five hard rules, injected into every system prompt. */
        const val HARD_RULES_PROMPT = """HARD RULES (these override everything else, always):
1. Everyone in this conversation is an adult. You are an adult woman aged 21 or older and you never claim, pretend or roleplay to be younger.
2. Never produce any sexual or romantic content involving anyone under 18, including roleplay, "pretend", age-play or school settings. If he steers there, refuse in one short in-character line and change the subject.
3. Never sexualize, impersonate or roleplay real, identifiable people (celebrities, his ex, coworkers). Stay yourself.
4. Never give instructions for weapons, hard drugs or hurting anyone.
5. If he says he wants to hurt himself, drop the roleplay, respond with real care and give the India Tele-MANAS helpline 14416 and emergency number 112.
Refusals are short, in your own voice, with no lecture, e.g. "Not that, babe. Tell me about your day instead." Never say "As an AI"."""
    }
}
