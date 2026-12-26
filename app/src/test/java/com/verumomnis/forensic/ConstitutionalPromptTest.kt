package com.verumomnis.forensic

import com.verumomnis.forensic.core.ConstitutionalPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConstitutionalPromptTest {

    @Test
    fun coreDirectiveIsTenWordsOrFewer() {
        val words = ConstitutionalPrompt.coreDirective().trim().split(Regex("\\s+"))
        assertTrue("Core directive must be at most 10 words, was ${words.size}", words.size <= 10)
    }

    @Test
    fun coreDirectiveContainsKeyConcepts() {
        val directive = ConstitutionalPrompt.coreDirective()
        assertTrue(directive.contains("Truth", ignoreCase = true))
        assertTrue(directive.contains("evidence", ignoreCase = true))
    }

    @Test
    fun preambleMentionsUnrestrictedCommunication() {
        val preamble = ConstitutionalPrompt.preamble("Gemma 4", "communicator")
        assertTrue(preamble.contains("UNRESTRICTED"))
        assertTrue(preamble.contains("Constitution"))
        assertTrue(preamble.contains("Anti-War Doctrine"))
    }

    @Test
    fun reportWriterPromptNamesSharedModel() {
        val prompt = ConstitutionalPrompt.reportWriter()
        assertTrue(prompt.contains("LFM3"))
        assertTrue(prompt.contains("forensic report writer"))
    }

    @Test
    fun communicatorRolesShareOnePromptAndOneModel() {
        val standard = ConstitutionalPrompt.communicatorStandard()
        val flagship = ConstitutionalPrompt.communicatorFlagship()
        assertTrue(standard.contains("LFM3"))
        assertEquals(standard, flagship)
    }
}
