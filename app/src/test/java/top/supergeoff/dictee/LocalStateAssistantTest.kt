package top.supergeoff.dictee

import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalStateAssistantTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file() = File(tmp.root, "state.json")
    private val assistantKeys = listOf("assistantTemplates", "assistantRequests", "fetchedDocuments", "assistantIssues")

    private val full = LocalState(
        assistantTemplates = AssistantTemplates(claude = "Modèle Claude {{nom}}", gemini = null),
        assistantRequests = listOf(AssistantRequest("20260101120000", Assistant.CLAUDE, 1_700_000_000_000L)),
        fetchedDocuments = listOf(
            FetchedDocument("Note-20260101120000.vtt", "fileV", "a".repeat(64), DocumentOrigin.CLAUDE),
            FetchedDocument("Note-20260101120000.md", "fileM", "b".repeat(64), DocumentOrigin.EXTERNAL),
        ),
        assistantIssues = listOf(
            AssistantIssue("20260101120000", "fileV", "md5x", "En-tête WEBVTT absent."),
            AssistantIssue("20260101120000", "fileM", null, "Fichier trop volumineux.", FileKind.MD),
        ),
    )

    @Test fun assistantFieldsRoundTrip() {
        val store = LocalStateStore(file())
        store.save(full)
        assertEquals(11, JSONObject(file().readText()).getInt("version"))
        assertEquals(full, store.load())
    }

    @Test fun nullTemplatesAreWrittenAsNullAndKeepDefaults() {
        val store = LocalStateStore(file())
        store.save(LocalState())
        val templates = JSONObject(file().readText()).getJSONObject("assistantTemplates")
        assertTrue(templates.isNull("claude"))
        assertTrue(templates.isNull("gemini"))
        assertEquals(AssistantTemplates(), store.load().assistantTemplates)
    }

    @Test fun anIssueWithoutChecksumRoundTrips() {
        val store = LocalStateStore(file())
        val state = LocalState(assistantIssues = listOf(AssistantIssue("20260101120000", "f", null, "Raison")))
        store.save(state)
        assertEquals(state, store.load())
    }

    @Test fun version9StateLoadsWithEmptyAssistantFieldsAndKeepsEverythingElse() {
        val store = LocalStateStore(file())
        val base = LocalState(
            driveEnabled = true, driveAccount = "synthetic@example.invalid", chosenFolderId = "folder1",
            driveSendChoice = DriveSendChoice.DOCUMENTS_ONLY,
            driveReceipts = listOf(DriveReceipt(DriveDestination("synthetic@example.invalid", "folder1"), "Note-20260101120000.vtt", "fileV", "c".repeat(64))),
            speakerNames = listOf(SpeakerName("Marie", 42L)),
            recordingSubjects = mapOf("20260101120000" to "Sujet"),
        )
        store.save(base.copy(
            assistantTemplates = full.assistantTemplates, assistantRequests = full.assistantRequests,
            fetchedDocuments = full.fetchedDocuments, assistantIssues = full.assistantIssues,
        ))
        val json = JSONObject(file().readText()).put("version", 9)
        assistantKeys.forEach { json.remove(it) }
        file().writeText(json.toString())

        assertEquals(base.copy(legacyMigration = LegacyMigration(emptyList())), store.load())
    }

    @Test fun version9IgnoresAssistantKeysThatMayHaveBeenWrittenByMistake() {
        val store = LocalStateStore(file())
        store.save(full)
        file().writeText(JSONObject(file().readText()).put("version", 9).toString())
        val loaded = store.load()
        assertEquals(AssistantTemplates(), loaded.assistantTemplates)
        assertTrue(loaded.assistantRequests.isEmpty())
        assertTrue(loaded.fetchedDocuments.isEmpty())
        assertTrue(loaded.assistantIssues.isEmpty())
    }

    @Test fun oldVersionsStartWithoutAssistantData() {
        val store = LocalStateStore(file())
        for (version in 1..6) {
            file().writeText(JSONObject().put("version", version).toString())
            val loaded = store.load()
            assertEquals("version $version", AssistantTemplates(), loaded.assistantTemplates)
            assertTrue("version $version", loaded.assistantRequests.isEmpty())
            assertTrue("version $version", loaded.fetchedDocuments.isEmpty())
            assertTrue("version $version", loaded.assistantIssues.isEmpty())
        }
    }

    @Test fun savingAVersion9StateRewritesItInVersionEleven() {
        val store = LocalStateStore(file())
        store.save(LocalState(driveEnabled = true))
        val json = JSONObject(file().readText()).put("version", 9)
        assistantKeys.forEach { json.remove(it) }
        file().writeText(json.toString())
        store.save(store.load())
        assertEquals(11, JSONObject(file().readText()).getInt("version"))
    }

    @Test fun version10RequiresValidAssistantFieldsWithoutChangingTheFile() {
        val store = LocalStateStore(file())
        val invalid: List<Pair<String, (JSONObject) -> Unit>> = listOf(
            "assistant inconnu" to { j -> j.getJSONArray("assistantRequests").getJSONObject(0).put("assistant", "UNKNOWN") },
            "origine inconnue" to { j -> j.getJSONArray("fetchedDocuments").getJSONObject(0).put("origin", "UNKNOWN") },
            "requêtes absentes" to { j -> j.remove("assistantRequests") },
            "documents non tableau" to { j -> j.put("fetchedDocuments", "x") },
            "problèmes absents" to { j -> j.remove("assistantIssues") },
            "type de document inconnu" to { j -> j.getJSONArray("assistantIssues").getJSONObject(0).put("kind", "UNKNOWN") },
            "type de document absent" to { j -> j.getJSONArray("assistantIssues").getJSONObject(0).remove("kind") },
            "modèles absents" to { j -> j.remove("assistantTemplates") },
            "modèle non texte" to { j -> j.getJSONObject("assistantTemplates").put("claude", 42) },
        )
        for ((label, change) in invalid) {
            store.save(full)
            val json = JSONObject(file().readText())
            change(json)
            file().writeText(json.toString())
            val before = file().readText()
            try {
                store.load()
                fail("Le champ v10 « $label » invalide doit empêcher le chargement")
            } catch (_: JSONException) { }
            assertEquals("Le fichier doit rester intact : $label", before, file().readText())
        }
    }

    @Test fun purgingARecordingRemovesItsRequestsAndIssuesOnly() {
        val other = AssistantRequest("20260202120000", Assistant.GEMINI, 1L)
        val state = full.copy(assistantRequests = full.assistantRequests + other,
            assistantIssues = full.assistantIssues + AssistantIssue("20260202120000", "g", null, "x"))
        val purged = state.withoutAssistantData("20260101120000")
        assertEquals(listOf(other), purged.assistantRequests)
        assertEquals(listOf("20260202120000"), purged.assistantIssues.map { it.recordingName })
        assertEquals(full.fetchedDocuments, purged.fetchedDocuments)
        assertFalse(purged.assistantRequests.any { it.recordingName == "20260101120000" })
    }
}
