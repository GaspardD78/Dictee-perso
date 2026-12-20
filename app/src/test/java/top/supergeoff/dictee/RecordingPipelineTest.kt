package top.supergeoff.dictee

import org.junit.Assert.*
import org.junit.Test

class RecordingPipelineTest {
    private val name = "20261111120000"
    private fun recording(vararg kinds: FileKind, onBox: Boolean = true) = Recording(
        name, RecordType.NOTE, 100, onBox,
        kinds.associateWith { PhoneFile("Note-$name.${it.ext}", 100) }, DisplayState.OnBox,
    )
    private fun input(
        r: Recording = recording(),
        errors: Map<Step, String> = emptyMap(), busy: Busy = Busy(), drive: DriveListing? = null,
        driveEnabled: Boolean = false, connected: Boolean = true,
    ) = PipelineInput(r, LocalState(errors = mapOf(name to errors), driveEnabled = driveEnabled), busy, drive, connected)
    private fun result(i: PipelineInput) = RecordingPipeline.calculate(i)
    private fun status(i: PipelineInput, stage: PipelineStage) = result(i).steps.single { it.stage == stage }.status

    @Test fun remoteCopiesRequireReceiptForCurrentDestinationAndIdentity() {
        val entries = FileKind.entries.map { DriveFile(it.ext, "Call-$name.${it.ext}", 10) }
        val listing = DriveListing(entries.associate { it.name to it.size }, entries)
        val r = Recordings.merge(emptyList(), emptyList(), listing, emptyMap(), Busy()).single()
        val destination = DriveDestination("account", "folder")
        val receipts = entries.map { DriveReceipt(destination, it.name, it.id, "hash") }
        val local = LocalState(driveEnabled = true, driveAccount = destination.account, chosenFolderId = destination.folderId)
        val base = PipelineInput(r, local, Busy(), listing, true)
        val variants = listOf(
            emptyList(),
            receipts.map { it.copy(destination = DriveDestination("account", "other")) },
            receipts.map { it.copy(driveFileId = "other") },
            receipts.map { it.copy(sha256 = "") },
        )
        for (proof in variants) {
            val presentation = result(base.copy(local = local.copy(driveReceipts = proof)))
            for (step in presentation.steps.take(3)) {
                assertEquals(PipelineStatus.TODO, step.status)
                assertEquals("Absent", step.label)
                assertTrue(step.reason.orEmpty().contains("non vérifiée"))
            }
            assertNull(presentation.button)
        }
        val missingDestination = result(base.copy(local = local.copy(chosenFolderId = null, driveReceipts = receipts)))
        assertEquals(listOf("Absent", "Absent", "Absent"), missingDestination.steps.take(3).map { it.label })
        val duplicate = entries + DriveFile("duplicate", "Note-$name.vtt", 10)
        val duplicateResult = result(base.copy(
            drive = DriveListing(duplicate.associate { it.name to it.size }, duplicate),
            local = local.copy(driveReceipts = receipts),
        ))
        assertEquals("Absent", duplicateResult.steps.single { it.stage == PipelineStage.VTT }.label)
        val legacy = DriveFile("legacy", "$name.mp3", 10)
        val legacyResult = result(base.copy(
            drive = DriveListing(mapOf(legacy.name to legacy.size), listOf(legacy)),
            local = local.copy(driveReceipts = listOf(DriveReceipt(destination, legacy.name, legacy.id, "hash"))),
        ))
        assertEquals("Sur Drive", legacyResult.steps.single { it.stage == PipelineStage.PHONE }.label)
        val verified = base.copy(local = local.copy(driveReceipts = receipts))
        assertEquals(listOf("Sur Drive", "Sur Drive", "Sur Drive"), result(verified).steps.take(3).map { it.label })
        val absent = result(base.copy(drive = DriveListing(emptyMap())))
        assertEquals(listOf("Absent", "Absent", "Absent"), absent.steps.take(3).map { it.label })
        val localMp3 = result(base.copy(recording = recording(FileKind.MP3, onBox = false)))
        assertEquals(listOf("Fait", "Absent", "Absent"), localMp3.steps.take(3).map { it.label })
        assertNull(localMp3.button)
        assertNull(result(verified.copy(recording = recording(FileKind.MP3, onBox = false))).button)
        assertEquals(PipelineAction.RECOVER, result(base.copy(recording = recording())).button?.action)
    }

