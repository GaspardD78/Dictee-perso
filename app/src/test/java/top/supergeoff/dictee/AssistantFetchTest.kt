package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantFetchTest {
    private val name = "20260101120000"
    private val vttName = "Note-$name.vtt"
    private val mdName = "Note-$name.md"
    private fun recording(vararg phone: FileKind, type: RecordType = RecordType.NOTE) = Recording(
        name, type, 480_000, false,
        phone.associateWith { PhoneFile(RecordName.fileName(type, name, it), 10) } + (FileKind.MP3 to PhoneFile("Note-$name.mp3", 480_000)),
        DisplayState.Recovered,
    )
    private fun file(id: String, n: String, size: Long = 10, mime: String? = "text/plain", md5: String? = "m-$id") = DriveFile(id, n, size, mime, md5)
    private fun plan(rec: Recording, remote: List<DriveFile>, issues: List<AssistantIssue> = emptyList()) =
        AssistantFetch.plan(rec, remote, issues).associate { it.kind to it }

    @Test fun vttAndMdOnDriveAndAbsentFromThePhoneAreBothDownloaded() {
        val p = plan(recording(), listOf(file("v", vttName), file("m", mdName)))
        assertEquals(FetchAction.DOWNLOAD, p.getValue(FileKind.VTT).action)
        assertEquals("v", p.getValue(FileKind.VTT).file?.id)
        assertEquals(FetchAction.DOWNLOAD, p.getValue(FileKind.MD).action)
    }

    @Test fun aLocalFileOfThatKindIsNeverReplaced() {
        val p = plan(recording(FileKind.VTT), listOf(file("v", vttName), file("m", mdName)))
        assertEquals(FetchAction.SKIP_LOCAL, p.getValue(FileKind.VTT).action)
        assertNull(p.getValue(FileKind.VTT).file)
        assertEquals(FetchAction.DOWNLOAD, p.getValue(FileKind.MD).action)
    }

    @Test fun onlyTheMissingKindIsDownloadedWhenTheOtherIsLocal() {
        val p = plan(recording(FileKind.MD), listOf(file("v", vttName)))
        assertEquals(FetchAction.DOWNLOAD, p.getValue(FileKind.VTT).action)
        assertEquals(FetchAction.SKIP_LOCAL, p.getValue(FileKind.MD).action)
    }

    @Test fun nothingOnDriveMeansMissing() {
        val p = plan(recording(), emptyList())
        assertEquals(FetchAction.MISSING, p.getValue(FileKind.VTT).action)
        assertEquals(FetchAction.MISSING, p.getValue(FileKind.MD).action)
    }

    @Test fun homonymsAreAConflictAndNothingIsDownloaded() {
        val p = plan(recording(), listOf(file("a", vttName), file("b", vttName)))
        assertEquals(FetchAction.CONFLICT, p.getValue(FileKind.VTT).action)
        assertNull(p.getValue(FileKind.VTT).file)
    }

    @Test fun aConvertedGoogleDocumentCannotBeDownloaded() {
        val p = plan(recording(), listOf(file("m", mdName, size = 0, mime = "application/vnd.google-apps.document")))
        assertEquals(FetchAction.UNSUPPORTED, p.getValue(FileKind.MD).action)
    }

    @Test fun anEmptyFileIsIgnoredUntilItHasContent() {
        val p = plan(recording(), listOf(file("v", vttName, size = 0)))
        assertEquals(FetchAction.EMPTY, p.getValue(FileKind.VTT).action)
    }

    @Test fun filesOfOtherRecordingsAndOtherNamesAreIgnored() {
        val remote = listOf(file("x", "Note-20260202120000.vtt"), file("y", "Call-$name.vtt"), file("z", "$name.vtt"), file("w", "notes.md"))
        val p = plan(recording(), remote)
        assertEquals(FetchAction.MISSING, p.getValue(FileKind.VTT).action)
        assertEquals(FetchAction.MISSING, p.getValue(FileKind.MD).action)
    }

    @Test fun callRecordingsLookForTheCallPrefix() {
        val p = plan(recording(type = RecordType.CALL), listOf(file("v", "Call-$name.vtt")))
        assertEquals(FetchAction.DOWNLOAD, p.getValue(FileKind.VTT).action)
    }

    @Test fun aRejectedFileIsNotRetriedUntilItsChecksumChanges() {
        val issue = AssistantIssue(name, "v", "m-v", "VTT invalide")
        assertEquals(FetchAction.UNCHANGED, plan(recording(), listOf(file("v", vttName)), listOf(issue)).getValue(FileKind.VTT).action)
        val changed = listOf(file("v", vttName, md5 = "autre"))
        assertEquals(FetchAction.DOWNLOAD, plan(recording(), changed, listOf(issue)).getValue(FileKind.VTT).action)
        val otherId = listOf(file("v2", vttName))
        assertEquals(FetchAction.DOWNLOAD, plan(recording(), otherId, listOf(issue)).getValue(FileKind.VTT).action)
    }

    @Test fun aFileWithoutChecksumIsRetriedBecauseItsChangeCannotBeSeen() {
        val issue = AssistantIssue(name, "v", null, "VTT invalide")
        assertEquals(FetchAction.DOWNLOAD, plan(recording(), listOf(file("v", vttName, md5 = null)), listOf(issue)).getValue(FileKind.VTT).action)
    }

    @Test fun anIssueOfAnotherRecordingDoesNotBlock() {
        val issue = AssistantIssue("20260202120000", "v", "m-v", "VTT invalide")
        assertEquals(FetchAction.DOWNLOAD, plan(recording(), listOf(file("v", vttName)), listOf(issue)).getValue(FileKind.VTT).action)
    }

    @Test fun refreshFetchesOnlyRecordingsWithAnOpenWaitOrAtLeastOneLocalFile() {
        val waiting = LocalState().withAssistantRequest(AssistantRequest(name, Assistant.CLAUDE, 1L))
        val none = Recording(name, RecordType.NOTE, 1, true, emptyMap(), DisplayState.OnBox)
        assertFalse(AssistantFetch.eligibleForRefresh(none, LocalState()))
        assertTrue(AssistantFetch.eligibleForRefresh(none, waiting))
        assertTrue(AssistantFetch.eligibleForRefresh(recording(), LocalState()))
        assertTrue(AssistantFetch.eligibleForRefresh(recording(FileKind.VTT), LocalState()))
    }

    @Test fun anEmptiedRecordingAfterFreeingSpaceIsNotFetchedAgain() {
        val freed = Recording(name, RecordType.NOTE, 480_000, false, emptyMap(), DisplayState.OnDrive)
        assertFalse(AssistantFetch.eligibleForRefresh(freed, LocalState()))
    }

    @Test fun theWaitEndsOnlyWhenBothDocumentsAreOnThePhone() {
        val state = LocalState().withAssistantRequest(AssistantRequest(name, Assistant.GEMINI, 1L))
        val vttOnly = recording(FileKind.VTT)
        val both = recording(FileKind.VTT, FileKind.MD)
        assertEquals(1, state.withoutCompletedAssistantRequests(listOf(vttOnly)).assistantRequests.size)
        assertEquals(0, state.withoutCompletedAssistantRequests(listOf(both)).assistantRequests.size)
        assertEquals(1, state.withoutCompletedAssistantRequests(emptyList()).assistantRequests.size)
    }

    @Test fun provenanceIsShownOnlyWhileTheLocalHashMatchesTheFetchedOne() {
        val local = LocalState(fetchedDocuments = listOf(
            FetchedDocument(vttName, "v", "h1", DocumentOrigin.CLAUDE),
            FetchedDocument(mdName, "m", "h2", DocumentOrigin.GEMINI),
            FetchedDocument("Note-20260202120000.md", "z", "h3", DocumentOrigin.EXTERNAL),
        ))
        assertEquals("Claude (Drive)", AssistantFetch.provenanceLabel(vttName, "h1", local))
        assertEquals("Gemini (Drive)", AssistantFetch.provenanceLabel(mdName, "h2", local))
        assertEquals("Assistant externe", AssistantFetch.provenanceLabel("Note-20260202120000.md", "h3", local))
        assertNull(AssistantFetch.provenanceLabel(vttName, "modifié", local))
        assertNull(AssistantFetch.provenanceLabel(vttName, null, local))
        assertNull(AssistantFetch.provenanceLabel("Note-$name.mp3", "h1", local))
    }

    @Test fun originFollowsTheOpenWaitAtFetchTimeElseExternal() {
        assertEquals(DocumentOrigin.CLAUDE, AssistantFetch.originFor(AssistantRequest(name, Assistant.CLAUDE, 1L)))
        assertEquals(DocumentOrigin.GEMINI, AssistantFetch.originFor(AssistantRequest(name, Assistant.GEMINI, 1L)))
        assertEquals(DocumentOrigin.EXTERNAL, AssistantFetch.originFor(null))
    }

    @Test fun fetchedDocumentsStillOnDriveAreKnownToTheNormalListingSoTheyAreNotSentAgain() {
        val destination = DriveDestination("synthetic@example.invalid", "folder1")
        val local = LocalState(
            fetchedDocuments = listOf(FetchedDocument(vttName, "v", "h1", DocumentOrigin.CLAUDE)),
            driveReceipts = listOf(DriveReceipt(destination, vttName, "v", "h1")),
        )
        val visible = listOf(DriveFile("mp3", "Note-$name.mp3", 5))
        val merged = AssistantFetch.withFetchedEntries(visible, local, destination)
        assertEquals(listOf("Note-$name.mp3", vttName), merged.map { it.name })
        assertEquals(visible, AssistantFetch.withFetchedEntries(visible, local, DriveDestination("synthetic@example.invalid", "autre")))
        val alreadyThere = visible + DriveFile("v", vttName, 3)
        assertEquals(alreadyThere, AssistantFetch.withFetchedEntries(alreadyThere, local, destination))
    }

    private fun items(vtt: FetchAction, md: FetchAction) = listOf(FetchPlanItem(FileKind.VTT, vtt, null), FetchPlanItem(FileKind.MD, md, null))
    private val nothing = FetchOutcome(emptyList(), emptyList(), emptyList())
    private fun fetched(vararg kinds: FileKind) = FetchOutcome(kinds.map { FetchedFile(it, "x.${it.ext}", "id", "h") }, emptyList(), emptyList())

    @Test fun summaryNamesWhatWasCopied() {
        assertEquals("Transcription et synthèse copiées depuis Drive.", AssistantFetch.summary(items(FetchAction.DOWNLOAD, FetchAction.DOWNLOAD), fetched(FileKind.VTT, FileKind.MD)))
        assertEquals("Synthèse copiée depuis Drive.", AssistantFetch.summary(items(FetchAction.SKIP_LOCAL, FetchAction.DOWNLOAD), fetched(FileKind.MD)))
        assertEquals("Transcription copiée depuis Drive.", AssistantFetch.summary(items(FetchAction.DOWNLOAD, FetchAction.MISSING), fetched(FileKind.VTT)))
    }

    @Test fun summaryGivesTheReasonOfAnInvalidVttAndStillReportsTheMd() {
        val rejected = FetchRejection(FileKind.VTT, DriveFile("v", vttName, 3), "En-tête WEBVTT absent.")
        val outcome = FetchOutcome(listOf(FetchedFile(FileKind.MD, mdName, "m", "h")), listOf(rejected), emptyList())
        assertEquals("Synthèse copiée depuis Drive. La transcription de l'assistant est invalide : En-tête WEBVTT absent. Elle n'a pas été copiée.",
            AssistantFetch.summary(items(FetchAction.DOWNLOAD, FetchAction.DOWNLOAD), outcome))
    }

    @Test fun summaryReportsFailuresAndNeverFileContent() {
        val outcome = FetchOutcome(emptyList(), emptyList(), listOf("$mdName : Drive a répondu 403 : Interdit"))
        assertEquals("Récupération impossible : $mdName : Drive a répondu 403 : Interdit",
            AssistantFetch.summary(items(FetchAction.MISSING, FetchAction.DOWNLOAD), outcome))
    }

    @Test fun summaryExplainsWhyNothingWasCopied() {
        assertEquals("Aucun fichier de l'assistant sur Drive pour l'instant.", AssistantFetch.summary(items(FetchAction.MISSING, FetchAction.MISSING), nothing))
        assertEquals("La transcription et la synthèse sont déjà sur le téléphone.", AssistantFetch.summary(items(FetchAction.SKIP_LOCAL, FetchAction.SKIP_LOCAL), nothing))
        assertEquals("Plusieurs fichiers portent le même nom dans le dossier Drive.", AssistantFetch.summary(items(FetchAction.CONFLICT, FetchAction.MISSING), nothing))
        assertEquals("Un fichier de l'assistant est un Google Document converti. Demande-lui de le déposer en texte, sans conversion.",
            AssistantFetch.summary(items(FetchAction.MISSING, FetchAction.UNSUPPORTED), nothing))
        assertEquals("Un fichier de l'assistant est encore vide.", AssistantFetch.summary(items(FetchAction.EMPTY, FetchAction.MISSING), nothing))
        assertEquals("Aucun nouveau fichier à copier.", AssistantFetch.summary(items(FetchAction.UNCHANGED, FetchAction.SKIP_LOCAL), nothing))
    }
}
