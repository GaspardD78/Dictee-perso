package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleDiagnosticTest {
    @Test fun developerErrorPointsToTheOAuthClient() {
        val denied = GoogleDiagnostic.fromStatus(10, "DEVELOPER_ERROR")
        assertEquals(10, denied.code)
        assertEquals("DEVELOPER_ERROR", denied.statusName)
        assertEquals("Google ne reconnaît pas l'appli : l'identifiant OAuth Android ne correspond pas (nom de paquet ou empreinte SHA-1). " +
            "Voir Réglages > Stockage et Google Drive > Diagnostic Google.", denied.message)
    }

    @Test fun cancelledCodesShareOneMessage() {
        assertEquals("Autorisation annulée.", GoogleDiagnostic.fromStatus(16, "CANCELED").message)
        assertEquals("Autorisation annulée.", GoogleDiagnostic.fromStatus(12501, "SIGN_IN_CANCELLED").message)
    }

    @Test fun networkErrorHasItsOwnMessage() =
        assertEquals("Pas de réseau pendant l'autorisation.", GoogleDiagnostic.fromStatus(7, "NETWORK_ERROR").message)

    @Test fun anyOtherCodeNamesItself() =
        assertEquals("Autorisation Google refusée (code 8, INTERNAL_ERROR).", GoogleDiagnostic.fromStatus(8, "INTERNAL_ERROR").message)

    @Test fun closingTheGoogleScreenHasNoCode() {
        val denied = GoogleDiagnostic.closed()
        assertEquals("Tu as fermé l'écran Google avant de valider.", denied.message)
        assertEquals(null, denied.code)
    }

    @Test fun aMissingGrantNamesTheScope() {
        val denied = GoogleDiagnostic.notGranted("https://www.googleapis.com/auth/drive.readonly")
        assertEquals("Google n'a pas accordé l'accès à Drive demandé (drive.readonly). " +
            "Vérifie que la portée est déclarée dans l'écran de consentement.", denied.message)
    }

    @Test fun scopeLabelKeepsTheLastSegment() {
        assertEquals("drive.file", GoogleDiagnostic.scopeLabel("https://www.googleapis.com/auth/drive.file"))
        assertEquals("drive.readonly", GoogleDiagnostic.scopeLabel("https://www.googleapis.com/auth/drive.readonly"))
    }

    @Test fun theJournalLineHasMessageCodeStatusAndScopeButNoSecret() {
        val line = GoogleDiagnostic.journalLine(GoogleDiagnostic.fromStatus(10, "DEVELOPER_ERROR"), "drive.file")
        assertTrue(line.startsWith("autorisation Google refusée : Google ne reconnaît pas l'appli"))
        assertTrue(line.endsWith("(code 10, DEVELOPER_ERROR, portée drive.file)"))
        val closed = GoogleDiagnostic.journalLine(GoogleDiagnostic.closed(), "drive.readonly")
        assertEquals("autorisation Google refusée : Tu as fermé l'écran Google avant de valider. (sans code, portée drive.readonly)", closed)
        assertFalse(line.contains("@"))
    }

    @Test fun fingerprintIsUppercaseHexPairsSeparatedByColons() {
        assertEquals("00:0F:A0:FF", GoogleDiagnostic.fingerprint(byteArrayOf(0x00, 0x0F, 0xA0.toByte(), 0xFF.toByte())))
        assertEquals("", GoogleDiagnostic.fingerprint(ByteArray(0)))
    }

    @Test fun theCopiedTextHasThePackageAndTheFingerprint() {
        assertEquals("Nom de paquet : top.example.app\nEmpreinte SHA-1 : AA:BB", GoogleDiagnostic.copyText("top.example.app", "AA:BB"))
    }
}
