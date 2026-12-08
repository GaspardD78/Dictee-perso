package top.supergeoff.dictee

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class AssistantFetchJobTest {
    @get:Rule val tmp = TemporaryFolder()
    private val name = "20260101120000"
    private val vttName = "Note-$name.vtt"
    private val mdName = "Note-$name.md"
    private val validVtt = "WEBVTT\n\n00:00:00.000 --> 00:00:02.000\n<v A>Bonjour\n"
    private val md = "# Résumé\nSynthétique.\n"
    private val recording = Recording(name, RecordType.NOTE, 480_000, false,
        mapOf(FileKind.MP3 to PhoneFile("Note-$name.mp3", 480_000)), DisplayState.Recovered)
    private fun ok(body: String) = HttpResponse(200, body, emptyMap())
    private fun item(kind: FileKind, id: String, n: String) =
        FetchPlanItem(kind, FetchAction.DOWNLOAD, DriveFile(id, n, 10, "text/plain", "md5"))
    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private class Setup(val store: MemoryStore, val log: ListLog)
    private fun run(http: FakeHttp, store: MemoryStore = MemoryStore(), items: List<FetchPlanItem>): Pair<FetchOutcome, Setup> {
        val log = ListLog()
        val job = AssistantFetchJob(DriveClient(http, FakeTokens("t")), store, log, tmp.newFolder())
        return job.run(recording, items) to Setup(store, log)
    }

    @Test fun validVttAndMdAreWrittenAndHashed() {
        val http = FakeHttp(ok(validVtt), ok(md))
        val (outcome, s) = run(http, items = listOf(item(FileKind.VTT, "v", vttName), item(FileKind.MD, "m", mdName)))
        assertArrayEquals(validVtt.toByteArray(), s.store.files[vttName])
        assertArrayEquals(md.toByteArray(), s.store.files[mdName])
        assertEquals(listOf(FetchedFile(FileKind.VTT, vttName, "v", sha(validVtt)), FetchedFile(FileKind.MD, mdName, "m", sha(md), subject = "Résumé")), outcome.fetched)
        assertTrue(outcome.rejected.isEmpty() && outcome.failures.isEmpty())
        assertTrue(http.requests[0].url.contains("alt=media"))
    }

    @Test fun anInvalidVttIsNotWrittenButTheMdIsStillFetched() {
        val http = FakeHttp(ok("pas du webvtt"), ok(md))
        val (outcome, s) = run(http, items = listOf(item(FileKind.VTT, "v", vttName), item(FileKind.MD, "m", mdName)))
        assertFalse(vttName in s.store.files)
        assertTrue(mdName in s.store.files)
        assertEquals(1, outcome.rejected.size)
        assertEquals(FileKind.VTT, outcome.rejected.single().kind)
        assertEquals("En-tête WEBVTT absent.", outcome.rejected.single().reason)
        assertEquals(listOf(mdName), outcome.fetched.map { it.fileName })
        assertTrue(s.log.lines.any { it.startsWith("ASSISTANT erreur : ") && it.contains(vttName) && it.contains("En-tête WEBVTT absent.") })
    }

    @Test fun aVttWithBrokenTimingIsRejectedWithTheValidatorReason() {
        val bad = "WEBVTT\n\n00:00:05.000 --> 00:00:01.000\n<v A>Non\n"
        val (outcome, s) = run(FakeHttp(ok(bad)), items = listOf(item(FileKind.VTT, "v", vttName)))
        assertTrue(s.store.files.isEmpty())
        assertEquals("Horodatage de fin avant le début.", outcome.rejected.single().reason)
    }

    @Test fun aVttWithReplacementCharactersIsRejectedAsInvalidUtf8() {
        val (outcome, s) = run(FakeHttp(ok(validVtt.replace("Bonjour", "Bon�jour"))), items = listOf(item(FileKind.VTT, "v", vttName)))
        assertTrue(s.store.files.isEmpty())
        assertEquals("Le VTT n'est pas de l'UTF-8 valide.", outcome.rejected.single().reason)
    }

    @Test fun anExistingLocalFileIsNeverReplacedEvenIfItAppearedAfterThePlan() {
        val store = MemoryStore().also { it.files[vttName] = "local".toByteArray() }
        val (outcome, s) = run(FakeHttp(ok(validVtt)), store, listOf(item(FileKind.VTT, "v", vttName)))
        assertArrayEquals("local".toByteArray(), s.store.files[vttName])
        assertTrue(outcome.fetched.isEmpty() && outcome.rejected.isEmpty())
    }

    @Test fun aDownloadErrorIsReportedAndTheOtherFileIsStillProcessed() {
        val http = FakeHttp(HttpResponse(403, """{"error":{"message":"Interdit"}}""", emptyMap()), ok(md))
        val (outcome, s) = run(http, items = listOf(item(FileKind.VTT, "v", vttName), item(FileKind.MD, "m", mdName)))
        assertEquals(1, outcome.failures.size)
        assertTrue(outcome.failures.single().contains("403"))
        assertTrue(mdName in s.store.files)
    }

    @Test fun anOversizedFileIsRejected() {
        val big = "WEBVTT\n" + "x".repeat(AssistantFetchJob.MAX_VTT_BYTES)
        val (outcome, s) = run(FakeHttp(ok(big)), items = listOf(item(FileKind.VTT, "v", vttName)))
        assertTrue(s.store.files.isEmpty())
        assertEquals("Fichier trop volumineux.", outcome.rejected.single().reason)
    }

    @Test fun aWriteFailureIsReportedAndNothingIsClaimedAsFetched() {
        val (outcome, s) = run(FakeHttp(ok(md)), MemoryStore(failWrites = true), listOf(item(FileKind.MD, "m", mdName)))
        assertTrue(outcome.fetched.isEmpty())
        assertEquals(1, outcome.failures.size)
        assertTrue(s.log.lines.any { it.startsWith("ASSISTANT erreur : ") })
    }

    @Test fun theJournalNeverContainsFileContent() {
        val (_, s) = run(FakeHttp(ok(validVtt), ok(md)), items = listOf(item(FileKind.VTT, "v", vttName), item(FileKind.MD, "m", mdName)))
        assertTrue(s.log.lines.none { it.contains("Bonjour") || it.contains("Synthétique") })
        assertTrue(s.log.lines.any { it.contains(vttName) })
    }

    @Test fun onlyDownloadItemsAreProcessed() {
        val http = FakeHttp()
        val (outcome, _) = run(http, items = listOf(FetchPlanItem(FileKind.VTT, FetchAction.SKIP_LOCAL, null), FetchPlanItem(FileKind.MD, FetchAction.MISSING, null)))
        assertTrue(http.requests.isEmpty())
        assertTrue(outcome.fetched.isEmpty())
    }

    @Test fun applyingTheOutcomeRecordsDocumentsReceiptsAndClosesTheWaitWhenBothArrive() {
        val destination = DriveDestination("synthetic@example.invalid", "folder1")
        val request = AssistantRequest(name, Assistant.CLAUDE, 1L)
        val before = LocalState(assistantIssues = listOf(AssistantIssue(name, "v", "old", "VTT invalide"))).withAssistantRequest(request)
        val outcome = FetchOutcome(
            listOf(FetchedFile(FileKind.VTT, vttName, "v", "h1"), FetchedFile(FileKind.MD, mdName, "m", "h2")), emptyList(), emptyList())
        val after = AssistantFetch.apply(before, recording, request, outcome, destination)
        assertEquals(listOf(FetchedDocument(vttName, "v", "h1", DocumentOrigin.CLAUDE), FetchedDocument(mdName, "m", "h2", DocumentOrigin.CLAUDE)),
            after.fetchedDocuments)
        assertEquals(listOf(DriveReceipt(destination, vttName, "v", "h1"), DriveReceipt(destination, mdName, "m", "h2")), after.driveReceipts)
        assertTrue(after.assistantIssues.isEmpty())
        assertTrue(after.assistantRequests.isEmpty())
    }

    @Test fun theWaitStaysOpenWhenOnlyOneDocumentArrived() {
        val destination = DriveDestination("synthetic@example.invalid", "folder1")
        val request = AssistantRequest(name, Assistant.GEMINI, 1L)
        val outcome = FetchOutcome(listOf(FetchedFile(FileKind.MD, mdName, "m", "h2")), emptyList(), emptyList())
        val after = AssistantFetch.apply(LocalState().withAssistantRequest(request), recording, request, outcome, destination)
        assertEquals(listOf(request), after.assistantRequests)
        assertEquals(DocumentOrigin.GEMINI, after.fetchedDocuments.single().origin)
    }

    @Test fun withoutAWaitTheOriginIsExternal() {
        val destination = DriveDestination("synthetic@example.invalid", "folder1")
        val outcome = FetchOutcome(listOf(FetchedFile(FileKind.VTT, vttName, "v", "h1")), emptyList(), emptyList())
        val after = AssistantFetch.apply(LocalState(), recording, null, outcome, destination)
        assertEquals(DocumentOrigin.EXTERNAL, after.fetchedDocuments.single().origin)
    }

    @Test fun aRejectionIsStoredAsAnIssueAndReplacesTheOneOfTheSameFile() {
        val destination = DriveDestination("synthetic@example.invalid", "folder1")
        val rejected = FetchRejection(FileKind.VTT, DriveFile("v", vttName, 10, "text/plain", "new"), "En-tête WEBVTT absent.")
        val before = LocalState(assistantIssues = listOf(AssistantIssue(name, "v", "old", "ancienne raison")))
        val after = AssistantFetch.apply(before, recording, null, FetchOutcome(emptyList(), listOf(rejected), emptyList()), destination)
        assertEquals(listOf(AssistantIssue(name, "v", "new", "En-tête WEBVTT absent.")), after.assistantIssues)
    }

    @Test fun refetchingTheSameFileNameReplacesItsFetchedDocumentAndReceipt() {
        val destination = DriveDestination("synthetic@example.invalid", "folder1")
        val first = AssistantFetch.apply(LocalState(), recording, null,
            FetchOutcome(listOf(FetchedFile(FileKind.MD, mdName, "m", "h1")), emptyList(), emptyList()), destination)
        val second = AssistantFetch.apply(first, recording, null,
            FetchOutcome(listOf(FetchedFile(FileKind.MD, mdName, "m2", "h2")), emptyList(), emptyList()), destination)
        assertEquals(listOf(FetchedDocument(mdName, "m2", "h2", DocumentOrigin.EXTERNAL)), second.fetchedDocuments)
        assertEquals(listOf(DriveReceipt(destination, mdName, "m2", "h2")), second.driveReceipts)
    }
}
