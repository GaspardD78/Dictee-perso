package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantTemplatesTest {
    private val recording = Recording(
        name = "20260101120000",
        type = RecordType.NOTE,
        size = 480_000,
        onBox = false,
        phoneFiles = mapOf(FileKind.MP3 to PhoneFile("Note-20260101120000.mp3", 480_000)),
        state = DisplayState.Recovered,
    )
    private val synthesis = "Synthèse du {{type}} du {{date}}, durée {{duree}}, avec {{intervenants}}."

    private fun render(template: String, id: String = "fileA", folder: String = "Dossier test", prompt: String = synthesis) =
        AssistantMessage.render(template, recording, id, folder, prompt)

    @Test fun claudeDefaultTemplateUsesDriveConnectorAndLocalTranscription() {
        val t = DEFAULT_CLAUDE_TEMPLATE
        for (text in listOf("{{fichier}}", "{{nom}}.vtt", "{{nom}}.md", "{{dossier}}", "{{lien_drive}}", "{{synthese}}",
            "connecteur Google Drive", "faster-whisper", "speechbrain", "WebVTT strict", "sans conversion en", "Ne modifie et ne supprime jamais le MP3")) {
            assertTrue("Le modèle Claude doit contenir $text", t.contains(text))
        }
    }

    @Test fun geminiDefaultTemplateListensToTheLinkInsteadOfLocalSteps() {
        val t = DEFAULT_GEMINI_TEMPLATE
        assertTrue(t.contains("Écoute le fichier audio {{lien_drive}} et transcris-le fidèlement en distinguant les locuteurs"))
        for (text in listOf("faster-whisper", "speechbrain", "connecteur Google Drive")) assertFalse("Gemini ne contient pas $text", t.contains(text))
        for (text in listOf("{{nom}}.vtt", "{{nom}}.md", "{{synthese}}", "{{dossier}}")) assertTrue(t.contains(text))
    }

    @Test fun defaultTemplatesNoLongerRepeatTypeDateDurationLine() {
        for (t in listOf(DEFAULT_CLAUDE_TEMPLATE, DEFAULT_GEMINI_TEMPLATE)) {
            assertFalse(t.contains("Type : {{type}}"))
            assertFalse(t.contains("{{duree}}"))
        }
    }

    @Test fun defaultTemplatesOnlyUseKnownVariables() {
        assertTrue(AssistantMessage.unknownVariables(DEFAULT_CLAUDE_TEMPLATE).isEmpty())
        assertTrue(AssistantMessage.unknownVariables(DEFAULT_GEMINI_TEMPLATE).isEmpty())
    }

    @Test fun rendersEveryVariable() {
        val out = render("{{fichier}}|{{nom}}|{{lien_drive}}|{{dossier}}|{{type}}|{{date}}|{{duree}}|{{synthese}}")
        assertEquals(
            "Note-20260101120000.mp3|Note-20260101120000|https://drive.google.com/file/d/fileA/view|Dossier test|Note|01/01/2026 12:00|2 min|" +
                "Synthèse du Note du 01/01/2026 12:00, durée 2 min, avec Non disponible.",
            out,
        )
    }

    @Test fun synthesisPromptVariablesAreReplacedInsideTheSynthesisVariable() {
        val out = render("{{synthese}}")
        assertFalse(out.contains("{{"))
        assertTrue(out.contains("Non disponible"))
    }

    @Test fun defaultSynthesisPromptIsFullyRenderedInsideTheMessage() {
        val out = render(DEFAULT_CLAUDE_TEMPLATE, prompt = DEFAULT_SYNTHESIS_PROMPT)
        assertFalse(out.contains("{{"))
        assertTrue(out.contains("Intervenants : Non disponible"))
    }

    @Test fun substitutionIsSinglePassSoValuesAreNeverReinterpreted() {
        val out = render("{{dossier}} / {{nom}}", folder = "{{nom}} {{lien_drive}}")
        assertEquals("{{nom}} {{lien_drive}} / Note-20260101120000", out)
    }

    @Test fun unknownVariablesAreKeptAndReported() {
        assertEquals("a {{foo}} b Note-20260101120000", render("a {{foo}} b {{nom}}"))
        assertEquals(listOf("foo", "bar"), AssistantMessage.unknownVariables("{{foo}} {{nom}} {{bar}} {{foo}}"))
    }

    @Test fun driveLinkUsesTheFileIdAndAMissingIdIsRefused() {
        assertEquals("https://drive.google.com/file/d/abc_123-X/view", AssistantMessage.driveLink("abc_123-X"))
        assertThrows(IllegalArgumentException::class.java) { render("{{lien_drive}}", id = "") }
        assertThrows(IllegalArgumentException::class.java) { render("{{lien_drive}}", id = "  ") }
    }

    @Test fun durationIsUnavailableWhenTheSizeIsUnknown() {
        val out = AssistantMessage.render("{{duree}}", recording.copy(size = 0), "fileA", "D", synthesis)
        assertEquals("Non disponible", out)
    }

    @Test fun callRecordingsUseTheCallPrefix() {
        val call = recording.copy(type = RecordType.CALL)
        assertEquals("Call-20260101120000.mp3 Call-20260101120000 Call",
            AssistantMessage.render("{{fichier}} {{nom}} {{type}}", call, "fileA", "D", synthesis))
    }

    @Test fun emptyTemplateIsRefusedAndUnknownVariablesDoNotBlock() {
        assertEquals("Le modèle ne peut pas être vide.", AssistantMessage.validate(" \n "))
        assertNull(AssistantMessage.validate("{{foo}}"))
        assertNull(AssistantMessage.validate(DEFAULT_CLAUDE_TEMPLATE))
    }

    @Test fun settingsFallBackToDefaultsWhenNothingIsStored() {
        val s = AssistantTemplates()
        assertEquals(DEFAULT_CLAUDE_TEMPLATE, s.templateFor(Assistant.CLAUDE))
        assertEquals(DEFAULT_GEMINI_TEMPLATE, s.templateFor(Assistant.GEMINI))
        assertFalse(s.isCustom(Assistant.CLAUDE, MessageKind.COMPLETE))
    }

    @Test fun aCustomTemplateIsStoredAndTheOtherAssistantIsUntouched() {
        val s = AssistantTemplates().with(Assistant.CLAUDE, MessageKind.COMPLETE, "Mon modèle {{nom}}")
        assertEquals("Mon modèle {{nom}}", s.templateFor(Assistant.CLAUDE))
        assertTrue(s.isCustom(Assistant.CLAUDE, MessageKind.COMPLETE))
        assertEquals(DEFAULT_GEMINI_TEMPLATE, s.templateFor(Assistant.GEMINI))
        assertNotNull(s.claude)
        assertNull(s.gemini)
    }

    @Test fun savingTheDefaultTextStoresNullSoItFollowsFutureDefaults() {
        val s = AssistantTemplates().with(Assistant.GEMINI, MessageKind.COMPLETE, DEFAULT_GEMINI_TEMPLATE)
        assertNull(s.gemini)
        assertFalse(s.isCustom(Assistant.GEMINI, MessageKind.COMPLETE))
    }

    @Test fun resetRestoresTheDefaultForOneAssistantOnly() {
        val s = AssistantTemplates("A", "B").reset(Assistant.CLAUDE, MessageKind.COMPLETE)
        assertNull(s.claude)
        assertEquals("B", s.gemini)
    }

    @Test fun assistantLabelsAreDisplayedInFrench() {
        assertEquals("Claude", Assistant.CLAUDE.label)
        assertEquals("Gemini", Assistant.GEMINI.label)
    }

    @Test fun savedMessageWarnsAboutUnknownVariablesWithoutBlocking() {
        assertEquals("Modèle enregistré.", AssistantMessage.savedMessage(DEFAULT_CLAUDE_TEMPLATE))
        assertEquals("Modèle enregistré. Variables inconnues, laissées telles quelles : {{foo}}, {{bar}}",
            AssistantMessage.savedMessage("{{foo}} {{nom}} {{bar}}"))
    }

    private val parts = PartsFolder(
        DriveFolder("P1", "Note-20260101120000.parties"),
        listOf(DriveFile("F1", "Note-20260101120000_01.mp3", 3), DriveFile("F2", "Note-20260101120000_02.mp3", 2)),
    )

    @Test fun theAudioVariableIsJustTheMp3WhenItIsNotCut() {
        assertEquals("Télécharge le MP3.", render("Télécharge {{audio}}."))
    }

    @Test fun theAudioVariableListsThePartsToGlueBackInOrderWhenTheMp3IsCut() {
        val out = AssistantMessage.render("Télécharge {{audio}}.", recording, "fileA", "D", synthesis, parts = parts)
        assertTrue(out.contains("les 2 parties du MP3 (dossier « Note-20260101120000.parties » : https://drive.google.com/drive/folders/P1)"))
        assertTrue(out.contains("- Note-20260101120000_01.mp3 : https://drive.google.com/file/d/F1/view\n- Note-20260101120000_02.mp3 : https://drive.google.com/file/d/F2/view"))
        assertTrue(out.contains("Recolle-les dans cet ordre en un seul MP3"))
        assertFalse(out.contains("{{"))
    }

    @Test fun theDriveLinkPointsToThePartsFolderWhenTheMp3IsCut() {
        assertEquals("https://drive.google.com/drive/folders/P1",
            AssistantMessage.render("{{lien_drive}}", recording, "fileA", "D", synthesis, parts = parts))
        assertEquals("https://drive.google.com/file/d/fileA/view", render("{{lien_drive}}"))
    }

    @Test fun theClaudeDefaultTemplateAsksForTheAudioThroughTheAudioVariable() {
        assertTrue(DEFAULT_CLAUDE_TEMPLATE.contains("1. Télécharge {{audio}} avec le connecteur Google Drive."))
        assertFalse(AssistantMessage.render(DEFAULT_CLAUDE_TEMPLATE, recording, "fileA", "D", DEFAULT_SYNTHESIS_PROMPT, parts = parts).contains("{{"))
        assertTrue("audio" in AssistantMessage.variablesFor(MessageKind.COMPLETE))
        assertFalse("audio" in AssistantMessage.variablesFor(MessageKind.BATCH))
    }

    private val claudeTranscriptionTemplates = listOf(DEFAULT_CLAUDE_TEMPLATE, DEFAULT_CLAUDE_BATCH_TEMPLATE)

    @Test fun claudeTemplatesKeepTheVadFilterOn() {
        for (t in claudeTranscriptionTemplates) assertTrue(t.contains("vad_filter=True"))
    }

    @Test fun claudeTemplatesExplainHowToLowerTheVadCarefullyWithTheDefaultsOfTheVersionChecked() {
        for (t in claudeTranscriptionTemplates) {
            assertTrue(t.contains("Si des voix faibles semblent coupées"))
            // Seuls ces deux réglages bougent, par petits pas et avec une borne.
            assertTrue(t.contains("threshold"))
            assertTrue(t.contains("speech_pad_ms"))
            assertTrue(t.contains("jamais sous 0.30"))
            assertTrue(t.contains("jamais au-delà de 800"))
            // Valeurs par défaut relevées dans faster-whisper 1.2.1 (faster_whisper/vad.py, VadOptions).
            assertTrue(t.contains("VadOptions()"))
            assertTrue(t.contains("faster-whisper 1.2.1 : threshold 0.5, speech_pad_ms 400, min_silence_duration_ms 2000"))
        }
    }

    @Test fun noDefaultTemplateFiltersOrDenoisesTheAudio() {
        val all = claudeTranscriptionTemplates + listOf(DEFAULT_CLAUDE_SUMMARY_TEMPLATE, DEFAULT_GEMINI_TEMPLATE,
            DEFAULT_GEMINI_SUMMARY_TEMPLATE, DEFAULT_GEMINI_BATCH_TEMPLATE)
        for (t in all) for (word in listOf("highpass", "dynaudnorm", "afftdn", "arnndn", "RNNoise", "DeepFilterNet", "-af ")) {
            assertFalse("$word ne doit pas figurer dans un modèle par défaut", t.contains(word))
        }
        // ffmpeg n'apparaît que dans le repli de décodage des modèles de transcription de Claude, sans filtre.
        for (t in all - claudeTranscriptionTemplates.toSet()) assertFalse("ffmpeg hors du repli", t.contains("ffmpeg"))
    }

    @Test fun claudeTranscriptionTemplatesPinPyAvBelow19WithTheReason() {
        for (t in claudeTranscriptionTemplates) {
            assertTrue(t.contains("pip install \"faster-whisper==1.2.1\" \"av<19\""))
            assertTrue(t.contains("PyAV 19 a retiré le paramètre metadata_errors"))
            assertTrue(t.contains("faster-whisper 1.2.1"))
        }
    }

    @Test fun claudeTranscriptionTemplatesFallBackToPlainFfmpegDecoding() {
        for (t in claudeTranscriptionTemplates) {
            assertTrue(t.contains("Si decode_audio échoue malgré tout"))
            assertTrue(t.contains("-f f32le -ac 1 -ar 16000"))
            assertTrue(t.contains("numpy.frombuffer"))
            assertTrue(t.contains("sans aucun filtre"))
            // Le repli décode seulement : l'étape facultative de docs/pretraitement-audio.md reste hors des modèles.
            assertFalse(t.contains("highpass") || t.contains("dynaudnorm") || t.contains("-af "))
        }
    }

    @Test fun theClaudeStepsStayNumberedInOrder() {
        for (t in claudeTranscriptionTemplates) {
            val numbers = Regex("""(?m)^(\d+)\. """).findAll(t).map { it.groupValues[1].toInt() }.toList()
            assertEquals((1..numbers.size).toList(), numbers)
        }
    }
}
