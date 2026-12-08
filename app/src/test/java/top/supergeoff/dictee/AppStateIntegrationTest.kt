package top.supergeoff.dictee

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class AppStateIntegrationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val name = "20260101120000"
    private val stream = javaClass.getResource("/stream.bin")!!.readBytes()

    private fun file() = File(tmp.root, "state.json")
    private fun u32(v: Long) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun link() = FakeLink { cmd, _ ->
        if (cmd == Cmd.FILE) {
            reply(Cmd.FILE, byteArrayOf(0) + u32(stream.size.toLong()))
            audio(stream)
            reply(Cmd.FILE, byteArrayOf(2))
        }
    }

    @Test fun receiptPersistsOnlyForCapturedDestinationAfterSettingsChange() = runBlocking {
        val repo = LocalStateRepository(LocalStateStore(file()))
        val old = DriveDestination("ancien@example.invalid", "ancien")
        val new = DriveDestination("nouveau@example.invalid", "nouveau")
        repo.updateDurably { it.copy(driveAccount = old.account, chosenFolderId = old.folderId) }
        val receipt = DriveReceipt(old, "Note-$name.vtt", "id", "hash")
        repo.updateDurably { it.copy(driveAccount = new.account, chosenFolderId = new.folderId) }
        repo.updateDurably { it.withDriveReceipt(receipt) }
        val saved = LocalStateStore(file()).load()
        assertEquals(new.account, saved.driveAccount)
        assertEquals(new.folderId, saved.chosenFolderId)
        assertEquals(listOf(receipt), saved.driveReceipts)
        assertTrue(saved.driveReceipts.none { it.destination == new })
    }

    @Test fun failedReceiptWriteDoesNotPublishProof() = runBlocking {
        val repo = LocalStateRepository(LocalStateStore(file(), rename = { _, _ -> false }))
        val receipt = DriveReceipt(DriveDestination("account@example.invalid", "folder"), "Note-$name.vtt", "id", "hash")
        try {
            repo.updateDurably { it.withDriveReceipt(receipt) }
            fail("l'écriture doit échouer")
        } catch (_: Exception) { }
        assertTrue(repo.state.value!!.driveReceipts.isEmpty())
        assertTrue(LocalStateStore(file()).load().driveReceipts.isEmpty())
    }

    @Test fun failedDocumentReadDropsPreviousHashInsteadOfProvingCurrentContent() {
        val fileName = "Note-$name.vtt"
        val files = listOf(PhoneFile(fileName, 4), PhoneFile("Note-$name.mp3", 4))
        var failures = 0
        val hashes = readDocumentHashes(files, { throw java.io.IOException("unreadable") }, { failures++ })
        assertEquals(1, failures)
        assertTrue(hashes.isEmpty())
        val destination = DriveDestination("account", "folder")
        val remote = listOf(DriveFile("id", fileName, 4))
        val receipt = DriveReceipt(destination, fileName, "id", "old-hash")
        assertEquals(DriveWriteAction.UPDATE, DriveSync.action(fileName, FileKind.VTT, hashes[fileName], destination, remote, listOf(receipt)))
    }

    @Test fun phoneSnapshotDoesNotExposeHashesAfterFailureOrFolderChange() {
        val snapshot = PhoneSnapshot(ok = true, documentHashes = mapOf("Note-20260101120000.vtt" to "hash"), folderUri = "folder")
        assertEquals(1, snapshot.hashesFor("folder").size)
        assertTrue(snapshot.copy(ok = false).hashesFor("folder").isEmpty())
        assertTrue(snapshot.hashesFor("other").isEmpty())
    }





    @Test
    fun `un echec de protection avant recuperation interdit toute ecriture du mp3`() = runBlocking {
        val repo = LocalStateRepository(LocalStateStore(file(), rename = { _, _ -> false }))
        val safety = RecoverySafety(repo)
        val phone = MemoryStore()
        val link = link()
        try {
            safety.withTransferLock {
                RecoveryJob(V05Session(link, {}), phone, tmp.newFolder(), ListLog())
                    .run(listOf(ListItem.Entry(name, stream.size.toLong(), 0)), { _, _ -> },
                        { safety.finish(it) }, { safety.begin(it.name) })
            }
            fail("la protection doit échouer")
        } catch (_: RecoveryGuardException) { }
        assertTrue(phone.files.isEmpty())
        assertTrue(link.sentPayloads(Cmd.FILE).isEmpty())
    }


    @Test
    fun `la construction ne bloque pas le chargement et les operations attendent l'etat reel`() = runBlocking {
        LocalStateStore(file()).save(LocalState(deviceName = "persisté", theme = ThemeChoice.DARK))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val repoRef = AtomicReference<LocalStateRepository>()
        val thread = Thread {
            repoRef.set(LocalStateRepository(LocalStateStore(file()), load = {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
                LocalStateStore(file()).load()
            }))
            returned.countDown()
        }
        thread.start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(returned.await(1, TimeUnit.SECONDS))
            val repo = repoRef.get()
            assertNull(repo.state.value)

            val change = repo.update { it.copy(deviceName = it.deviceName + " modifié") }
            val operation = async(start = CoroutineStart.UNDISPATCHED) { repo.awaitInitialized() }
            assertFalse(change.isCompleted)
            assertFalse(operation.isCompleted)
            release.countDown()
            val loaded = withTimeout(5000) { operation.await() }
            assertTrue(loaded.deviceName == "persisté" || loaded.deviceName == "persisté modifié")
            assertEquals(ThemeChoice.DARK, loaded.theme)
            val changed = withTimeout(5000) { change.await().getOrThrow() }
            assertEquals("persisté modifié", changed.deviceName)
            assertEquals(ThemeChoice.DARK, changed.theme)
            assertEquals(changed, LocalStateStore(file()).load())
        } finally { release.countDown(); thread.join(5000) }
    }

    @Test
    fun `une ecriture anterieure a la reprise ne se rejoue pas apres succes`() = runBlocking {
        val store = LocalStateStore(file())
        val original = LocalState(deviceName = "sauvegardé")
        store.save(original)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val repo = LocalStateRepository(store, load = {
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                throw SecurityException("refus")
            }
            store.load()
        })
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val transformCalls = AtomicInteger()
            val pending = repo.update { transformCalls.incrementAndGet(); it.copy(deviceName = "périmé") }
            release.countDown()
            withTimeout(5000) { repo.initialization.first { it is LocalStateInitialization.Failed } }
            assertTrue(repo.retryInitialization())
            assertEquals(original, withTimeout(5000) { repo.awaitInitialized() })
            assertTrue(withTimeout(5000) { pending.await() }.isFailure)
            assertEquals(0, transformCalls.get())
            assertEquals(original, store.load())
        } finally { release.countDown() }
    }

    @Test
    fun `la reprise reussie rafraichit apres la fin retardee du premier echec`() = runBlocking {
        val store = LocalStateStore(file())
        val original = LocalState(deviceName = "persisté")
        store.save(original)
        val firstEntered = CountDownLatch(1)
        val failFirst = CountDownLatch(1)
        val loads = AtomicInteger()
        val repo = LocalStateRepository(store, load = {
            if (loads.incrementAndGet() == 1) {
                firstEntered.countDown()
                check(failFirst.await(10, TimeUnit.SECONDS))
                throw SecurityException("refus")
            }
            store.load()
        })
        val coordinator = RefreshCoordinator {}
        val oldFailed = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        val reads = mutableListOf<String>()
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching {
                coordinator.run(waitForCurrent = false) {
                    try { repo.awaitInitialized(); reads += "ancien" }
                    catch (e: SecurityException) {
                        oldFailed.complete(Unit)
                        releaseOld.await()
                        throw e
                    }
                }
            }
        }
        try {
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
            failFirst.countDown()
            withTimeout(5000) { oldFailed.await() }
            assertTrue(repo.retryInitialization())
            assertEquals(original, withTimeout(5000) { repo.awaitInitialized() })
            val retry = async(start = CoroutineStart.UNDISPATCHED) {
                refreshAfterInitializationRetry(repo, { true }, coordinator) {
                    repo.awaitInitialized()
                    reads += listOf("téléphone", "Drive", "boîtier")
                }
            }
            assertFalse(retry.isCompleted)
            assertTrue(reads.isEmpty())
            releaseOld.complete(Unit)
            assertTrue(withTimeout(5000) { old.await() }.isFailure)
            withTimeout(5000) { retry.await() }
            assertEquals(listOf("téléphone", "Drive", "boîtier"), reads)
            assertEquals(original, store.load())
        } finally { failFirst.countDown(); releaseOld.complete(Unit) }
    }

    @Test
    fun `une reprise differee ne relit pas le boitier apres passage en arriere plan`() = runBlocking {
        val store = LocalStateStore(file())
        val original = LocalState(deviceName = "persisté")
        store.save(original)
        val loads = AtomicInteger()
        val repo = LocalStateRepository(store, load = {
            if (loads.incrementAndGet() == 1) throw SecurityException("refus")
            store.load()
        })
        withTimeout(5000) { repo.initialization.first { it is LocalStateInitialization.Failed } }
        val coordinator = RefreshCoordinator {}
        val lifecycle = ForegroundBoxGate()
        lifecycle.onForeground()
        val releaseOld = CompletableDeferred<Unit>()
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.run(false) { releaseOld.await() }
        }
        assertTrue(repo.retryInitialization())
        assertEquals(original, withTimeout(5000) { repo.awaitInitialized() })
        val reads = mutableListOf<String>()
        val refresh: suspend () -> Unit = {
            reads += "téléphone"
            reads += "Drive"
            lifecycle.withForeground { reads += "boîtier" }
        }
        val retry = async(start = CoroutineStart.UNDISPATCHED) {
            refreshAfterInitializationRetry(repo, { lifecycle.isForeground }, coordinator, refresh)
        }
        assertFalse(retry.isCompleted)
        lifecycle.onBackground()
        var closed = false
        lifecycle.closeIfBackground { closed = true }
        assertTrue(closed)
        releaseOld.complete(Unit)
        withTimeout(5000) { old.await(); retry.await() }
        assertTrue(reads.isEmpty())
        lifecycle.onForeground()
        refreshWhenForeground(coordinator, { lifecycle.isForeground }, refresh)
        assertEquals(listOf("téléphone", "Drive", "boîtier"), reads)
    }
    @Test
    fun `la fermeture ne depend pas de la sauvegarde apres la lecture bluetooth`() = runBlocking {
        val address = "AA:BB:CC:DD:EE:FF"
        val entry = ListItem.Entry(name, 123, 0)
        LocalStateStore(file()).save(LocalState(deviceAddress = address))
        val enteredSave = CountDownLatch(1)
        val releaseSave = CountDownLatch(1)
        val store = LocalStateStore(file(), rename = { from, to ->
            enteredSave.countDown()
            check(releaseSave.await(30, TimeUnit.SECONDS))
            from.renameTo(to)
        })
        val repository = LocalStateRepository(store)
        repository.awaitInitialized()
        val gate = ForegroundBoxGate()
        gate.onForeground()
        val events = mutableListOf<String>()
        val list: suspend (String) -> Result<List<ListItem.Entry>> = { actual ->
            assertEquals(address, actual)
            events += "lecture bluetooth terminée"
            Result.success(listOf(entry))
        }
        val read = async(start = CoroutineStart.UNDISPATCHED) {
            readBoxListForForeground(gate, repository, { false }, list)
        }
        try {
            assertTrue(kotlinx.coroutines.withContext(Dispatchers.IO) { enteredSave.await(5, TimeUnit.SECONDS) })
            assertFalse(read.isCompleted)
            gate.onBackground()
            val close = async(start = CoroutineStart.UNDISPATCHED) {
                gate.closeIfBackground { events += "liaison fermée" }
            }
            withTimeout(5000) { close.await() }
            assertFalse(read.isCompleted)
            assertEquals(listOf("lecture bluetooth terminée", "liaison fermée"), events)

            assertTrue(withTimeout(5000) { readBoxListForForeground(gate, repository, { false }, list) })
            assertEquals(listOf("lecture bluetooth terminée", "liaison fermée"), events)
            releaseSave.countDown()
            assertTrue(withTimeout(5000) { read.await() })
            assertEquals(listOf(entry), LocalStateStore(file()).load().boxList)

            gate.onForeground()
            assertTrue(withTimeout(5000) { readBoxListForForeground(gate, repository, { false }, list) })
            assertEquals(listOf("lecture bluetooth terminée", "liaison fermée", "lecture bluetooth terminée"), events)
        } finally { releaseSave.countDown() }
    }

    @Test
    fun `deux listes sont enregistrees dans l ordre des lectures sans retarder la fermeture`() = runBlocking {
        val address = "AA:BB:CC:DD:EE:FF"
        val firstEntry = ListItem.Entry(name, 123, 0)
        val secondEntry = ListItem.Entry(name, 456, 0)
        LocalStateStore(file()).save(LocalState(deviceAddress = address))
        val enteredSave = CountDownLatch(1)
        val releaseSave = CountDownLatch(1)
        val saves = AtomicInteger()
        val store = LocalStateStore(file(), rename = { from, to ->
            if (saves.incrementAndGet() == 1) {
                enteredSave.countDown()
                check(releaseSave.await(30, TimeUnit.SECONDS))
            }
            from.renameTo(to)
        })
        val repository = LocalStateRepository(store)
        repository.awaitInitialized()
        val gate = ForegroundBoxGate()
        gate.onForeground()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            readBoxListForForeground(gate, repository, { false }) { Result.success(listOf(firstEntry)) }
        }
        try {
            assertTrue(kotlinx.coroutines.withContext(Dispatchers.IO) { enteredSave.await(5, TimeUnit.SECONDS) })
            var secondRead = false
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                readBoxListForForeground(gate, repository, { false }) {
                    secondRead = true
                    Result.success(listOf(secondEntry))
                }
            }
            assertTrue(secondRead)
            assertFalse(first.isCompleted)
            assertFalse(second.isCompleted)
            gate.onBackground()
            var closed = false
            withTimeout(5000) { gate.closeIfBackground { closed = true } }
            assertTrue(closed)
            assertFalse(first.isCompleted)
            assertFalse(second.isCompleted)
            releaseSave.countDown()
            assertTrue(withTimeout(5000) { first.await() })
            assertTrue(withTimeout(5000) { second.await() })
            assertEquals(listOf(secondEntry), store.load().boxList)
            assertEquals(2, saves.get())
        } finally { releaseSave.countDown() }
    }


    @Test fun `apres migration un echec disque bloque toujours l effet protege`() = runBlocking {
        val before = org.json.JSONObject().put("version", 3).put("transcriptionSettings", org.json.JSONObject()
            .put("baseUrl", "https://example.invalid/v1?key=synthetic-failure-secret").put("credentialRef", "ref-kept")).toString()
        file().writeText(before)
        val repo = LocalStateRepository(LocalStateStore(file(), rename = { _, _ -> false }))
        val safety = RecoverySafety(repo)
        var effect = false
        try {
            safety.withTransferLock { safety.begin(name); effect = true }
            fail("la garde doit échouer")
        } catch (_: RecoveryGuardException) { }
        assertFalse(effect)
        assertEquals(before, file().readText())
        assertFalse(File(tmp.root, "state.json.tmp").readText().contains("synthetic-failure-secret"))
        assertTrue(repo.awaitInitialized().errors.isEmpty())
    }

}
