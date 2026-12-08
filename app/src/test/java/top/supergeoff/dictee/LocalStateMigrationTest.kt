package top.supergeoff.dictee

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Passage de la version 10 (traitement par serveur) à la version 11 (assistants seuls). */
class LocalStateMigrationTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file() = File(tmp.root, "state.json")

    private fun task(recording: String, phase: String) = JSONObject()
        .put("localId", "id-$recording").put("recordingName", recording).put("phase", phase)
        .put("encryptedKeyRef", "synthetic-ref")

    /** Un état de version 10 minimal, plus les restes du serveur. */
    private fun version10(tasks: List<JSONObject>, prompt: String? = null, glossary: String? = null): JSONObject {
        val store = LocalStateStore(file())
        store.save(LocalState(deviceName = "boitier", driveEnabled = true, driveAccount = "synthetic@example.invalid"))
        val json = JSONObject(file().readText()).put("version", 10)
        json.remove("synthesisPrompt"); json.remove("glossary")
        json.put("transcriptionTasks", JSONArray(tasks))
        json.put("synthesisSettings", JSONObject().put("baseUrl", "https://example.invalid/v1").put("model", "m")
            .put("credentialRef", "synthetic-ref").apply { prompt?.let { put("prompt", it) } })
        json.put("transcriptionSettings", JSONObject().put("baseUrl", "https://example.invalid/v1").apply { glossary?.let { put("glossary", it) } })
        file().writeText(json.toString())
        return json
    }

    @Test fun `les enregistrements dont une tache tournait encore sont signales`() {
        version10(listOf(task("20261101120000", "TRACKING"), task("20261102120000", "COMPLETED"), task("20261103120000", "SYNTHESIZING"),
            task("20261104120000", "FAILED"), task("20261101120000", "SYNTHESIZING")))
        val state = LocalStateStore(file()).load()
        assertEquals(listOf("20261101120000", "20261103120000"), state.legacyMigration?.abandonedRecordings)
    }

    @Test fun `le prompt personnalise et le glossaire passent aux nouveaux champs`() {
        version10(emptyList(), prompt = "Mon prompt {{type}}", glossary = "Terme (souvent entendu : a)")
        val state = LocalStateStore(file()).load()
        assertEquals("Mon prompt {{type}}", state.synthesisPrompt)
        assertEquals("Terme (souvent entendu : a)", state.glossary)
    }

    @Test fun `le prompt par defaut reste le defaut`() {
        version10(emptyList(), prompt = DEFAULT_SYNTHESIS_PROMPT)
        assertNull(LocalStateStore(file()).load().synthesisPrompt)
        version10(emptyList(), prompt = PREVIOUS_DEFAULT_SYNTHESIS_PROMPT)
        assertNull(LocalStateStore(file()).load().synthesisPrompt)
    }

    @Test fun `la lecture ne touche pas au fichier et l'ecriture suivante retire tous les restes`() {
        version10(listOf(task("20261101120000", "TRACKING")))
        val before = file().readText()
        val store = LocalStateStore(file())
        val loaded = store.load()
        assertEquals(before, file().readText())
        store.save(loaded)
        val json = JSONObject(file().readText())
        assertEquals(11, json.getInt("version"))
        for (key in listOf("transcriptionTasks", "synthesisSettings", "transcriptionSettings", "automaticProcessingRequests", "synthesisProvenance", "legacyMigration")) {
            assertFalse("$key doit disparaître", json.has(key))
        }
        assertNull(store.load().legacyMigration)
    }

    @Test fun `un etat deja en version 11 n'annonce aucune migration`() {
        val store = LocalStateStore(file())
        store.save(LocalState(synthesisPrompt = "Mon prompt", glossary = "Terme"))
        val state = store.load()
        assertNull(state.legacyMigration)
        assertEquals("Mon prompt", state.synthesisPrompt)
        assertEquals("Terme", state.glossary)
    }
}
