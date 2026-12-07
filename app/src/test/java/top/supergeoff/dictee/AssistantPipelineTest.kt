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
    ) = PipelineInput(r, local, busy, drive, true, true)
    private fun waiting(a: Assistant = Assistant.CLAUDE) = LocalState(driveEnabled = true).withAssistantRequest(AssistantRequest(name, a, 1L))
    private fun task(phase: TranscriptionPhase = TranscriptionPhase.TRACKING) =
        TranscriptionTask("id", name, "Note-$name.mp3", "Note-$name.vtt", "folder", "hash", "url", "ref", "fr", "model", phase)
    private fun calc(i: PipelineInput) = RecordingPipeline.calculate(i)

    @Test fun twoLaunchButtonsAppearWhenTheVttOrTheMdIsMissing() {
        val actions = calc(input()).assistantActions
        assertEquals(listOf(PipelineAction.LAUNCH_CLAUDE, PipelineAction.LAUNCH_GEMINI), actions.map { it.action })
        assertEquals(listOf("Traiter avec Claude", "Traiter avec Gemini"), actions.map { it.label })
        assertTrue(actions.all { it.enabled && it.secondary })
        assertEquals(listOf(PipelineAction.LAUNCH_CLAUDE, PipelineAction.LAUNCH_GEMINI),
            calc(input(recording(FileKind.MP3, FileKind.VTT))).assistantActions.map { it.action })
        assertEquals(listOf(PipelineAction.LAUNCH_CLAUDE, PipelineAction.LAUNCH_GEMINI),
            calc(input(recording(FileKind.MP3, FileKind.MD))).assistantActions.map { it.action })
    }

    @Test fun noLaunchButtonsWhenVttAndMdAreBothThere() {
        assertTrue(calc(input(recording(FileKind.MP3, FileKind.VTT, FileKind.MD))).assistantActions.isEmpty())
    }

    @Test fun noLaunchButtonsWithoutDriveOrWithoutAnyMp3() {
        assertTrue(calc(input(local = LocalState(driveEnabled = false))).assistantActions.isEmpty())
        assertTrue(calc(input(recording())).assistantActions.isEmpty())
    }

    @Test fun anMp3OnlyOnDriveStillOffersTheButtons() {
        val listing = DriveListing(mapOf("Note-$name.mp3" to 100L), listOf(DriveFile("f", "Note-$name.mp3", 100)))
        assertEquals(2, calc(input(recording(), drive = listing)).assistantActions.size)
    }

    @Test fun launchButtonsAreDisabledWhileAServerTaskIsActive() {
        val local = LocalState(driveEnabled = true, transcriptionTasks = listOf(task()))
        val actions = calc(input(local = local)).assistantActions
        assertEquals(2, actions.size)
        assertTrue(actions.none { it.enabled })
    }

    @Test fun aWaitReplacesLaunchButtonsWithCheckAndCancel() {
        val actions = calc(input(local = waiting())).assistantActions
        assertEquals(listOf(PipelineAction.CHECK_DRIVE, PipelineAction.CANCEL_ASSISTANT_WAIT), actions.map { it.action })
        assertEquals(listOf("Vérifier sur Drive", "Annuler l'attente"), actions.map { it.label })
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

    @Test fun theAssistantBadgeNeverOverridesErrorRecoverySendingOrTranscription() {
        val local = waiting()
        assertEquals("Erreur", calc(input(local = local.withError(name, Step.SEND, "x"))).badge)
        val onBox = Recording(name, RecordType.NOTE, 100, true, emptyMap(), DisplayState.OnBox)
        assertEquals("Récupération 40 %", calc(input(onBox, local, Busy(recovering = name, recoveringPercent = 40))).badge)
        assertEquals("Envoi…", calc(input(local = local, busy = Busy(sending = name))).badge)
        assertEquals("Transcription…", calc(input(local = local.copy(transcriptionTasks = listOf(task())))).badge)
    }

    @Test fun theWaitDoesNotChangeThePrimaryServerAction() {
        assertEquals(calc(input()).button?.action, calc(input(local = waiting())).button?.action)
        assertEquals(PipelineAction.CREATE_VTT_AND_MD, calc(input(local = waiting())).button?.action)
    }

    @Test fun theWaitDoesNotTakeAQueueRank() {
        assertEquals(null, calc(input(local = waiting())).queueRank)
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
