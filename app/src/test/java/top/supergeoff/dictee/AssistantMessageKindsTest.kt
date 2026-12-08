package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantMessageKindsTest {
    private fun recording(name: String, type: RecordType = RecordType.NOTE) = Recording(
        name, type, 480_000, false, mapOf(FileKind.MP3 to PhoneFile(RecordName.fileName(type, name, FileKind.MP3), 480_000)), DisplayState.Recovered,
    )
    private val first = recording("20260101120000")
    private val second = recording("20260202120000", RecordType.CALL)
    private val prompt = "Synthèse du {{type}}."

    private val titleInstruction = "Commence le MD par une ligne `# <titre court de 3 à 8 mots>`"

    @Test fun everyDefaultAsksForAShortTitleOnTheFirstLineOfTheMd() {
        for (assistant in Assistant.entries) for (kind in MessageKind.entries) {
            assertTrue("$assistant $kind", AssistantMessage.defaultFor(assistant, kind).contains(titleInstruction))
        }
    }

    @Test fun everyDefaultOnlyUsesVariablesThatApplyToItsKind() {
        for (assistant in Assistant.entries) for (kind in MessageKind.entries) {
            val template = AssistantMessage.defaultFor(assistant, kind)
            assertTrue("$assistant $kind inconnues", AssistantMessage.unknownVariables(template).isEmpty())
            assertTrue("$assistant $kind inapplicables", AssistantMessage.inapplicableVariables(template, kind).isEmpty())
        }
    }

    @Test fun theGlossaryVariableListsOneEntryPerLine() {
        val out = AssistantMessage.render("Avant\n{{glossaire}}\nAprès", first, "fileA", "Dossier", prompt, glossary = "NeMo\nTerme (souvent entendu : a, b)")
        assertEquals("Avant\nNeMo\nTerme (souvent entendu : a, b)\nAprès", out)
    }

    @Test fun anEmptyGlossaryRemovesItsLineAndTheHeadingThatEndsWithAColon() {
        val template = "Début\nUtilise ce glossaire :\n{{glossaire}}\nFin"
        assertEquals("Début\nFin", AssistantMessage.render(template, first, "fileA", "Dossier", prompt, glossary = ""))
        assertEquals("Début\nFin", AssistantMessage.render(template, first, "fileA", "Dossier", prompt, glossary = "  \n "))
        assertEquals("Début\nFin", AssistantMessage.render("Début\n{{glossaire}}\nFin", first, "fileA", "Dossier", prompt, glossary = ""))
    }

    @Test fun aGlossaryVariableInsideALineIsReplacedByAnEmptyTextWhenTheGlossaryIsEmpty() {
        assertEquals("Mots : .", AssistantMessage.render("Mots : {{glossaire}}.", first, "fileA", "Dossier", prompt, glossary = ""))
    }

    @Test fun theGlossaryIsNeverReinterpretedAsVariables() {
        assertEquals("{{fichier}}", AssistantMessage.render("{{glossaire}}", first, "fileA", "Dossier", prompt, glossary = "{{fichier}}"))
    }

    @Test fun theSynthesisOnlyMessageNamesTheTranscriptionAndItsLink() {
        val out = AssistantMessage.renderSummaryOnly("{{vtt}}|{{lien_vtt}}|{{nom}}|{{dossier}}|{{synthese}}", first, "vttId", "Dossier", prompt, "")
        assertEquals("Note-20260101120000.vtt|https://drive.google.com/file/d/vttId/view|Note-20260101120000|Dossier|Synthèse du Note.", out)
    }

    @Test fun theSynthesisOnlyDefaultDoesNotAskToTranscribe() {
        for (assistant in Assistant.entries) {
            val template = AssistantMessage.defaultFor(assistant, MessageKind.SUMMARY_ONLY)
            assertTrue(template.contains("{{vtt}}") && template.contains("{{lien_vtt}}") && template.contains("{{synthese}}"))
            assertFalse(template.contains("faster-whisper"))
            assertFalse(template.contains("speechbrain"))
            assertFalse(template.contains("{{nom}}.vtt"))
        }
    }

    @Test fun theBatchMessageListsEveryFileWithItsLinkAndTheCount() {
        val out = AssistantMessage.renderBatch("{{nombre}} fichiers dans {{dossier}} :\n{{liste_fichiers}}", listOf(first to "idA", second to "idB"), "Dossier", prompt, "")
        assertEquals(
            "2 fichiers dans Dossier :\n- Note-20260101120000.mp3 : https://drive.google.com/file/d/idA/view\n" +
                "- Call-20260202120000.mp3 : https://drive.google.com/file/d/idB/view",
            out,
        )
    }

    @Test fun inTheBatchMessageThePerFileVariablesStayAsTheyAreAndAreReported() {
        val template = "{{fichier}} {{nom}} {{lien_drive}} {{type}} {{date}} {{duree}} {{vtt}} {{liste_fichiers}}"
        assertEquals(listOf("fichier", "nom", "lien_drive", "type", "date", "duree", "vtt"),
            AssistantMessage.inapplicableVariables(template, MessageKind.BATCH))
        val out = AssistantMessage.renderBatch(template, listOf(first to "idA"), "D", prompt, "")
        assertTrue(out.startsWith("{{fichier}} {{nom}} {{lien_drive}} {{type}} {{date}} {{duree}} {{vtt}} - Note-20260101120000.mp3"))
    }

    @Test fun theBatchPromptHasNoPerFileValues() {
        val out = AssistantMessage.renderBatch("{{synthese}}", listOf(first to "idA"), "D", "{{type}}|{{date}}|{{duree}}|{{intervenants}}", "")
        assertEquals("selon le fichier|selon le fichier|selon le fichier|Non disponible", out)
    }

    @Test fun theLinkVariablesOfTheOtherKindsAreReportedForTheCompleteAndSynthesisOnlyMessages() {
        assertEquals(listOf("vtt", "lien_vtt", "liste_fichiers", "nombre"),
            AssistantMessage.inapplicableVariables("{{vtt}} {{lien_vtt}} {{liste_fichiers}} {{nombre}} {{fichier}}", MessageKind.COMPLETE))
        assertEquals(listOf("lien_drive", "liste_fichiers", "nombre"),
            AssistantMessage.inapplicableVariables("{{lien_drive}} {{liste_fichiers}} {{nombre}} {{vtt}}", MessageKind.SUMMARY_ONLY))
    }

    @Test fun templatesAreStoredPerAssistantAndPerKindAndTheDefaultIsStoredAsNull() {
        val custom = AssistantTemplates().with(Assistant.CLAUDE, MessageKind.BATCH, "Mon lot {{liste_fichiers}}")
        assertEquals("Mon lot {{liste_fichiers}}", custom.templateFor(Assistant.CLAUDE, MessageKind.BATCH))
        assertTrue(custom.isCustom(Assistant.CLAUDE, MessageKind.BATCH))
        assertFalse(custom.isCustom(Assistant.CLAUDE, MessageKind.COMPLETE))
        assertFalse(custom.isCustom(Assistant.GEMINI, MessageKind.BATCH))
        assertEquals(AssistantMessage.defaultFor(Assistant.GEMINI, MessageKind.BATCH), custom.templateFor(Assistant.GEMINI, MessageKind.BATCH))
        val back = custom.with(Assistant.CLAUDE, MessageKind.BATCH, AssistantMessage.defaultFor(Assistant.CLAUDE, MessageKind.BATCH))
        assertNull(back.claudeBatch)
        assertEquals(AssistantTemplates(), custom.reset(Assistant.CLAUDE, MessageKind.BATCH))
    }

    @Test fun savingATemplateWarnsAboutInapplicableVariables() {
        assertEquals("Modèle enregistré.", AssistantMessage.savedMessage("{{liste_fichiers}} {{nombre}}", MessageKind.BATCH))
        assertEquals("Modèle enregistré. Variables sans effet dans ce modèle, laissées telles quelles : {{vtt}}",
            AssistantMessage.savedMessage("{{vtt}} {{dossier}}", MessageKind.COMPLETE))
        assertEquals("Modèle enregistré. Variables inconnues, laissées telles quelles : {{x}}", AssistantMessage.savedMessage("{{x}}", MessageKind.COMPLETE))
    }
}
