package top.supergeoff.dictee

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LegacyCleanupTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun repository(state: LocalState): LocalStateRepository {
        val store = LocalStateStore(File(tmp.root, "state.json"))
        val repository = LocalStateRepository(store)
        runBlocking { repository.awaitInitialized() }
        runBlocking { repository.updateDurably { state } }
        return repository
    }

    private class Calls {
        val names = mutableListOf<String>()
        fun record(name: String) = { names += name }
    }

    private fun cleanup(repository: LocalStateRepository, log: ListLog, calls: Calls, failing: String? = null) = LegacyCleanup(
        repository, log,
        removeKeys = { calls.names += "keys"; if (failing == "keys") error("clé inaccessible") },
        cancelWork = calls.record("work"),
        removePrivateFiles = calls.record("files"),
    )

    @Test fun `une migration annonce les enregistrements abandonnes et nettoie puis oublie la migration`() = runBlocking {
        val repository = repository(LocalState(legacyMigration = LegacyMigration(listOf("20261101120000", "20261103120000"))))
        val log = ListLog(); val calls = Calls()
        cleanup(repository, log, calls).run()
        assertEquals(listOf("keys", "work", "files"), calls.names)
        assertEquals(listOf("APP Ancien traitement par serveur supprimé. Traitements abandonnés : 20261101120000, 20261103120000."), log.lines)
        assertNull(repository.awaitInitialized().legacyMigration)
    }

    @Test fun `sans traitement en cours la ligne le dit`() = runBlocking {
        val repository = repository(LocalState(legacyMigration = LegacyMigration(emptyList())))
        val log = ListLog()
        cleanup(repository, log, Calls()).run()
        assertEquals(listOf("APP Ancien traitement par serveur supprimé. Aucun traitement en cours."), log.lines)
    }

    @Test fun `sans migration rien n'est touche`() = runBlocking {
        val repository = repository(LocalState())
        val log = ListLog(); val calls = Calls()
        cleanup(repository, log, calls).run()
        assertTrue(calls.names.isEmpty())
        assertTrue(log.lines.isEmpty())
    }

    @Test fun `un nettoyage qui echoue est journalise et n'empeche ni les autres ni la migration`() = runBlocking {
        val repository = repository(LocalState(legacyMigration = LegacyMigration(emptyList())))
        val log = ListLog(); val calls = Calls()
        cleanup(repository, log, calls, failing = "keys").run()
        assertEquals(listOf("keys", "work", "files"), calls.names)
        assertTrue(log.lines.any { it == "APP erreur : Nettoyage des clés impossible : clé inaccessible" })
        assertNull(repository.awaitInitialized().legacyMigration)
    }
}
