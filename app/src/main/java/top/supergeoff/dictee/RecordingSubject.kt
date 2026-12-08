package top.supergeoff.dictee

/** Sujet d'un enregistrement : le titre que l'assistant place sur la première ligne du MD (`# <titre court>`). */
object RecordingSubject {
    private const val MIN = 3
    private const val MAX = 80
    private const val HEAD_BYTES = 4096
    private const val QUOTES = "\"'«»“”‘’."

    /** Titre de la première ligne non vide, si c'est un titre de niveau 1 de [MIN] à [MAX] caractères. Sinon null. */
    fun fromMarkdown(markdown: String): String? {
        val first = markdown.removePrefix("\uFEFF").lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        if (!first.startsWith("# ")) return null
        val title = first.removePrefix("# ").trim { it.isWhitespace() || it in QUOTES }
        return title.takeIf { it.length in MIN..MAX }
    }

    /** Lit le sujet au début d'un MD : l'en-tête suffit, un long document n'est pas décodé en entier. */
    fun fromBytes(bytes: ByteArray): String? = fromMarkdown(String(bytes, 0, minOf(bytes.size, HEAD_BYTES), Charsets.UTF_8))
}
