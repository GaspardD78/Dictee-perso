package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantPipelineTest {
    private val name = "20261111120000"
    private fun recording(vararg kinds: FileKind) = Recording(
        name, RecordType.NOTE, 100, false,
        kinds.associateWith { PhoneFile("Note-$name.${it.ext}", 100) }, DisplayState.Recovered,
    )
    private val mp3 = recording(FileKind.MP3)
    private fun input(
        r: Recording = mp3, local: LocalState = LocalState(driveEnabled = true), busy: Busy = Busy(), drive: DriveListing? = null,
    ) = PipelineInput(r, local, busy, drive, true)
    private fun waiting(a: Assistant = Assistant.CLAUDE) = LocalState(driveEnabled = true).withAssistantRequest(AssistantRequest(name, a, 1L))
    private fun calc(i: PipelineInput) = RecordingPipeline.calculate(i)

    @Test fun twoLaunchButtonsAppearWhenTheVttOrTheMdIsMissing() {
        val actions = calc(input()).assistantActions
        assertEquals(listOf(PipelineAction.TREAT_DEFAULT, PipelineAction.TREAT_OTHER), actions.map { it.action })
        assertEquals(listOf("Traiter avec Claude", "Utiliser Gemini"), actions.map { it.label })
        assertTrue(actions.all { it.enabled })
        assertEquals(listOf(false, true), actions.map { it.secondary })
        assertEquals(listOf(PipelineAction.TREAT_DEFAULT, PipelineAction.TREAT_OTHER),
            calc(input(recording(FileKind.MP3, FileKind.VTT))).assistantActions.map { it.action })
        assertEquals(listOf(PipelineAction.TREAT_DEFAULT, PipelineAction.TREAT_OTHER),
            calc(input(recording(FileKind.MP3, FileKind.MD))).assistantActions.map { it.action })
    }

    @Test fun noLaunchButtonsWhenVttAndMdAreBothThere() {
        assertTrue(calc(input(recording(FileKind.MP3, FileKind.VTT, FileKind.MD))).assistantActions.isEmpty())
    }

    @Test fun theDefaultAssistantLeadsAndTheOtherIsSecondary() {
        val actions = calc(input(local = LocalState(driveEnabled = true, defaultAssistant = Assistant.GEMINI))).assistantActions
        assertEquals(listOf("Traiter avec Gemini", "Utiliser Claude"), actions.map { it.label })
    }

    @Test fun noLaunchButtonsWithoutAnyMp3() {
        assertTrue(calc(input(recording())).assistantActions.isEmpty())
    }

    @Test fun aRunningJourneyShowsItsStepInsteadOfButtons() {
        val p = calc(input(busy = Busy(treating = mapOf(name to FlowStep.UPLOAD_MP3))))
        assertTrue(p.assistantActions.isEmpty())
        assertEquals(FlowStep.UPLOAD_MP3.label, p.treatingLabel)
        assertEquals(FlowStep.UPLOAD_MP3.label, p.badge)
    }

    @Test fun anMp3OnlyOnDriveStillOffersTheButtons() {
        val listing = DriveListing(mapOf("Note-$name.mp3" to 100L), listOf(DriveFile("f", "Note-$name.mp3", 100)))
        assertEquals(2, calc(input(recording(), drive = listing)).assistantActions.size)
    }


    @Test fun aWaitReplacesLaunchButtonsWithCheckAndCancel() {
        val actions = calc(input(local = waiting())).assistantActions
        assertEquals(listOf(PipelineAction.CHECK_NOW, PipelineAction.CANCEL_ASSISTANT_WAIT), actions.map { it.action })
        assertEquals(listOf("Vérifier maintenant", "Annuler l'attente"), actions.map { it.label })
        assertTrue(actions.all { it.enabled })
    }

    @Test fun aWaitShowsTheAssistantOnTheMissingDocumentsAndInTheBadge() {
        val p = calc(input(local = waiting(Assistant.GEMINI)))
        val vtt = p.steps.single { it.stage == PipelineStage.VTT }
        val md = p.steps.single { it.stage == PipelineStage.MD }
        assertEquals(PipelineStatus.WAITING, vtt.status)
        assertEquals("En attente de Gemini", vtt.label)
        assertEquals("En attente de Gemini", md.label)
        assertEquals("En attente de Gemini", p.badge)
        assertEquals("Le traitement se fait dans Chrome.", vtt.reason)
    }

    @Test fun aWaitOnlyMarksTheDocumentThatIsStillMissing() {
        val p = calc(input(recording(FileKind.MP3, FileKind.VTT), waiting()))
        assertEquals(PipelineStatus.DONE, p.steps.single { it.stage == PipelineStage.VTT }.status)
        assertEquals("En attente de Claude", p.steps.single { it.stage == PipelineStage.MD }.label)
        assertEquals("En attente de Claude", p.badge)
    }




    @Test fun anInvalidVttIsExplainedOnTheVttStepAndMdOnTheMdStep() {
        val issue = AssistantIssue(name, "v", "m", "En-tête WEBVTT absent.", FileKind.VTT)
        val vtt = calc(input(local = LocalState(driveEnabled = true, assistantIssues = listOf(issue)))).steps.single { it.stage == PipelineStage.VTT }
        assertEquals("VTT invalide", vtt.label)
        assertEquals("Le VTT de l'assistant est invalide : En-tête WEBVTT absent. Il n'a pas été copié sur le téléphone.", vtt.reason)
        val mdIssue = AssistantIssue(name, "m", "m", "Fichier trop volumineux.", FileKind.MD)
        val md = calc(input(local = LocalState(driveEnabled = true, assistantIssues = listOf(mdIssue)))).steps.single { it.stage == PipelineStage.MD }
        assertEquals("MD non copié", md.label)
        assertEquals("Le MD de l'assistant n'a pas été copié : Fichier trop volumineux.", md.reason)
        val vttStep = calc(input(local = LocalState(driveEnabled = true, assistantIssues = listOf(mdIssue)))).steps.single { it.stage == PipelineStage.VTT }
        assertEquals("À faire", vttStep.label)
    }

    @Test fun anIssueDisappearsFromTheCardOnceTheDocumentIsOnThePhone() {
        val issue = AssistantIssue(name, "v", "m", "x", FileKind.VTT)
        val vtt = calc(input(recording(FileKind.MP3, FileKind.VTT), LocalState(driveEnabled = true, assistantIssues = listOf(issue))))
            .steps.single { it.stage == PipelineStage.VTT }
        assertEquals("Fait", vtt.label)
    }
}