    @Test fun driveCompletionUsesCurrentProof() {
        val r = recording(FileKind.MP3, FileKind.VTT, FileKind.MD)
        val entries = r.phoneFiles.values.map { DriveFile(it.fileName, it.fileName, it.size) }
        val hashes = r.phoneFiles.filterKeys { it != FileKind.MP3 }.values.associate { it.fileName to "hash" }
        val destination = DriveDestination("account", "folder")
        val receipts = entries.filter { it.name in hashes }.map { DriveReceipt(destination, it.name, it.id, "hash") }
        val local = LocalState(driveEnabled = true, driveAccount = "account", chosenFolderId = "folder", driveReceipts = receipts)
        val listing = DriveListing(entries.associate { it.name to it.size }, entries)
        val base = PipelineInput(r, local, Busy(), listing, true, documentHashes = hashes)
        assertEquals(PipelineStatus.DONE, status(base, PipelineStage.DRIVE))
        assertEquals("Sur Drive", result(base).badge)
        assertEquals(PipelineStatus.TODO, status(base.copy(documentHashes = emptyMap()), PipelineStage.DRIVE))
        assertEquals(PipelineStatus.TODO, status(base.copy(local = local.copy(driveReceipts = emptyList())), PipelineStage.DRIVE))
    }

    @Test fun counterAndPresentationAgreeOnCurrentDocuments() {
        val r = recording(FileKind.MP3, FileKind.VTT, FileKind.MD)
        val entries = r.phoneFiles.values.map { DriveFile(it.fileName, it.fileName, it.size) }
        val hashes = r.phoneFiles.filterKeys { it != FileKind.MP3 }.values.associate { it.fileName to "hash" }
        val destination = DriveDestination("account", "folder")
        val receipts = entries.filter { it.name in hashes }.map { DriveReceipt(destination, it.name, it.id, "hash") }
        val local = LocalState(driveEnabled = true, driveAccount = "account", chosenFolderId = "folder", driveReceipts = receipts)
        val listing = DriveListing(entries.associate { it.name to it.size }, entries)
        val ui = UiState(local = local, recordings = listOf(r), drive = listing, documentHashes = hashes)
        assertTrue(ui.toSend.isEmpty())
        assertEquals("Sur Drive", recordingListPresentation(r, ui).badge)
        val changed = ui.copy(documentHashes = hashes + (r.phoneFiles.getValue(FileKind.VTT).fileName to "other"))
        assertEquals(listOf(r), changed.toSend)
        assertNotEquals("Sur Drive", recordingListPresentation(r, changed).badge)
    }

    @Test fun mp3PrefixAndLegacyMatchingAgreeWithCounterAndPresentation() {
        val r = recording(FileKind.MP3, FileKind.VTT, FileKind.MD)
        val documents = r.phoneFiles.filterKeys { it != FileKind.MP3 }.values.map { DriveFile(it.fileName, it.fileName, it.size) }
        val hashes = documents.associate { it.name to "hash" }
        val destination = DriveDestination("account", "folder")
        val receipts = documents.map { DriveReceipt(destination, it.name, it.id, "hash") }
        val local = LocalState(driveEnabled = true, driveAccount = "account", chosenFolderId = "folder", driveReceipts = receipts)
        fun ui(vararg mp3: String): UiState {
            val entries = documents + mp3.map { DriveFile(it, it, 100) }
            return UiState(local = local, recordings = listOf(r), drive = DriveListing(entries.associate { it.name to it.size }, entries), documentHashes = hashes)
        }
        for (remote in listOf("Call-$name.mp3", "$name.mp3")) {
            val current = ui(remote)
            assertTrue(current.toSend.isEmpty())
            assertEquals("Sur Drive", recordingListPresentation(r, current).badge)
        }
        val conflict = ui("Note-$name.mp3", "Call-$name.mp3")
        assertEquals(listOf(r), conflict.toSend)
        assertEquals(PipelineAction.SEND, recordingListPresentation(r, conflict).button?.action)
        assertNotEquals("Sur Drive", recordingListPresentation(r, conflict).badge)
    }

    @Test fun documentsCanBeSentWithoutLocalMp3() {
        val r = recording(FileKind.VTT, FileKind.MD, onBox = false)
        val local = LocalState(driveEnabled = true, driveSendChoice = DriveSendChoice.DOCUMENTS_ONLY)
        val ui = UiState(local = local, recordings = listOf(r))
        assertEquals(listOf(r), ui.toSend)
        assertEquals(PipelineAction.SEND, recordingListPresentation(r, ui).button?.action)
    }



