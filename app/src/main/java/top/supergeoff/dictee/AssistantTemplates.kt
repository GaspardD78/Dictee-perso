package top.supergeoff.dictee

/** Assistant que l'utilisateur lance lui-même dans Chrome. */
enum class Assistant(val label: String) {
    CLAUDE("Claude"), GEMINI("Gemini");

    val other get() = if (this == CLAUDE) GEMINI else CLAUDE
}

/** Qui a produit un VTT ou un MD récupéré sur Drive : un assistant que l'appli a lancé, ou un outil inconnu. */
enum class DocumentOrigin { CLAUDE, GEMINI, EXTERNAL }

/** Fichier Drive connu par son identifiant et sa somme md5. */
data class DriveFileRef(val id: String, val md5Checksum: String?)

/**
 * Traitement lancé dans Chrome, en attente de ses fichiers. [replaceMd] est non nul pour « Refaire la synthèse » : l'instantané des `<nom>.md`
 * présents sur Drive au lancement, dont aucun ne compte comme le nouveau MD.
 */
data class AssistantRequest(
    val recordingName: String, val assistant: Assistant, val requestedAtMillis: Long, val replaceMd: List<DriveFileRef>? = null,
)

/** Fichier copié depuis Drive : sa provenance reste valable tant que le fichier local garde cette empreinte. */
data class FetchedDocument(val fileName: String, val driveFileId: String, val sha256: String, val origin: DocumentOrigin)

/** Fichier de l'assistant non copié sur le téléphone, avec la raison affichée. Un fichier Drive modifié (md5 différent) est réessayé. */
data class AssistantIssue(
    val recordingName: String, val driveFileId: String, val md5Checksum: String?, val reason: String,
    /** Document concerné : le VTT ou le MD. */
    val kind: FileKind = FileKind.VTT,
)

private const val GLOSSARY_LINES = """   Utilise ce glossaire pour écrire correctement les noms et les mots rares :
{{glossaire}}"""

/** Modèles par défaut : ``null`` dans les réglages suit le modèle par défaut, y compris s'il change dans une version ultérieure. */
const val DEFAULT_CLAUDE_TEMPLATE = """Traite l'enregistrement {{fichier}} de mon dossier Google Drive « {{dossier}} »
({{lien_drive}}).
1. Télécharge {{audio}} avec le connecteur Google Drive.
2. Dans ton espace de travail, installe faster-whisper avec la commande exacte
   pip install "faster-whisper==1.2.1" "av<19"
   (PyAV 19 a retiré le paramètre metadata_errors que faster-whisper 1.2.1 passe à
   av.open : sans la borne av<19, decode_audio échoue avec « unexpected keyword
   argument 'metadata_errors' »). Si decode_audio échoue malgré tout, décode le MP3
   toi-même, sans aucun filtre : ffmpeg -i <fichier>.mp3 -f f32le -ac 1 -ar 16000 -
   (sortie standard), lis-la avec numpy.frombuffer(..., dtype=numpy.float32) et passe
   ce tableau au modèle à la place du chemin du fichier. Transcris-le avec
   faster-whisper (modèle medium, int8, détection de langue, filtre VAD :
   vad_filter=True, à garder).
   Si des voix faibles semblent coupées, relance en baissant prudemment seulement
   vad_parameters : threshold par pas de 0.05 (jamais sous 0.30) et speech_pad_ms
   par pas de 100 (jamais au-delà de 800). Lis d'abord les valeurs par défaut de la
   version installée avec VadOptions(). Relevé dans le code de
   faster-whisper 1.2.1 : threshold 0.5, speech_pad_ms 400, min_silence_duration_ms 2000.
   Après un réglage, contrôle qu'aucun passage sans parole n'est devenu une phrase.
$GLOSSARY_LINES
3. Sépare les locuteurs (empreintes speechbrain ECAPA + regroupement).
4. Écris {{nom}}.vtt en WebVTT strict : « WEBVTT », segments
   hh:mm:ss.mmm --> hh:mm:ss.mmm, texte précédé de <v A>, <v B>… dans l'ordre
   d'apparition.
5. Rédige {{nom}}.md selon ces consignes. Commence le MD par une ligne `# <titre court de 3 à 8 mots>`.
{{synthese}}
6. Dépose les deux fichiers dans le dossier « {{dossier}} », sans conversion en
   Google Docs. Ne modifie et ne supprime jamais le MP3."""

