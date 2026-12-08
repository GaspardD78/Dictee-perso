package top.supergeoff.dictee

/** Adresse à ouvrir dans le navigateur, avec ou sans message prérempli (limite de longueur dépassée). */
data class AssistantUrl(val url: String, val withMessage: Boolean)

/** Adresse d'ouverture d'un assistant dans Chrome. Sans dépendance Android. */
object AssistantLaunch {
    /** Longueur maximale de l'adresse complète, préfixe compris, au-delà de laquelle le message n'est pas mis dans l'adresse. */
    const val MAX_URL_LENGTH = 8_000

    const val COPIED_TOAST = "Message copié. S'il n'apparaît pas dans le champ, colle-le."

    private const val HEX = "0123456789ABCDEF"

    fun baseUrl(assistant: Assistant): String = when (assistant) {
        Assistant.CLAUDE -> "https://claude.ai/new"
        Assistant.GEMINI -> "https://gemini.google.com/app"
    }

    /**
     * Encodage pourcentage des octets UTF-8 : seuls `A-Z a-z 0-9 - . _ ~` restent tels quels, l'espace donne `%20` (jamais `+`).
     * Écrit à la main pour ne dépendre ni d'un jeu de caractères par défaut ni d'Android.
     */
    fun encode(text: String): String {
        val out = StringBuilder(text.length * 3)
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val value = byte.toInt() and 0xFF
            val char = value.toChar()
            if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '-' || char == '.' || char == '_' || char == '~') {
                out.append(char)
            } else {
                out.append('%').append(HEX[value shr 4]).append(HEX[value and 0x0F])
            }
        }
        return out.toString()
    }

    /** Adresse avec `?q=` ; si elle dépasse [MAX_URL_LENGTH], l'adresse sans message. */
    fun url(assistant: Assistant, message: String): AssistantUrl {
        val base = baseUrl(assistant)
        val full = "$base?q=${encode(message)}"
        return if (full.length > MAX_URL_LENGTH) AssistantUrl(base, withMessage = false) else AssistantUrl(full, withMessage = true)
    }

    /** Ligne du journal : l'assistant et le nom du fichier, jamais le message ni l'adresse. */
    fun journalLine(assistant: Assistant, fileName: String): String = "${assistant.label} : $fileName"

    /** Ligne du journal d'un lot : l'assistant et le nombre de fichiers. */
    fun batchJournalLine(assistant: Assistant, count: Int): String = "${assistant.label} : lot de $count fichiers"
}
