package top.supergeoff.dictee

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Refus 403 « l'app n'a pas accès à ce fichier » : définitif pour le fichier, sans doublon dans Drive. */
class SendJobAccessTest {
    @get:Rule val tmp = TemporaryFolder()
    private val destination = DriveDestination("test@example.invalid", "F1")
    private val folder = DriveFolder("F1", "Dictée")
    private val n = "20261220150155"
    private val vtt = "Note-$n.vtt"
    private val md = "Note-$n.md"
    private val fetchedHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val denied = HttpResponse(403, """{"error":{"code":403,"message":"The user has not granted the app 42 write access to the file V1.","errors":[{"reason":"appNotAuthorizedToFile"}]}}""", emptyMap())
    private fun ok(body: String) = HttpResponse(200, body, emptyMap())
    private fun listing(vararg files: String) = ok("""{"files":[${files.joinToString(",") { """{"id":"${it.substringBefore(':')}","name":"${it.substringAfter(':')}","size":"3"}""" }}]}""")
    private fun recording(store: MemoryStore): Recording {
        store.files[vtt] = "abd".toByteArray(); store.files[md] = "abd".toByteArray()
        return Recording(n, RecordType.NOTE, 3, false, mapOf(FileKind.VTT to PhoneFile(vtt, 3), FileKind.MD to PhoneFile(md, 3)), DisplayState.Recovered)
    }
    private val receipts = listOf(DriveReceipt(destination, vtt, "V1", fetchedHash), DriveReceipt(destination, md, "M1", fetchedHash))

    private fun run(http: FakeHttp, store: MemoryStore, log: ListLog, results: MutableList<SendResult> = mutableListOf(), merge: (List<DriveFile>) -> List<DriveFile> = { it }) =
        runBlocking {
            SendJob(DriveClient(http, FakeTokens("t")), store, log, tmp.root).run(
                folder, listOf(recording(store)), DriveSendChoice.DOCUMENTS_ONLY, destination, receipts, { _, _ -> }, { results += it },
                beforeUpdate = { _, _ -> }, mergeListing = merge,
            )
        }

    @Test fun `un 403 de fichier refuse est classe sans nouvel essai et passe au fichier suivant`() {
        val http = FakeHttp(listing("V1:$vtt", "M1:$md"), denied, denied)
        val log = ListLog(); val results = mutableListOf<SendResult>()
        val outcome = run(http, MemoryStore(), log, results)
        assertTrue(outcome is SendOutcome.Done)
        assertEquals(listOf(SendResult.AccessDenied(n, md, receipts[1]), SendResult.AccessDenied(n, vtt, receipts[0])).sortedBy { it.fileName }, outcome.results.sortedBy { it.fileName })
        assertEquals(results, outcome.results)
        assertEquals(listOf("GET", "PATCH", "PATCH"), http.requests.map { it.method })
    }

    @Test fun `une seule ligne au journal par fichier refuse`() {
        val http = FakeHttp(listing("V1:$vtt", "M1:$md"), denied, denied)
        val log = ListLog()
        run(http, MemoryStore(), log)
        assertEquals(2, log.lines.size)
        assertTrue(log.lines.all { it.contains("accès Drive à accorder") && !it.contains("403") && !it.contains("42") })
    }

    @Test fun `un refus ne cree jamais de fichier du meme nom`() {
        val http = FakeHttp(listing("V1:$vtt", "M1:$md"), denied, denied)
        run(http, MemoryStore(), ListLog())
        assertFalse(http.requests.any { it.method == "POST" })
    }

    @Test fun `un fichier de l'assistant invisible avec drive file est mis a jour par son identifiant, pas recree`() {
        val store = MemoryStore()
        val http = FakeHttp(listing(), denied, denied)
        val fetched = { visible: List<DriveFile> -> visible + DriveFile("V1", vtt, 0L) + DriveFile("M1", md, 0L) }
        run(http, store, ListLog(), merge = fetched)
        assertEquals(listOf("GET", "PATCH", "PATCH"), http.requests.map { it.method })
        assertTrue(http.requests.drop(1).all { it.url.contains("/files/V1") || it.url.contains("/files/M1") })
    }