const val DEFAULT_GEMINI_TEMPLATE = """Traite l'enregistrement {{fichier}} de mon dossier Google Drive « {{dossier}} »
({{lien_drive}}).
1. Écoute le fichier audio {{lien_drive}} et transcris-le fidèlement en distinguant les locuteurs.
$GLOSSARY_LINES
2. Écris {{nom}}.vtt en WebVTT strict : « WEBVTT », segments
   hh:mm:ss.mmm --> hh:mm:ss.mmm, texte précédé de <v A>, <v B>… dans l'ordre
   d'apparition.
3. Rédige {{nom}}.md selon ces consignes. Commence le MD par une ligne `# <titre court de 3 à 8 mots>`.
{{synthese}}
4. Dépose les deux fichiers dans le dossier « {{dossier}} », sans conversion en
   Google Docs. Ne modifie et ne supprime jamais le MP3."""

const val DEFAULT_CLAUDE_SUMMARY_TEMPLATE = """Refais la synthèse de l'enregistrement {{nom}} de mon dossier Google Drive « {{dossier}} ».
La transcription existe déjà : {{vtt}} ({{lien_vtt}}). Ne transcris pas l'audio.
1. Télécharge {{vtt}} avec le connecteur Google Drive.
$GLOSSARY_LINES
2. Rédige {{nom}}.md à partir de cette transcription, selon ces consignes. Commence le MD par une ligne `# <titre court de 3 à 8 mots>`.
{{synthese}}
3. Dépose {{nom}}.md dans le dossier « {{dossier}} », sans conversion en
   Google Docs. Ne modifie et ne supprime jamais le MP3 ni le VTT."""

const val DEFAULT_GEMINI_SUMMARY_TEMPLATE = """Refais la synthèse de l'enregistrement {{nom}} de mon dossier Google Drive « {{dossier}} ».
La transcription existe déjà : {{vtt}} ({{lien_vtt}}). Ne transcris pas l'audio.
1. Lis la transcription {{lien_vtt}}.
$GLOSSARY_LINES
2. Rédige {{nom}}.md à partir de cette transcription, selon ces consignes. Commence le MD par une ligne `# <titre court de 3 à 8 mots>`.
{{synthese}}
3. Dépose {{nom}}.md dans le dossier « {{dossier}} », sans conversion en
   Google Docs. Ne modifie et ne supprime jamais le MP3 ni le VTT."""

const val DEFAULT_CLAUDE_BATCH_TEMPLATE = """Traite ces {{nombre}} enregistrements de mon dossier Google Drive « {{dossier}} » :
{{liste_fichiers}}
Pour chaque fichier, l'un après l'autre :
1. Télécharge le MP3 avec le connecteur Google Drive.
2. Dans ton espace de travail, installe faster-whisper avec la commande exacte
   pip install "faster-whisper==1.2.1" "av<19"
   (PyAV 19 a retiré le paramètre metadata_errors que faster-whisper 1.2.1 passe à
   av.open : sans la borne av<19, decode_audio échoue avec « unexpected keyword
   argument 'metadata_errors' »). Si decode_audio échoue malgré tout, décode le MP3
   toi-même, sans aucun filtre : ffmpeg -i <fichier>.mp3 -f f32le -ac 1 -ar 16000 -
   (sortie standard), lis-la avec numpy.frombuffer(..., dtype=numpy.float32) et passe
   ce tableau au modèle à la place du chemin du fichier. Transcris-le avec
   faster-whisper (modèle medium, int8, détection de langue, filtre VAD :
   vad_filter=True, à garder).
   Si des voix faibles semblent coupées, relance en baissant prudemment seulement
   vad_parameters : threshold par pas de 0.05 (jamais sous 0.30) et speech_pad_ms
   par pas de 100 (jamais au-delà de 800). Lis d'abord les valeurs par défaut de la
   version installée avec VadOptions(). Relevé dans le code de
   faster-whisper 1.2.1 : threshold 0.5, speech_pad_ms 400, min_silence_duration_ms 2000.
   Après un réglage, contrôle qu'aucun passage sans parole n'est devenu une phrase.
$GLOSSARY_LINES
3. Sépare les locuteurs (empreintes speechbrain ECAPA + regroupement).
4. Écris <nom du MP3>.vtt en WebVTT strict : « WEBVTT », segments
   hh:mm:ss.mmm --> hh:mm:ss.mmm, texte précédé de <v A>, <v B>… dans l'ordre
   d'apparition.
5. Rédige <nom du MP3>.md selon ces consignes. Commence le MD par une ligne `# <titre court de 3 à 8 mots>`.
{{synthese}}
6. Dépose les deux fichiers dans le dossier « {{dossier}} », sans conversion en
   Google Docs. Ne modifie et ne supprime jamais un MP3.
Ne t'arrête qu'après les {{nombre}} fichiers."""

