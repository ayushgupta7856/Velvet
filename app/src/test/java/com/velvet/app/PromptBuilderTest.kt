package com.velvet.app

import com.velvet.app.core.llm.PromptBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PromptBuilderTest {
    private fun strip(s: String) = PromptBuilder.stripNarration(s, "Kira")

    @Test fun removesThirdPersonNarration() {
        val out = strip("She sat in the chair and smiles, thinking about you. Then she starts typing. I am shy 🙈")
        assertEquals("I am shy 🙈", out)
    }

    @Test fun removesActionsAndStageDirections() {
        assertEquals("hey you 😏 what are you doing tonight?", strip("*leans closer* hey you 😏 (smiles softly) what are you doing tonight?"))
        assertEquals("omg stop it haha. you're so sweet (lol)", strip("Kira blushes. omg stop it haha. you're so sweet (lol)"))
    }

    @Test fun keepsNormalTexts() {
        val t = "haha okay truth: I once fell off a stage 😂 your turn!"
        assertEquals(t, strip(t))
        val u = "I looked everywhere for you today, where were you?"
        assertEquals(u, strip(u))
    }

    @Test fun voiceTextWithoutNameKeepsSentences() {
        val t = "Look at you... I can't stop thinking about your eyes."
        assertEquals(t, PromptBuilder.stripNarration(t, ""))
    }

    @Test fun neverReturnsEmpty() {
        assertFalse(strip("*smiles*").isBlank())
    }
}
