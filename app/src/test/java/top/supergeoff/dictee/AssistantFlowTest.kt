package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantFlowTest {
    private val name = "20260101120000"
    private val other = "20260202120000"
    private val destination = DriveDestination("account", "folder")
    private val enabled = LocalState(driveEnabled = true, driveAccount = "account", chosenFolderId = "folder")

    private fun recording(
        n: String = name, mp3: Boolean = true, vtt: Boolean = false, md: Boolean = false, onBox: Boolean = false, size: Long = 480_000,
    ) = Recording(
        n, RecordType.NOTE, size, onBox,
        buildMap {
            if (mp3) put(FileKind.MP3, PhoneFile(RecordName.fileName(RecordType.NOTE, n, FileKind.MP3), 480_000))
            if (vtt) put(FileKind.VTT, PhoneFile(RecordName.fileName(RecordType.NOTE, n, FileKind.VTT), 10))
            if (md) put(FileKind.MD, PhoneFile(RecordName.fileName(RecordType.NOTE, n, FileKind.MD), 10))
        },
        DisplayState.Recovered,
    )
    private fun listing(vararg files: DriveFile) = DriveListing(files.associate { it.name to it.size }, files.toList())
    private val mp3OnDrive = DriveFile("fileA", "Note-$name.mp3", 480_000)

    private fun plan(
        recording: Recording = recording(), local: LocalState = enabled, drive: DriveListing? = listing(mp3OnDrive),
        connected: Boolean = true, busy: Boolean = false, redoSummary: Boolean = false, hashes: Map<String, String> = emptyMap(),
        assistant: Assistant? = null, partsReady: Boolean = false,
    ) = AssistantFlow.plan(recording, local, drive, connected, busy, redoSummary, hashes, assistant, partsReady)

    private fun run(vararg steps: FlowStep, kind: MessageKind = MessageKind.COMPLETE) = FlowPlan.Run(steps.toList(), kind)

    @Test fun theMp3AlreadyOnDriveOnlyNeedsTheLaunch() {
        assertEquals(run(FlowStep.LAUNCH), plan())
        assertEquals(run(FlowStep.LAUNCH), plan(recording = recording(mp3 = false)))
        assertEquals(run(FlowStep.LAUNCH), plan(drive = listing(DriveFile("old", "$name.mp3", 1))))
    }

    @Test fun anMp3MissingFromDriveIsUploadedFirst() {
        assertEquals(run(FlowStep.UPLOAD_MP3, FlowStep.LAUNCH), plan(drive = listing()))
        assertEquals(run(FlowStep.UPLOAD_MP3, FlowStep.LAUNCH), plan(drive = null))
        assertEquals(run(FlowStep.UPLOAD_MP3, FlowStep.LAUNCH),
            plan(drive = listing(DriveFile("x", "Note-$other.mp3", 1), DriveFile("y", "Note-$name.vtt", 1))))
    }

    @Test fun anMp3OnlyOnTheBoxIsRecoveredThenUploaded() {
        val onBox = recording(mp3 = false, onBox = true)
        assertEquals(run(FlowStep.RECOVER, FlowStep.UPLOAD_MP3, FlowStep.LAUNCH), plan(recording = onBox, drive = listing()))
        assertEquals(FlowPlan.Refused("Le boîtier est hors de portée. Rapproche-le et réessaie."), plan(recording = onBox, drive = listing(), connected = false))
    }

    @Test fun aFailedRecoveryIsRetriedWhileTheBoxStillHasTheRecording() {
        val failed = enabled.copy(errors = mapOf(name to mapOf(Step.RECOVER to "coupure")))
        assertEquals(run(FlowStep.RECOVER, FlowStep.UPLOAD_MP3, FlowStep.LAUNCH), plan(recording = recording(onBox = true), local = failed, drive = listing()))
        assertTrue(plan(recording = recording(onBox = false), local = failed, drive = listing()) is FlowPlan.Refused)
    }

    @Test fun noMp3AnywhereIsRefusedWithAReason() {
        assertEquals(FlowPlan.Refused("Le MP3 n'est ni sur le téléphone, ni sur le boîtier, ni sur Drive."),
            plan(recording = recording(mp3 = false), drive = listing()))
    }

    @Test fun homonymMp3sOnDriveAreRefusedAsAConflict() {
        assertEquals(FlowPlan.Refused("Plusieurs MP3 portent ce nom dans le dossier Drive."),
            plan(drive = listing(DriveFile("a", "Note-$name.mp3", 1), DriveFile("b", "Note-$name.mp3", 1))))
    }

    @Test fun driveMustBeEnabledAndTheSettingsPageIsOffered() {
        assertEquals(FlowPlan.Refused("Active l'envoi vers Drive pour utiliser un assistant.", needsDriveSettings = true),
            plan(local = LocalState(driveEnabled = false)))
    }

    @Test fun anOpenWaitBusyOrFinishedRecordingIsRefused() {
        val waiting = enabled.withAssistantRequest(AssistantRequest(name, Assistant.CLAUDE, 1L))
        assertEquals(FlowPlan.Refused("En attente de Claude."), plan(local = waiting))
        assertEquals(FlowPlan.Refused("Traitement en cours."), plan(busy = true))
        assertEquals(FlowPlan.Refused("Déjà traité."), plan(recording = recording(vtt = true, md = true)))
    }

    @Test fun aTranscriptionWithoutSynthesisUsesTheSynthesisOnlyMessage() {
        val withVtt = recording(vtt = true)
        val vttName = "Note-$name.vtt"
        val vttOnDrive = DriveFile("v1", vttName, 10)
        val current = enabled.copy(driveReceipts = listOf(DriveReceipt(destination, vttName, "v1", "hash")))
        assertEquals(run(FlowStep.LAUNCH, kind = MessageKind.SUMMARY_ONLY),
            plan(recording = withVtt, local = current, drive = listing(vttOnDrive), hashes = mapOf(vttName to "hash")))
        assertEquals(run(FlowStep.UPLOAD_VTT, FlowStep.LAUNCH, kind = MessageKind.SUMMARY_ONLY),
            plan(recording = withVtt, local = current, drive = listing(vttOnDrive), hashes = mapOf(vttName to "changed")))
        assertEquals(run(FlowStep.UPLOAD_VTT, FlowStep.LAUNCH, kind = MessageKind.SUMMARY_ONLY), plan(recording = withVtt, drive = listing()))
    }

    @Test fun redoingTheSynthesisNeedsTheTranscriptionAndWorksEvenWhenBothFilesExist() {
        assertEquals(FlowPlan.Refused("La transcription n'existe pas encore."), plan(redoSummary = true))
        val both = recording(vtt = true, md = true)
        val vttName = "Note-$name.vtt"
        val current = enabled.copy(driveReceipts = listOf(DriveReceipt(destination, vttName, "v1", "hash")))
        assertEquals(run(FlowStep.LAUNCH, kind = MessageKind.SUMMARY_ONLY),
            plan(recording = both, local = current, drive = listing(DriveFile("v1", vttName, 10)), redoSummary = true, hashes = mapOf(vttName to "hash")))
    }

    @Test fun theDriveFilesAreLookedUpByName() {
        assertEquals(mp3OnDrive, AssistantFlow.driveMp3(name, listing(mp3OnDrive)))
        assertNull(AssistantFlow.driveMp3(name, listing()))
        assertNull(AssistantFlow.driveMp3(name, null))
        val vtt = DriveFile("v1", "Note-$name.vtt", 10)
        assertEquals(vtt, AssistantFlow.driveVtt(name, listing(vtt)))
    }

    // --- Lot

    private fun batch(
        recordings: List<Recording>, local: LocalState = enabled, drive: DriveListing? = listing(),
        connected: Boolean = true, busy: Set<String> = emptySet(),
    ) = AssistantFlow.planBatch(recordings, local, drive, connected, busy)

    @Test fun aBatchRecoversUploadsAndSendsOneMessage() {
        val onPhoneAndDrive = recording()
        val onPhoneOnly = recording(other)
        val onBox = recording("20260303120000", mp3 = false, onBox = true)
        val drive = listing(mp3OnDrive)
        val result = batch(listOf(onPhoneAndDrive, onPhoneOnly, onBox), drive = drive) as BatchPlan.Run
        assertEquals(listOf(FlowStep.RECOVER, FlowStep.UPLOAD_MP3, FlowStep.LAUNCH), result.steps)
        assertEquals(listOf(name, other, "20260303120000"), result.included)
        assertEquals(listOf("20260303120000"), result.recover)
        assertEquals(listOf(other, "20260303120000"), result.upload)
        assertTrue(result.excluded.isEmpty())
    }

    @Test fun aBatchWithEverythingOnDriveOnlyLaunches() {
        val result = batch(listOf(recording()), drive = listing(mp3OnDrive)) as BatchPlan.Run
        assertEquals(listOf(FlowStep.LAUNCH), result.steps)
    }

    @Test fun aBatchExcludesWhatCannotBeProcessedAndSaysWhy() {
        val waiting = enabled.withAssistantRequest(AssistantRequest("w", Assistant.GEMINI, 1L))
            .copy(errors = mapOf("e" to mapOf(Step.RECOVER to "coupure")))
        val recordings = listOf(
            recording(), recording("w"), recording("e", onBox = true), recording("d", vtt = true, md = true),
            recording("n", mp3 = false), recording("b"), recording("o", mp3 = false, onBox = true),
        )
        val result = batch(recordings, local = waiting, drive = listing(mp3OnDrive), connected = false, busy = setOf("b")) as BatchPlan.Run
        assertEquals(listOf(name), result.included)
        assertEquals(
            mapOf("w" to BatchExclusion.WAITING, "e" to BatchExclusion.RECOVERY_ERROR, "d" to BatchExclusion.DONE,
                "n" to BatchExclusion.NO_MP3, "b" to BatchExclusion.BUSY, "o" to BatchExclusion.OUT_OF_RANGE),
            result.excluded,
        )
    }

    @Test fun aBatchWithNothingLeftIsRefusedAndDriveMustBeEnabled() {
        assertEquals(FlowPlan.Refused("Rien à traiter : 1 enregistrement ignoré (déjà traité)."),
            batch(listOf(recording(vtt = true, md = true))))
        assertEquals(FlowPlan.Refused("Active l'envoi vers Drive pour utiliser un assistant.", needsDriveSettings = true),
            batch(listOf(recording()), local = LocalState(driveEnabled = false)))
    }

    @Test fun exclusionsAreSummarizedInOneSentence() {
        assertEquals("2 enregistrements ignorés (1 en attente, 1 déjà traité).",
            AssistantFlow.exclusionSummary(mapOf("a" to BatchExclusion.WAITING, "b" to BatchExclusion.DONE)))
        assertEquals("1 enregistrement ignoré (sans MP3).", AssistantFlow.exclusionSummary(mapOf("a" to BatchExclusion.NO_MP3)))
        assertNull(AssistantFlow.exclusionSummary(emptyMap()))
    }

    private val longMp3OnDrive = DriveFile("fileA", "Note-$name.mp3", 16_000_000)
    private fun long(mp3: Boolean = true, onBox: Boolean = false, vtt: Boolean = false) = recording(mp3 = mp3, onBox = onBox, vtt = vtt, size = 16_000_000)

    @Test fun aLongMp3IsCutIntoPartsBeforeTheLaunch() {
        assertEquals(run(FlowStep.UPLOAD_PARTS, FlowStep.LAUNCH), plan(recording = long(), drive = listing(longMp3OnDrive)))
        assertEquals(run(FlowStep.UPLOAD_MP3, FlowStep.UPLOAD_PARTS, FlowStep.LAUNCH), plan(recording = long(), drive = listing()))
    }

    @Test fun thePartsAreNotCutAgainOnceTheyAreOnDrive() {
        assertEquals(run(FlowStep.LAUNCH), plan(recording = long(), drive = listing(longMp3OnDrive), partsReady = true))
        assertEquals(run(FlowStep.UPLOAD_MP3, FlowStep.LAUNCH), plan(recording = long(), drive = listing(), partsReady = true))
    }

    @Test fun aLongMp3OnlyOnTheBoxIsRecoveredFirstEvenWhenDriveHasIt() {
        assertEquals(run(FlowStep.RECOVER, FlowStep.UPLOAD_MP3, FlowStep.UPLOAD_PARTS, FlowStep.LAUNCH),
            plan(recording = long(mp3 = false, onBox = true), drive = listing()))
        assertEquals(run(FlowStep.RECOVER, FlowStep.UPLOAD_PARTS, FlowStep.LAUNCH),
            plan(recording = long(mp3 = false, onBox = true), drive = listing(longMp3OnDrive)))
        assertEquals(FlowPlan.Refused("Le boîtier est hors de portée. Rapproche-le et réessaie."),
            plan(recording = long(mp3 = false, onBox = true), drive = listing(longMp3OnDrive), connected = false))
    }

    @Test fun aLongMp3OnlyOnDriveCannotBeCut() {
        assertEquals(FlowPlan.Refused("Ce MP3 est trop long pour Claude et n'est plus sur le téléphone. Récupère-le d'abord."),
            plan(recording = long(mp3 = false), drive = listing(longMp3OnDrive)))
    }

    @Test fun aLongRecordingWithATranscriptOnlyNeedsTheSummary() {
        assertEquals(run(FlowStep.UPLOAD_VTT, FlowStep.LAUNCH, kind = MessageKind.SUMMARY_ONLY), plan(recording = long(vtt = true), drive = listing(longMp3OnDrive)))
    }

    @Test fun geminiCannotReadTheAudioSoItNeedsAnExistingTranscript() {
        val refused = FlowPlan.Refused("Gemini ne lit pas l'audio sur Drive. Transcris d'abord avec Claude, puis refais la synthèse avec Gemini.")
        assertEquals(refused, plan(assistant = Assistant.GEMINI))
        assertEquals(run(FlowStep.UPLOAD_VTT, FlowStep.LAUNCH, kind = MessageKind.SUMMARY_ONLY), plan(recording = recording(vtt = true), assistant = Assistant.GEMINI))
        assertEquals(run(FlowStep.LAUNCH), plan(assistant = Assistant.CLAUDE))
    }

    @Test fun aBatchLeavesLongRecordingsOutAndRefusesGemini() {
        val shortOne = recording()
        val longOne = recording(n = other, size = 16_000_000)
        val batch = AssistantFlow.planBatch(listOf(shortOne, longOne), enabled, listing(mp3OnDrive), connected = true, busyNames = emptySet())
        batch as BatchPlan.Run
        assertEquals(listOf(name), batch.included)
        assertEquals(mapOf(other to BatchExclusion.TOO_LONG), batch.excluded)
        assertEquals(FlowPlan.Refused("Rien à traiter : 1 enregistrement ignoré (trop long, à traiter seul)."),
            AssistantFlow.planBatch(listOf(longOne), enabled, listing(), connected = true, busyNames = emptySet()))
        assertEquals(FlowPlan.Refused("Gemini ne lit pas l'audio sur Drive. Transcris d'abord avec Claude, puis refais la synthèse avec Gemini."),
            AssistantFlow.planBatch(listOf(shortOne), enabled, listing(mp3OnDrive), connected = true, busyNames = emptySet(), assistant = Assistant.GEMINI))
    }
}