const val DEFAULT_GEMINI_BATCH_TEMPLATE = """Traite ces {{nombre}} enregistrements de mon dossier Google Drive « {{dossier}} » :
{{liste_fichiers}}
Pour chaque fichier, l'un après l'autre :
1. Écoute le fichier audio de son lien et transcris-le fidèlement en distinguant les locuteurs.
$GLOSSARY_LINES
2. Écris <nom du MP3>.vtt en WebVTT strict : « WEBVTT », segments
   hh:mm:ss.mmm --> hh:mm:ss.mmm, texte précédé de <v A>, <v B>… dans l'ordre
   d'apparition.
3. Rédige <nom du MP3>.md selon ces consignes. Commence le MD par une ligne `# <titre court de 3 à 8 mots>`.
{{synthese}}
4. Dépose les deux fichiers dans le dossier « {{dossier}} », sans conversion en
   Google Docs. Ne modifie et ne supprime jamais un MP3.
Ne t'arrête qu'après les {{nombre}} fichiers."""

/** Modèles personnalisés par assistant et par variante : ``null`` suit le modèle par défaut. [claude] et [gemini] sont les modèles complets. */
data class AssistantTemplates(
    val claude: String? = null, val gemini: String? = null,
    val claudeSummary: String? = null, val geminiSummary: String? = null,
    val claudeBatch: String? = null, val geminiBatch: String? = null,
) {
    private fun stored(assistant: Assistant, kind: MessageKind): String? = when (assistant) {
        Assistant.CLAUDE -> when (kind) { MessageKind.COMPLETE -> claude; MessageKind.SUMMARY_ONLY -> claudeSummary; MessageKind.BATCH -> claudeBatch }
        Assistant.GEMINI -> when (kind) { MessageKind.COMPLETE -> gemini; MessageKind.SUMMARY_ONLY -> geminiSummary; MessageKind.BATCH -> geminiBatch }
    }

    fun templateFor(assistant: Assistant, kind: MessageKind = MessageKind.COMPLETE): String =
        stored(assistant, kind) ?: AssistantMessage.defaultFor(assistant, kind)

    fun isCustom(assistant: Assistant, kind: MessageKind = MessageKind.COMPLETE): Boolean = stored(assistant, kind) != null

    /** Enregistre le modèle ; un texte identique au défaut est stocké ``null`` pour suivre un futur défaut. */
    fun with(assistant: Assistant, kind: MessageKind, template: String): AssistantTemplates =
        set(assistant, kind, template.takeIf { it != AssistantMessage.defaultFor(assistant, kind) })

    /** « Rétablir le modèle par défaut » pour cet assistant et cette variante seulement. */
    fun reset(assistant: Assistant, kind: MessageKind): AssistantTemplates = set(assistant, kind, null)

    private fun set(assistant: Assistant, kind: MessageKind, value: String?): AssistantTemplates = when (assistant) {
        Assistant.CLAUDE -> when (kind) {
            MessageKind.COMPLETE -> copy(claude = value); MessageKind.SUMMARY_ONLY -> copy(claudeSummary = value); MessageKind.BATCH -> copy(claudeBatch = value)
        }
        Assistant.GEMINI -> when (kind) {
            MessageKind.COMPLETE -> copy(gemini = value); MessageKind.SUMMARY_ONLY -> copy(geminiSummary = value); MessageKind.BATCH -> copy(geminiBatch = value)
        }
    }
}

/** Construction du message envoyé à un assistant. Sans dépendance Android. */
object AssistantMessage {
    val VARIABLES: List<String> = listOf(
        "fichier", "nom", "lien_drive", "audio", "dossier", "type", "date", "duree", "synthese", "glossaire", "vtt", "lien_vtt", "liste_fichiers", "nombre",
    )

