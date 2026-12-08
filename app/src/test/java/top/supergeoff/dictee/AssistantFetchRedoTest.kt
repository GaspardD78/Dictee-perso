package top.supergeoff.dictee

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** « Refaire la synthèse » : l'ancien MD reste sur le téléphone ; seul un fichier Drive absent de l'instantané le remplace. */
class AssistantFetchRedoTest {
    @get:Rule val tmp = TemporaryFolder()
    private val name = "20260101120000"
    private val vttName = "Note-$name.vtt"
    private val mdName = "Note-$name.md"
    private val recording = Recording(
        name, RecordType.NOTE, 480_000, false,
        mapOf(FileKind.MP3 to PhoneFile("Note-$name.mp3", 480_000), FileKind.VTT to PhoneFile(vttName, 10), FileKind.MD to PhoneFile(mdName, 10)),
        DisplayState.Recovered,
    )
    private fun file(id: String, n: String = mdName, md5: String = "m-$id", size: Long = 10, mime: String = "text/markdown") = DriveFile(id, n, size, mime, md5)
    private val snapshot = listOf(DriveFileRef("old", "m-old"))
    private fun request(refs: List<DriveFileRef>? = snapshot) = AssistantRequest(name, Assistant.CLAUDE, 1L, replaceMd = refs)
    private fun plan(remote: List<DriveFile>, request: AssistantRequest? = request(), issues: List<AssistantIssue> = emptyList()) =
        AssistantFetch.plan(recording, remote, issues, request).associateBy { it.kind }

    @Test fun anOrdinaryRequestNeverReplacesTheLocalMd() {
        val p = plan(listOf(file("new")), request = request(refs = null))
        assertEquals(FetchAction.SKIP_LOCAL, p.getValue(FileKind.MD).action)
        assertFalse(p.getValue(FileKind.MD).replace)
    }

    @Test fun onlyAFileAbsentFromTheSnapshotIsAcceptedAndReplacesTheMd() {
        assertEquals(FetchAction.MISSING, plan(listOf(file("old"))).getValue(FileKind.MD).action)
        val p = plan(listOf(file("old"), file("new"))).getValue(FileKind.MD)
        assertEquals(FetchAction.DOWNLOAD, p.action)
        assertEquals("new", p.file?.id)
        assertTrue(p.replace)
    }

    @Test fun theSameIdWithAnotherChecksumCountsAsANewFile() {
        val p = plan(listOf(file("old", md5 = "changed"))).getValue(FileKind.MD)
        assertEquals(FetchAction.DOWNLOAD, p.action)
    }

    @Test fun twoNewHomonymsAreAConflict() {
        assertEquals(FetchAction.CONFLICT, plan(listOf(file("n1"), file("n2"))).getValue(FileKind.MD).action)
    }

    @Test fun theVttIsNeverTouchedByARedo() {
        assertEquals(FetchAction.SKIP_LOCAL, plan(listOf(file("v", vttName), file("new"))).getValue(FileKind.VTT).action)
    }

    @Test fun anEmptyOrConvertedNewFileIsHandledLikeAnyOtherFile() {
        assertEquals(FetchAction.EMPTY, plan(listOf(file("new", size = 0))).getValue(FileKind.MD).action)
        assertEquals(FetchAction.UNSUPPORTED, plan(listOf(file("new", mime = "application/vnd.google-apps.document"))).getValue(FileKind.MD).action)
    }

    @Test fun theJobMovesTheOldMdAsideAndWritesTheNewOne() {
        val store = MemoryStore().apply { files[mdName] = "ancien".toByteArray() }
        val log = ListLog()
        val job = AssistantFetchJob(DriveClient(FakeHttp(HttpResponse(200, "# Nouveau titre\nTexte.", emptyMap())), FakeTokens("t")), store, log, tmp.newFolder())
        val items = AssistantFetch.plan(recording, listOf(file("new")), emptyList(), request())
        val outcome = job.run(recording, items)
        assertArrayEquals("# Nouveau titre\nTexte.".toByteArray(), store.files[mdName])
        assertEquals(listOf(mdName), outcome.fetched.map { it.fileName })
        assertTrue(log.lines.none { it.contains("rien n'est remplacé") })
    }

    @Test fun theRequestEndsWhenTheNewMdArrivesEvenThoughTheVttWasNotFetched() {
        val local = LocalState(driveEnabled = true).withAssistantRequest(request())
        val outcome = FetchOutcome(listOf(FetchedFile(FileKind.MD, mdName, "new", "sha")), emptyList(), emptyList())
        val after = AssistantFetch.apply(local, recording, request(), outcome, DriveDestination("account", "folder"))
        assertTrue(after.assistantRequests.isEmpty())
        assertEquals(listOf(FetchedDocument(mdName, "new", "sha", DocumentOrigin.CLAUDE)), after.fetchedDocuments)
    }

    @Test fun aRedoStaysOpenWithoutANewMd() {
        val local = LocalState(driveEnabled = true).withAssistantRequest(request())
        val after = AssistantFetch.apply(local, recording, request(), FetchOutcome(emptyList(), emptyList(), emptyList()), DriveDestination("account", "folder"))
        assertEquals(1, after.assistantRequests.size)
    }

    @Test fun theSnapshotIsTakenFromTheMdFilesOnDrive() {
        val refs = AssistantFetch.snapshotOf(recording, listOf(file("a", md5 = "ma"), file("b", vttName), file("c", "Note-other.md")))
        assertEquals(listOf(DriveFileRef("a", "ma")), refs)
    }
}
