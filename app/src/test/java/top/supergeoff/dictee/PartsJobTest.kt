package top.supergeoff.dictee

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.URLDecoder

private fun reply(code: Int, body: String, headers: Map<String, String> = emptyMap()) = HttpResponse(code, body, headers)
private fun HttpRequest.query(): String = URLDecoder.decode(url.substringAfter("?"), "UTF-8")
private fun HttpRequest.jsonBody(): JSONObject = JSONObject(String((body as HttpBody.Bytes).bytes))
private val UPLOAD_URL = mapOf("Location" to "https://upload.example/s1")

class PartsJobTest {
    private val parentId = "DICTEE"
    private val folderName = "Note-20261212114722.parties"

    /** Deux parties de 3 et 2 octets dans un fichier de 5 octets. */
    private val bytes = "abcde".toByteArray()
    private val parts = listOf(Mp3Part(1, 0, 3, 600.0), Mp3Part(2, 3, 2, 120.0))
    private fun open(): () -> java.io.InputStream = { ByteArrayInputStream(bytes) }

    private fun stored(id: String, name: String, size: Int) = reply(200, """{"id":"$id","name":"$name","size":"$size"}""")

    @Test
    fun `un dossier se cree sous le dossier choisi et se cherche dans ce seul dossier`() {
        val http = FakeHttp(reply(200, """{"files":[]}"""), reply(200, """{"id":"P1","name":"x"}"""), reply(200, """{"files":[{"id":"P2","name":"x"}]}"""))
        val client = DriveClient(http, FakeTokens("t"))
        assertEquals(null, client.findFolder("x", parentId = "DICTEE"))
        assertTrue(http.requests[0].query().contains("'DICTEE' in parents"))
        assertEquals(DriveFolder("P1", "x"), client.createFolder("x", parentId = "DICTEE"))
        assertEquals("DICTEE", http.requests[1].jsonBody().getJSONArray("parents").getString(0))
        assertEquals(DriveFolder("P2", "x"), client.findFolder("x", parentId = "DICTEE"))
    }

    @Test
    fun `sans dossier parent la creation reste a la racine`() {
        val http = FakeHttp(reply(200, """{"id":"P1","name":"x"}"""))
        DriveClient(http, FakeTokens("t")).createFolder("x")
        assertEquals("root", http.requests[0].jsonBody().getJSONArray("parents").getString(0))
    }

    @Test
    fun `les parties partent dans un nouveau dossier, dans l'ordre, avec leur contenu`() {
        val http = FakeHttp(
            reply(200, """{"files":[]}"""), reply(200, """{"id":"P1","name":"$folderName"}"""), reply(200, """{"files":[]}"""),
            reply(200, "", UPLOAD_URL), stored("F1", "Note-20261212114722_01.mp3", 3),
            reply(200, "", UPLOAD_URL), stored("F2", "Note-20261212114722_02.mp3", 2),
        )
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = PartsJob(DriveClient(http, FakeTokens("t")), ListLog()).run(parentId, RecordType.NOTE, "20261212114722", parts, open()) { done, total ->
            progress += done to total
        }
        assertEquals(DriveFolder("P1", folderName), result.folder)
        assertEquals(listOf("Note-20261212114722_01.mp3", "Note-20261212114722_02.mp3"), result.files.map { it.name })
        assertEquals(listOf("F1", "F2"), result.files.map { it.id })
        assertEquals("abc", String((http.requests[4].body as HttpBody.Stream).open().readBytes()))
        assertEquals("de", String((http.requests[6].body as HttpBody.Stream).open().readBytes()))
        assertEquals("audio/mpeg", http.requests[3].headers["X-Upload-Content-Type"])
        assertEquals("P1", http.requests[3].jsonBody().getJSONArray("parents").getString(0))
        assertEquals(listOf(0 to 2, 1 to 2, 2 to 2), progress)
    }

    @Test
    fun `un dossier et des parties deja en place ne sont pas renvoyes, une partie de mauvaise taille est remplacee`() {
        val http = FakeHttp(
            reply(200, """{"files":[{"id":"P1","name":"$folderName"}]}"""),
            reply(200, """{"files":[{"id":"F1","name":"Note-20261212114722_01.mp3","size":"3"},{"id":"F2","name":"Note-20261212114722_02.mp3","size":"7"}]}"""),
            reply(200, "", UPLOAD_URL), stored("F2", "Note-20261212114722_02.mp3", 2),
        )
        val log = ListLog()
        val result = PartsJob(DriveClient(http, FakeTokens("t")), log).run(parentId, RecordType.NOTE, "20261212114722", parts, open())
        assertEquals(listOf("F1", "F2"), result.files.map { it.id })
        assertEquals(4, http.requests.size)
        assertEquals("PATCH", http.requests[2].method)
        assertTrue(http.requests[2].url.contains("/files/F2?"))
    }

    @Test
    fun `une taille Drive differente de celle de la partie est une erreur`() {
        val http = FakeHttp(
            reply(200, """{"files":[{"id":"P1","name":"$folderName"}]}"""), reply(200, """{"files":[]}"""),
            reply(200, "", UPLOAD_URL), stored("F1", "Note-20261212114722_01.mp3", 2),
        )
        val e = assertThrows(DriveException::class.java) {
            PartsJob(DriveClient(http, FakeTokens("t")), ListLog()).run(parentId, RecordType.NOTE, "20261212114722", parts, open())
        }
        assertTrue(e.message!!.contains("Note-20261212114722_01.mp3"))
    }

    @Test
    fun `deux fichiers homonymes dans le dossier des parties sont refuses`() {
        val http = FakeHttp(
            reply(200, """{"files":[{"id":"P1","name":"$folderName"}]}"""),
            reply(200, """{"files":[{"id":"F1","name":"Note-20261212114722_01.mp3","size":"3"},{"id":"F9","name":"Note-20261212114722_01.mp3","size":"3"}]}"""),
        )
        assertThrows(DriveException::class.java) {
            PartsJob(DriveClient(http, FakeTokens("t")), ListLog()).run(parentId, RecordType.NOTE, "20261212114722", parts, open())
        }
    }

    @Test
    fun `le lien du dossier et la liste des parties se lisent dans le message`() {
        val folder = PartsFolder(DriveFolder("P1", folderName), listOf(DriveFile("F1", "Note-20261212114722_01.mp3", 3), DriveFile("F2", "Note-20261212114722_02.mp3", 2)))
        assertEquals("https://drive.google.com/drive/folders/P1", folder.link)
        assertEquals("- Note-20261212114722_01.mp3 : https://drive.google.com/file/d/F1/view\n- Note-20261212114722_02.mp3 : https://drive.google.com/file/d/F2/view", folder.fileList)
    }
}