    @Test fun stageTableMatchesSpec() {
        data class Case(val stage: PipelineStage, val input: PipelineInput, val expected: PipelineStatus)
        val mp3 = recording(FileKind.MP3)
        val vtt = recording(FileKind.MP3, FileKind.VTT)
        val all = recording(FileKind.MP3, FileKind.VTT, FileKind.MD)
        val cases = listOf(
            Case(PipelineStage.PHONE, input(r = mp3, busy = Busy(recovering = name), errors = mapOf(Step.RECOVER to "erreur")), PipelineStatus.DONE),
            Case(PipelineStage.PHONE, input(busy = Busy(recovering = name)), PipelineStatus.RUNNING),
            Case(PipelineStage.PHONE, input(errors = mapOf(Step.RECOVER to "coupure")), PipelineStatus.ERROR),
            Case(PipelineStage.PHONE, input(), PipelineStatus.TODO),
            Case(PipelineStage.PHONE, input(r = recording(onBox = false)), PipelineStatus.TODO),
            Case(PipelineStage.VTT, input(r = vtt), PipelineStatus.DONE),
            Case(PipelineStage.VTT, input(r = mp3), PipelineStatus.TODO),
            Case(PipelineStage.MD, input(r = all), PipelineStatus.DONE),
            Case(PipelineStage.MD, input(r = vtt), PipelineStatus.TODO),
            Case(PipelineStage.DRIVE, input(r = all, driveEnabled = true, busy = Busy(sending = name)), PipelineStatus.RUNNING),
            Case(PipelineStage.DRIVE, input(r = all, driveEnabled = true, errors = mapOf(Step.SEND to "erreur")), PipelineStatus.ERROR),
            Case(PipelineStage.DRIVE, input(r = all, driveEnabled = true, drive = DriveListing(all.phoneFiles.values.associate { it.fileName to it.size })), PipelineStatus.TODO),
            Case(PipelineStage.DRIVE, input(r = all), PipelineStatus.TODO),
            Case(PipelineStage.DRIVE, input(r = all, driveEnabled = true), PipelineStatus.TODO),
        )
        cases.forEachIndexed { index, c -> assertEquals("case $index ${c.stage}", c.expected, status(c.input, c.stage)) }
    }

    @Test fun primaryActionTableMatchesSpec() {
        val mp3 = recording(FileKind.MP3)
        val vtt = recording(FileKind.MP3, FileKind.VTT)
        val all = recording(FileKind.MP3, FileKind.VTT, FileKind.MD)
        val cases = listOf(
            input(busy = Busy(recovering = name)) to null,
            input(errors = mapOf(Step.RECOVER to "coupure")) to PipelineAction.RETRY_RECOVERY,
            input() to PipelineAction.RECOVER,
            input(r = mp3) to null,
            input(r = all, driveEnabled = true, errors = mapOf(Step.SEND to "erreur")) to PipelineAction.RETRY_SEND,
            input(r = all, driveEnabled = true) to PipelineAction.SEND,
            input(r = all) to null,
            input(r = recording(onBox = false)) to null,
        )
        cases.forEachIndexed { index, (i, expected) -> assertEquals("case $index", expected, result(i).button?.action) }
        assertFalse(result(input(connected = false)).button!!.enabled)
    }







    @Test fun firstReasonFollowsPipelineOrder() {
        val i = input(r = recording(), errors = mapOf(Step.RECOVER to "boîtier", Step.SEND to "drive"), driveEnabled = true)
        assertEquals(PipelineStage.PHONE, result(i).reason?.stage)
    }

    @Test fun badgePrioritizesErrorThenRunning() {
        val mp3 = recording(FileKind.MP3)
        assertEquals("Erreur", result(input(r = mp3, errors = mapOf(Step.SEND to "erreur"), busy = Busy(recovering = name), driveEnabled = true)).badge)
        assertTrue(result(input(r = mp3, busy = Busy(sending = name), driveEnabled = true)).badge.startsWith("Envoi"))
    }


    @Test fun accessDeniedShowsStateAndGrantButtonInsteadOfRetry() {
        val i = input(r = recording(FileKind.MP3, FileKind.VTT, FileKind.MD), errors = mapOf(Step.SEND to DriveAccess.STATUS), driveEnabled = true)
        val drive = result(i).steps.single { it.stage == PipelineStage.DRIVE }
        assertEquals(PipelineStatus.ERROR, drive.status)
        assertEquals(DriveAccess.STATUS, drive.label)
        assertEquals(DriveAccess.REASON_TEXT, drive.reason)
        assertEquals(PipelineButton(PipelineAction.GRANT_ACCESS, "Accorder l'accès Drive et relancer"), result(i).button)
    }
}