    @Test fun `un autre 403 reste une erreur d'envoi ordinaire`() {
        val other = HttpResponse(403, """{"error":{"message":"Rate Limit Exceeded","errors":[{"reason":"rateLimitExceeded"}]}}""", emptyMap())
        val outcome = run(FakeHttp(listing("V1:$vtt", "M1:$md"), other, other), MemoryStore(), ListLog())
        assertTrue(outcome.results.all { it is SendResult.Failed })
    }

    @Test fun `le refus est garde comme etat visible de l'etape d'envoi`() {
        val outcome = SendOutcome.Done(listOf(SendResult.AccessDenied(n, vtt, null), SendResult.Sent(n, md)))
        val state = applySendOutcome(LocalState(), outcome)
        assertEquals(DriveAccess.STATUS, state.errors[n]?.get(Step.SEND))
        val cleared = applySendOutcome(state, SendOutcome.Done(listOf(SendResult.Sent(n, vtt), SendResult.Sent(n, md))))
        assertEquals(null, cleared.errors[n]?.get(Step.SEND))
    }

    @Test fun `l'envoi groupé laisse de côté un enregistrement refusé, l'envoi explicite le reprend`() {
        val store = MemoryStore(); val r = recording(store)
        val local = LocalState(driveEnabled = true, driveAccount = destination.account, chosenFolderId = destination.folderId,
            driveReceipts = receipts, errors = mapOf(n to mapOf(Step.SEND to DriveAccess.STATUS)))
        val entries = listOf(DriveFile("V1", vtt, 3), DriveFile("M1", md, 3))
        val drive = DriveListing(entries.associate { it.name to it.size }, entries)
        val hashes = mapOf(vtt to "other", md to "other")
        assertEquals(emptyList<Recording>(), Recordings.toSendCurrent(listOf(r), drive, local, hashes))
        val withoutDenial = local.copy(errors = emptyMap())
        assertEquals(listOf(r), Recordings.toSendCurrent(listOf(r), drive, withoutDenial, hashes))
        val request = DriveSendRequest(listOf(n), DriveSendChoice.DOCUMENTS_ONLY)
        assertEquals(listOf(r), DriveSync.dialogSummary(listOf(r), drive, local, hashes, request, DriveSendChoice.DOCUMENTS_ONLY).sendable)
    }

    @Test fun `le droit complet n'est demande que pour un document d'assistant a mettre a jour`() {
        val store = MemoryStore(); val r = recording(store)
        val entries = listOf(DriveFile("V1", vtt, 3), DriveFile("M1", md, 3))
        val hashes = mapOf(vtt to "changed", md to fetchedHash)
        val fetched = listOf(FetchedDocument(vtt, "V1", fetchedHash, DocumentOrigin.CLAUDE), FetchedDocument(md, "M1", fetchedHash, DocumentOrigin.CLAUDE))
        val local = LocalState(driveReceipts = receipts, fetchedDocuments = fetched)
        fun needs(l: LocalState, h: Map<String, String>, choice: DriveSendChoice = DriveSendChoice.DOCUMENTS_ONLY) =
            DriveSync.needsFullAccess(listOf(r), choice, destination, entries, h, l)
        assertTrue(needs(local, hashes))                                            // VTT retouché après la récupération
        assertFalse(needs(local, mapOf(vtt to fetchedHash, md to fetchedHash)))     // rien à écrire
        assertFalse(needs(local.copy(fetchedDocuments = emptyList()), hashes))      // fichier créé par l'app
        assertFalse(needs(local, hashes, DriveSendChoice.MP3_ONLY))                 // l'envoi du MP3 n'écrit aucun document
        val denied = local.copy(errors = mapOf(n to mapOf(Step.SEND to DriveAccess.STATUS)))
        assertTrue(needs(denied, mapOf(vtt to fetchedHash, md to fetchedHash)))     // relance après un refus
    }
}