    /** Variables qui ont une valeur dans la variante [kind] ; les autres restent telles quelles dans le message. */
    fun variablesFor(kind: MessageKind): List<String> = when (kind) {
        MessageKind.COMPLETE -> listOf("fichier", "nom", "lien_drive", "audio", "dossier", "type", "date", "duree", "synthese", "glossaire")
        MessageKind.SUMMARY_ONLY -> listOf("fichier", "nom", "dossier", "type", "date", "duree", "synthese", "glossaire", "vtt", "lien_vtt")
        MessageKind.BATCH -> listOf("dossier", "synthese", "glossaire", "liste_fichiers", "nombre")
    }

    // Accolades fermantes échappées : le moteur ICU d'Android rejette un « } » nu (voir SynthesisPrompt).
    private val anyVariable: Regex
        get() = Regex("""\{\{([a-z_]+)\}\}""")
    private const val PER_FILE = "selon le fichier"

    fun defaultFor(assistant: Assistant, kind: MessageKind = MessageKind.COMPLETE): String = when (assistant) {
        Assistant.CLAUDE -> when (kind) {
            MessageKind.COMPLETE -> DEFAULT_CLAUDE_TEMPLATE; MessageKind.SUMMARY_ONLY -> DEFAULT_CLAUDE_SUMMARY_TEMPLATE; MessageKind.BATCH -> DEFAULT_CLAUDE_BATCH_TEMPLATE
        }
        Assistant.GEMINI -> when (kind) {
            MessageKind.COMPLETE -> DEFAULT_GEMINI_TEMPLATE; MessageKind.SUMMARY_ONLY -> DEFAULT_GEMINI_SUMMARY_TEMPLATE; MessageKind.BATCH -> DEFAULT_GEMINI_BATCH_TEMPLATE
        }
    }

    fun driveLink(fileId: String): String = "https://drive.google.com/file/d/$fileId/view"

    /** Variables inconnues du modèle, dans l'ordre, sans doublon : elles restent telles quelles dans le message. */
    fun unknownVariables(template: String): List<String> =
        anyVariable.findAll(template).map { it.groupValues[1] }.filter { it !in VARIABLES }.distinct().toList()

    /** Variables connues mais sans valeur dans la variante [kind], dans l'ordre, sans doublon : elles restent telles quelles. */
    fun inapplicableVariables(template: String, kind: MessageKind): List<String> {
        val applicable = variablesFor(kind)
        return anyVariable.findAll(template).map { it.groupValues[1] }.filter { it in VARIABLES && it !in applicable }.distinct().toList()
    }

    /** Message après l'enregistrement d'un modèle : les variables inconnues ou sans effet sont signalées, sans bloquer. */
    fun savedMessage(template: String, kind: MessageKind = MessageKind.COMPLETE): String {
        val unknown = unknownVariables(template)
        val inapplicable = inapplicableVariables(template, kind)
        fun list(names: List<String>) = names.joinToString(", ") { "{{$it}}" }
        return buildString {
            append("Modèle enregistré.")
            if (inapplicable.isNotEmpty()) append(" Variables sans effet dans ce modèle, laissées telles quelles : ${list(inapplicable)}")
            if (unknown.isNotEmpty()) append(" Variables inconnues, laissées telles quelles : ${list(unknown)}")
        }
    }

    /** Raison du refus d'un modèle à l'enregistrement, ou null. Une variable inconnue n'est qu'un avertissement. */
    fun validate(template: String): String? = if (template.isBlank()) "Le modèle ne peut pas être vide." else null

