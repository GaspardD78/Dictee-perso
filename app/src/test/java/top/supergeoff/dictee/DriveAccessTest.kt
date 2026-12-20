package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveAccessTest {
    private val message = "Drive a répondu 403 : The user has not granted the app 123456789 write access to the file 1AbC."

    @Test fun `la raison appNotAuthorizedToFile d'un 403 est un refus de fichier`() {
        assertTrue(DriveAccess.isFileDenied(DriveException(403, message, "appNotAuthorizedToFile")))
    }

    @Test fun `sans raison, le texte de Google d'un 403 suffit`() {
        assertTrue(DriveAccess.isFileDenied(DriveException(403, message)))
        assertTrue(DriveAccess.isFileDenied(DriveException(403, "The user has not granted the app x read access to the file y")))
    }

    @Test fun `les autres 403 ne sont pas un refus de fichier`() {
        assertFalse(DriveAccess.isFileDenied(DriveException(403, "Drive a répondu 403 : Insufficient Permission", "insufficientPermissions")))
        assertFalse(DriveAccess.isFileDenied(DriveException(403, "Drive a répondu 403 : Rate Limit Exceeded", "rateLimitExceeded")))
        assertFalse(DriveAccess.isFileDenied(DriveException(403, "Drive a répondu 403 : Interdit")))
    }

    @Test fun `le même texte avec un autre code n'est pas un refus de fichier`() {
        assertFalse(DriveAccess.isFileDenied(DriveException(404, message)))
        assertFalse(DriveAccess.isFileDenied(DriveException(401, message, "appNotAuthorizedToFile")))
    }

    @Test fun `un refus de fichier ne se classe que pour une DriveException`() {
        assertFalse(DriveAccess.isFileDenied(java.io.IOException(message)))
    }

    @Test fun `la ligne du journal n'a ni identifiant de projet ni identifiant de fichier`() {
        val line = DriveAccess.journalLine("Note-20261220150155.vtt")
        assertEquals("Note-20261220150155.vtt : accès Drive à accorder, fichier créé par un assistant, pas de nouvel essai automatique", line)
        assertFalse(line.contains("123456789") || line.contains("1AbC"))
    }

    @Test fun `l'état visible est celui de l'erreur d'envoi`() {
        assertEquals("Accès Drive à accorder", DriveAccess.STATUS)
        assertTrue(DriveAccess.isPending(mapOf(Step.SEND to DriveAccess.STATUS)))
        assertFalse(DriveAccess.isPending(mapOf(Step.SEND to "Drive a répondu 500")))
        assertFalse(DriveAccess.isPending(mapOf(Step.RECOVER to DriveAccess.STATUS)))
        assertFalse(DriveAccess.isPending(null))
    }
}
