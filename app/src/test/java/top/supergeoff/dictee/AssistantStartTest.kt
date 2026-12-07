package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantStartTest {
    private val name = "20260101120000"
    private fun recording(onPhone: Boolean = true, type: RecordType = RecordType.NOTE) = Recording(
        name, type, 480_000, false,
        if (onPhone) mapOf(FileKind.MP3 to PhoneFile(RecordName.fileName(type, name, FileKind.MP3), 480_000)) else emptyMap(),
        DisplayState.Recovered,
    )
    private fun listing(vararg files: DriveFile) = DriveListing(files.associate { it.name to it.size }, files.toList())
    private val enabled = LocalState(driveEnabled = true)
    private fun check(
        recording: Recording = recording(), local: LocalState = enabled, drive: DriveListing? = listing(DriveFile("fileA", "Note-$name.mp3", 480_000)),
    ) = AssistantStart.check(recording, local, drive)

    @Test fun readyWhenTheMp3IsInTheCurrentDriveFolder() {
        assertEquals(AssistantStart.Ready(DriveFile("fileA", "Note-$name.mp3", 480_000)), check())
    }

    @Test fun readyEvenWithoutAPhoneCopyWhenTheMp3IsOnDrive() {
        assertTrue(check(recording = recording(onPhone = false)) is AssistantStart.Ready)
    }

    @Test fun legacyMp3NameWithoutPrefixIsAccepted() {
        val result = check(drive = listing(DriveFile("old", "$name.mp3", 1)))
        assertEquals(AssistantStart.Ready(DriveFile("old", "$name.mp3", 1)), result)
    }

    @Test fun mp3MissingFromDriveAsksForUploadWhenThePhoneHasIt() {
        assertEquals(AssistantStart.NeedsUpload, check(drive = listing()))
        assertEquals(AssistantStart.NeedsUpload, check(drive = null))
    }

    @Test fun otherRecordingsFilesDoNotCount() {
        assertEquals(AssistantStart.NeedsUpload, check(drive = listing(DriveFile("x", "Note-20260202120000.mp3", 1), DriveFile("y", "Note-$name.vtt", 1))))
    }

    @Test fun noMp3AnywhereIsRefusedWithAReason() {
        val result = check(recording = recording(onPhone = false), drive = listing())
        assertEquals(AssistantStart.Refused("Le MP3 n'est ni sur le téléphone ni sur Drive."), result)
    }

    @Test fun homonymMp3sOnDriveAreRefusedAsAConflict() {
        val result = check(drive = listing(DriveFile("a", "Note-$name.mp3", 1), DriveFile("b", "Note-$name.mp3", 1)))
        assertEquals(AssistantStart.Refused("Plusieurs MP3 portent ce nom dans le dossier Drive."), result)
    }

    @Test fun driveDisabledIsRefused() {
        assertEquals(AssistantStart.Refused("Active l'envoi vers Drive dans les réglages."), check(local = LocalState(driveEnabled = false)))
    }

    @Test fun anActiveServerTaskIsRefused() {
        val task = TranscriptionTask("local", name, "a.mp3", "a.vtt", "folder", "hash", "https://example.invalid/v1", "ref", "fr", "model",
            TranscriptionPhase.PENDING)
        assertEquals(AssistantStart.Refused("Un traitement est déjà en cours sur cet enregistrement."),
            check(local = enabled.copy(transcriptionTasks = listOf(task))))
    }

    @Test fun aFinishedServerTaskDoesNotBlock() {
        val task = TranscriptionTask("local", name, "a.mp3", "a.vtt", "folder", "hash", "https://example.invalid/v1", "ref", "fr", "model",
            TranscriptionPhase.CANCELLED)
        assertTrue(check(local = enabled.copy(transcriptionTasks = listOf(task))) is AssistantStart.Ready)
    }

    @Test fun anOpenWaitIsRefusedUntilItIsCancelled() {
        val local = enabled.withAssistantRequest(AssistantRequest(name, Assistant.CLAUDE, 1L))
        assertEquals(AssistantStart.Refused("Une attente est déjà ouverte. Annule-la d'abord."), check(local = local))
    }

    @Test fun requestsAreReplacedPerRecordingAndRemovedOnCancel() {
        val a = AssistantRequest(name, Assistant.CLAUDE, 1L)
        val other = AssistantRequest("20260202120000", Assistant.GEMINI, 2L)
        val state = enabled.withAssistantRequest(a).withAssistantRequest(other)
        assertEquals(listOf(a, other), state.assistantRequests)
        val replaced = state.withAssistantRequest(a.copy(assistant = Assistant.GEMINI, requestedAtMillis = 3L))
        assertEquals(listOf(other, a.copy(assistant = Assistant.GEMINI, requestedAtMillis = 3L)), replaced.assistantRequests)
        assertEquals(listOf(other), state.withoutAssistantRequest(name).assistantRequests)
        assertEquals(state, state.withoutAssistantRequest("inconnu"))
    }
}