    /**
     * Message complet pour un enregistrement. [synthesisPrompt] est rendu avant d'être inséré, sans transcription : les intervenants y valent
     * « Non disponible ». [driveFileId] est l'identifiant Drive du MP3 ; il ne peut pas être vide. Avec [parts], le MP3 est trop gros pour un
     * seul import : `{{lien_drive}}` devient le lien du dossier des parties et `{{audio}}` les liste, à recoller dans l'ordre.
     */
    fun render(
        template: String, recording: Recording, driveFileId: String, folderName: String, synthesisPrompt: String, glossary: String = "",
        parts: PartsFolder? = null,
    ): String {
        require(driveFileId.isNotBlank()) { "Identifiant Drive du MP3 absent" }
        val audio = parts?.let {
            "les ${it.files.size} parties du MP3 (dossier « ${it.folder.name} » : ${it.link}), dans cet ordre :\n${it.fileList}\n" +
                "   Recolle-les dans cet ordre en un seul MP3 (par exemple avec cat) avant de transcrire, " +
                "pour que les locuteurs gardent la même lettre sur toute la durée"
        } ?: "le MP3"
        val link = parts?.link ?: driveLink(driveFileId)
        return fill(template, MessageKind.COMPLETE, glossary, recordingValues(recording, folderName, synthesisPrompt) + ("lien_drive" to link) + ("audio" to audio))
    }

    /** Message « synthèse seule » : [vttFileId] est l'identifiant Drive de la transcription (`<nom>.vtt`) ; il ne peut pas être vide. */
    fun renderSummaryOnly(
        template: String, recording: Recording, vttFileId: String, folderName: String, synthesisPrompt: String, glossary: String,
    ): String {
        require(vttFileId.isNotBlank()) { "Identifiant Drive du VTT absent" }
        val values = recordingValues(recording, folderName, synthesisPrompt) +
            ("vtt" to RecordName.fileName(recording.type, recording.name, FileKind.VTT)) + ("lien_vtt" to driveLink(vttFileId))
        return fill(template, MessageKind.SUMMARY_ONLY, glossary, values)
    }

    /** Message de lot : [files] associe chaque enregistrement à l'identifiant Drive de son MP3. */
    fun renderBatch(
        template: String, files: List<Pair<Recording, String>>, folderName: String, synthesisPrompt: String, glossary: String,
    ): String {
        require(files.isNotEmpty() && files.all { it.second.isNotBlank() }) { "Fichiers du lot absents" }
        val prompt = SynthesisPrompt.render(synthesisPrompt, PromptVariables(PER_FILE, PER_FILE, PER_FILE, SynthesisPrompt.UNAVAILABLE))
        val list = files.joinToString("\n") { (recording, id) ->
            "- ${RecordName.fileName(recording.type, recording.name, FileKind.MP3)} : ${driveLink(id)}"
        }
        return fill(template, MessageKind.BATCH, glossary,
            mapOf("dossier" to folderName, "synthese" to prompt, "liste_fichiers" to list, "nombre" to files.size.toString()))
    }

    private fun recordingValues(recording: Recording, folderName: String, synthesisPrompt: String): Map<String, String> {
        val promptVariables = SynthesisPrompt.variablesWithoutTranscript(recording)
        return mapOf(
            "fichier" to RecordName.fileName(recording.type, recording.name, FileKind.MP3),
            "nom" to "${recording.type.label}-${recording.name}",
            "dossier" to folderName,
            "type" to promptVariables.type, "date" to promptVariables.date, "duree" to promptVariables.duree,
            "synthese" to SynthesisPrompt.render(synthesisPrompt, promptVariables),
        )
    }

    /**
     * Remplace les variables de [kind] en une seule passe : une valeur qui contient `{{...}}` n'est jamais réinterprétée. Un glossaire vide
     * retire la ligne qui ne contient que `{{glossaire}}`, et la ligne d'introduction qui la précède si elle se termine par « : ».
     */
    private fun fill(template: String, kind: MessageKind, glossary: String, values: Map<String, String>): String {
        val entries = ComplementaryGlossary.entries(glossary).joinToString("\n") { it.trim() }
        val source = if (entries.isEmpty()) withoutGlossaryLine(template) else template
        val all = values + ("glossaire" to entries)
        val applicable = variablesFor(kind)
        return anyVariable.replace(source) { match ->
            val key = match.groupValues[1]
            if (key in applicable) all.getValue(key) else match.value
        }
    }

    private fun withoutGlossaryLine(template: String): String {
        val lines = template.split("\n").toMutableList()
        var i = 0
        while (i < lines.size) {
            if (lines[i].trim() == "{{glossaire}}") {
                lines.removeAt(i)
                if (i > 0 && lines[i - 1].trimEnd().endsWith(":")) { lines.removeAt(i - 1); i-- }
            } else i++
        }
        return lines.joinToString("\n")
    }
}
