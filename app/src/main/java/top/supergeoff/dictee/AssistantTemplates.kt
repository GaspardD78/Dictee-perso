package top.supergeoff.dictee

/** Assistant que l'utilisateur lance lui-même dans Chrome. */
enum class Assistant(val label: String) { CLAUDE("Claude"), GEMINI("Gemini") }

/** Qui a produit un VTT ou un MD récupéré sur Drive : un assistant que l'appli a lancé, ou un outil inconnu. */
enum class DocumentOrigin { CLAUDE, GEMINI, EXTERNAL }

/** Traitement lancé dans Chrome, en attente de ses fichiers. Une attente n'est pas une tâche de la file serveur. */
data class AssistantRequest(val recordingName: String, val assistant: Assistant, val requestedAtMillis: Long)

/** Fichier copié depuis Drive : sa provenance reste valable tant que le fichier local garde cette empreinte. */
data class FetchedDocument(val fileName: String, val driveFileId: String, val sha256: String, val origin: DocumentOrigin)

/** Fichier de l'assistant non copié sur le téléphone, avec la raison affichée. Un fichier Drive modifié (md5 différent) est réessayé. */
data class AssistantIssue(
    val recordingName: String, val driveFileId: String, val md5Checksum: String?, val reason: String,
    /** Document concerné : le VTT ou le MD. */
    val kind: FileKind = FileKind.VTT,
)

/** Modèle de message d'un assistant : ``null`` suit le modèle par défaut, y compris s'il change dans une version ultérieure. */
const val DEFAULT_CLAUDE_TEMPLATE = """Traite l'enregistrement {{fichier}} de mon dossier Google Drive « {{dossier}} »
({{lien_drive}}).
1. Télécharge le MP3 avec le connecteur Google Drive.
2. Dans ton espace de travail, transcris-le avec faster-whisper (modèle medium,
   int8, détection de langue, filtre VAD).
3. Sépare les locuteurs (empreintes speechbrain ECAPA + regroupement).
4. Écris {{nom}}.vtt en WebVTT strict : « WEBVTT », segments
   hh:mm:ss.mmm --> hh:mm:ss.mmm, texte précédé de <v A>, <v B>… dans l'ordre
   d'apparition.
5. Rédige {{nom}}.md selon ces consignes :
{{synthese}}
6. Dépose les deux fichiers dans le dossier « {{dossier}} », sans conversion en
   Google Docs. Ne modifie et ne supprime jamais le MP3."""

const val DEFAULT_GEMINI_TEMPLATE = """Traite l'enregistrement {{fichier}} de mon dossier Google Drive « {{dossier}} »
({{lien_drive}}).
1. Écoute le fichier audio {{lien_drive}} et transcris-le fidèlement en distinguant les locuteurs.
2. Écris {{nom}}.vtt en WebVTT strict : « WEBVTT », segments
   hh:mm:ss.mmm --> hh:mm:ss.mmm, texte précédé de <v A>, <v B>… dans l'ordre
   d'apparition.
3. Rédige {{nom}}.md selon ces consignes :
{{synthese}}
4. Dépose les deux fichiers dans le dossier « {{dossier}} », sans conversion en
   Google Docs. Ne modifie et ne supprime jamais le MP3."""

data class AssistantTemplates(val claude: String? = null, val gemini: String? = null) {
    fun templateFor(assistant: Assistant): String = when (assistant) {
        Assistant.CLAUDE -> claude ?: DEFAULT_CLAUDE_TEMPLATE
        Assistant.GEMINI -> gemini ?: DEFAULT_GEMINI_TEMPLATE
    }

    fun isCustom(assistant: Assistant): Boolean = when (assistant) {
        Assistant.CLAUDE -> claude != null
        Assistant.GEMINI -> gemini != null
    }

    /** Enregistre le modèle ; un texte identique au défaut est stocké ``null`` pour suivre un futur défaut. */
    fun with(assistant: Assistant, template: String): AssistantTemplates {
        val stored = template.takeIf { it != AssistantMessage.defaultFor(assistant) }
        return when (assistant) {
            Assistant.CLAUDE -> copy(claude = stored)
            Assistant.GEMINI -> copy(gemini = stored)
        }
    }

    /** « Rétablir le modèle par défaut » pour cet assistant seulement. */
    fun reset(assistant: Assistant): AssistantTemplates = when (assistant) {
        Assistant.CLAUDE -> copy(claude = null)
        Assistant.GEMINI -> copy(gemini = null)
    }
}

/** Construction du message envoyé à un assistant. Sans dépendance Android. */
object AssistantMessage {
    val VARIABLES: List<String> = listOf("fichier", "nom", "lien_drive", "dossier", "type", "date", "duree", "synthese")

    // Accolades fermantes échappées : le moteur ICU d'Android rejette un « } » nu (voir SynthesisPrompt).
    private val anyVariable: Regex
        get() = Regex("""\{\{([a-z_]+)\}\}""")
    private val knownVariable: Regex
        get() = Regex("""\{\{(fichier|nom|lien_drive|dossier|type|date|duree|synthese)\}\}""")

    fun defaultFor(assistant: Assistant): String = when (assistant) {
        Assistant.CLAUDE -> DEFAULT_CLAUDE_TEMPLATE
        Assistant.GEMINI -> DEFAULT_GEMINI_TEMPLATE
    }

    fun driveLink(fileId: String): String = "https://drive.google.com/file/d/$fileId/view"

    /** Variables inconnues du modèle, dans l'ordre, sans doublon : elles restent telles quelles dans le message. */
    fun unknownVariables(template: String): List<String> =
        anyVariable.findAll(template).map { it.groupValues[1] }.filter { it !in VARIABLES }.distinct().toList()

    /** Message après l'enregistrement d'un modèle : les variables inconnues sont signalées, sans bloquer. */
    fun savedMessage(template: String): String {
        val unknown = unknownVariables(template)
        return if (unknown.isEmpty()) "Modèle enregistré."
        else "Modèle enregistré. Variables inconnues, laissées telles quelles : ${unknown.joinToString(", ") { "{{$it}}" }}"
    }

    /** Raison du refus d'un modèle à l'enregistrement, ou null. Une variable inconnue n'est qu'un avertissement. */
    fun validate(template: String): String? = if (template.isBlank()) "Le modèle ne peut pas être vide." else null

    /**
     * Remplace les variables en une seule passe : une valeur qui contient `{{...}}` n'est jamais réinterprétée.
     * [synthesisPrompt] est rendu avant d'être inséré, sans transcription : les intervenants y valent « Non disponible ».
     * [driveFileId] est l'identifiant Drive du MP3 ; il ne peut pas être vide.
     */
    fun render(template: String, recording: Recording, driveFileId: String, folderName: String, synthesisPrompt: String): String {
        require(driveFileId.isNotBlank()) { "Identifiant Drive du MP3 absent" }
        val promptVariables = SynthesisPrompt.variablesWithoutTranscript(recording)
        val name = "${recording.type.label}-${recording.name}"
        return knownVariable.replace(template) { match ->
            when (match.groupValues[1]) {
                "fichier" -> RecordName.fileName(recording.type, recording.name, FileKind.MP3)
                "nom" -> name
                "lien_drive" -> driveLink(driveFileId)
                "dossier" -> folderName
                "type" -> promptVariables.type
                "date" -> promptVariables.date
                "duree" -> promptVariables.duree
                else -> SynthesisPrompt.render(synthesisPrompt, promptVariables)
            }
        }
    }
}
