package top.supergeoff.dictee

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TreatmentFormTest {
    private val prompts = mutableListOf<String?>()
    private val glossaries = mutableListOf<String>()

    private fun TestScopeForm(scope: kotlinx.coroutines.CoroutineScope) =
        TreatmentForm(scope, savePrompt = { prompts += it }, saveGlossary = { glossaries += it })

    @Test fun startsFromTheStoredPromptOrTheDefault() = runTest {
        val form = TestScopeForm(backgroundScope)
        form.initialize(LocalState(synthesisPrompt = "Mon prompt {{type}}", glossary = "Alice\nBob"))
        assertEquals("Mon prompt {{type}}", form.state.value.prompt)
        assertEquals("Alice\nBob", form.state.value.glossary)
        val other = TestScopeForm(backgroundScope)
        other.initialize(LocalState())
        assertEquals(DEFAULT_SYNTHESIS_PROMPT, other.state.value.prompt)
    }

    @Test fun emptyPromptCannotBeSaved() = runTest {
        val form = TestScopeForm(backgroundScope)
        form.initialize(LocalState())
        form.setPrompt("   ")
        assertFalse(form.submitPrompt())
        runCurrent()
        assertTrue(prompts.isEmpty())
        assertEquals("Le prompt ne peut pas être vide.", form.state.value.message)
    }

    @Test fun aPromptEqualToTheDefaultIsStoredAsNullSoItFollowsTheDefault() = runTest {
        val form = TestScopeForm(backgroundScope)
        form.initialize(LocalState(synthesisPrompt = "ancien"))
        form.setPrompt(DEFAULT_SYNTHESIS_PROMPT)
        assertTrue(form.submitPrompt())
        runCurrent()
        assertEquals(listOf<String?>(null), prompts)
        form.setPrompt("autre {{date}}")
        assertTrue(form.submitPrompt())
        runCurrent()
        assertEquals(listOf<String?>(null, "autre {{date}}"), prompts)
    }

    @Test fun glossaryEntriesBecomeLinesAndPendingInputIsSavedWithThem() = runTest {
        val form = TestScopeForm(backgroundScope)
        form.initialize(LocalState(glossary = "Alice"))
        form.setGlossaryInput("Bob\nClaire")
        assertTrue(form.addGlossaryEntry())
        assertEquals("Alice\nBob\nClaire", form.state.value.glossary)
        assertEquals("", form.state.value.glossaryInput)
        form.setGlossaryInput("Dana")
        assertTrue(form.submitGlossary())
        runCurrent()
        assertEquals(listOf("Alice\nBob\nClaire\nDana"), glossaries)
        assertEquals("Alice\nBob\nClaire\nDana", form.state.value.glossary)
    }

    @Test fun removingAnEntryKeepsTheOthers() = runTest {
        val form = TestScopeForm(backgroundScope)
        form.initialize(LocalState(glossary = "A\nB\nC"))
        form.removeGlossaryEntry(1)
        assertEquals("A\nC", form.state.value.glossary)
    }

    @Test fun glossaryOverTheLimitIsRefusedWithoutSaving() = runTest {
        val form = TestScopeForm(backgroundScope)
        form.initialize(LocalState(glossary = List(500) { "mot$it" }.joinToString("\n")))
        form.setGlossaryInput("un de trop")
        assertFalse(form.addGlossaryEntry())
        assertEquals("Le glossaire ne peut pas dépasser 500 lignes.", form.state.value.message)
        assertFalse(form.submitGlossary())
        runCurrent()
        assertTrue(glossaries.isEmpty())
    }

    @Test fun onlyOneSaveRunsAtATime() = runTest {
        val form = TestScopeForm(backgroundScope)
        form.initialize(LocalState())
        form.setPrompt("a {{type}}")
        assertTrue(form.submitPrompt())
        assertFalse(form.submitGlossary())
        runCurrent()
        assertEquals("Prompt enregistré pour les prochaines synthèses.", form.state.value.message)
    }

    @Test fun aFailedSaveReportsAndLeavesTheDraft() = runTest {
        val form = TreatmentForm(backgroundScope, savePrompt = { error("disque plein") }, saveGlossary = { })
        form.initialize(LocalState())
        form.setPrompt("a {{type}}")
        assertTrue(form.submitPrompt())
        runCurrent()
        assertEquals("a {{type}}", form.state.value.prompt)
        assertEquals("Impossible d’enregistrer le prompt. Réessaie.", form.state.value.message)
        assertFalse(form.state.value.saving)
    }
}
