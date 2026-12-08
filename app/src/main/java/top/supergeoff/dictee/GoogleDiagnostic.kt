package top.supergeoff.dictee

/** Refus de l'autorisation Google : [message] va à l'écran, le reste au journal. [code] et [statusName] viennent d'une `ApiException`. */
data class GoogleDenied(val message: String, val code: Int? = null, val statusName: String? = null)

/** Résultat de l'écran d'accord de Google. */
sealed class GoogleResult {
    data object Granted : GoogleResult()
    data class Refused(val denied: GoogleDenied) : GoogleResult()
}

/** Dernier refus gardé pour le diagnostic des réglages, avec son instant. Non persisté. */
data class GoogleDenial(val message: String, val atMillis: Long)

/** Messages et lignes de journal de l'autorisation Google, sans dépendance Android. Aucun jeton ni adresse e-mail n'y passe. */
object GoogleDiagnostic {
    private const val DEVELOPER_ERROR = 10
    private const val NETWORK_ERROR = 7
    private const val CANCELED = 16
    private const val SIGN_IN_CANCELLED = 12501

    fun fromStatus(code: Int, statusName: String): GoogleDenied {
        val message = when (code) {
            DEVELOPER_ERROR -> "Google ne reconnaît pas l'appli : l'identifiant OAuth Android ne correspond pas (nom de paquet ou empreinte SHA-1). " +
                "Voir Réglages > Stockage et Google Drive > Diagnostic Google."
            CANCELED, SIGN_IN_CANCELLED -> "Autorisation annulée."
            NETWORK_ERROR -> "Pas de réseau pendant l'autorisation."
            else -> "Autorisation Google refusée (code $code, $statusName)."
        }
        return GoogleDenied(message, code, statusName)
    }

    fun closed() = GoogleDenied("Tu as fermé l'écran Google avant de valider.")

    /** Accès accordé sans jeton, ou sans la portée demandée. */
    fun notGranted(scope: String) = GoogleDenied(
        "Google n'a pas accordé l'accès à Drive demandé (${scopeLabel(scope)}). Vérifie que la portée est déclarée dans l'écran de consentement.",
    )

    /** `drive.file` ou `drive.readonly`, la fin de l'adresse de la portée. */
    fun scopeLabel(scope: String): String = scope.substringAfterLast('/')

    fun journalLine(denied: GoogleDenied, scopeLabel: String): String {
        val detail = if (denied.code == null) "sans code" else "code ${denied.code}, ${denied.statusName}"
        return "autorisation Google refusée : ${denied.message} ($detail, portée $scopeLabel)"
    }

    /** `AA:BB:…`, un octet par paire de chiffres hexadécimaux en majuscules. */
    fun fingerprint(bytes: ByteArray): String = bytes.joinToString(":") { "%02X".format(it) }

    fun copyText(packageName: String, fingerprint: String) = "Nom de paquet : $packageName\nEmpreinte SHA-1 : $fingerprint"
}
