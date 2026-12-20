package top.supergeoff.dictee

/**
 * Refus de Drive sur un fichier que l'app n'a pas créé (un VTT ou un MD déposé par un assistant) : avec `drive.file`, Drive répond 403
 * « The user has not granted the app … access to the file … » (raison `appNotAuthorizedToFile`). Tant que le droit complet `drive` n'est pas
 * donné, ce refus ne change pas en renvoyant : il est définitif pour ce fichier et l'app ne le retente pas d'elle-même.
 */
object DriveAccess {
    /** Raison que Drive donne dans `error.errors[0].reason`. */
    const val REASON = "appNotAuthorizedToFile"

    /** Libellé de l'état visible sur l'enregistrement, gardé comme erreur de l'étape [Step.SEND]. */
    const val STATUS = "Accès Drive à accorder"

    /** Explication sous l'état, sur la fiche de l'enregistrement. */
    const val REASON_TEXT = "Drive a refusé la modification d'un fichier créé par ton assistant. Accorde le droit complet sur Drive (ou vérifie que tu peux modifier ce fichier), puis relance : l'envoi reprendra."

    /** Suppression refusée d'un fichier créé par un assistant, faute du droit complet. */
    const val DELETE_MESSAGE = "fichier créé par ton assistant, Dictée n'a pas encore le droit complet sur Drive. Accorde-le avec « Traiter avec… », « Vérifier maintenant » ou « Accorder l'accès Drive et relancer », puis supprime à nouveau."

    /** Message affiché avant l'écran de Google qui demande le droit complet. */
    const val ASK_MESSAGE = "Dictée a besoin du droit complet sur Drive pour lire et modifier les fichiers que ton assistant y dépose. Google va te le demander, une seule fois."

    private val googleText = Regex("has not granted the app .+ (read|write) access to the file", RegexOption.IGNORE_CASE)

    /** Vrai pour un 403 « l'app n'a pas accès à ce fichier » : par la raison de Drive, ou à défaut par son texte. Tout autre refus est une erreur ordinaire. */
    fun isFileDenied(e: Exception): Boolean {
        if (e !is DriveException || e.code != FORBIDDEN) return false
        return e.reason == REASON || googleText.containsMatchIn(e.message.orEmpty())
    }

    /** Seule ligne du journal pour un fichier refusé : ni identifiant de projet ni de fichier. */
    fun journalLine(fileName: String): String =
        "$fileName : accès Drive à accorder, fichier créé par un assistant, pas de nouvel essai automatique"

    /** Vrai si les erreurs de l'enregistrement portent l'état [STATUS] à l'étape d'envoi. */
    fun isPending(errors: Map<Step, String>?): Boolean = errors?.get(Step.SEND) == STATUS

    private const val FORBIDDEN = 403
}
