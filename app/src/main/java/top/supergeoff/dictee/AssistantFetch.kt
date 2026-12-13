package top.supergeoff.dictee

import java.io.File
import java.security.MessageDigest

/** Ce que la récupération fait d'un VTT ou d'un MD de l'assistant. */
enum class FetchAction {
    /** À télécharger. */ DOWNLOAD,
    /** Un fichier local de ce type existe : il n'est jamais remplacé. */ SKIP_LOCAL,
    /** Rien de ce nom sur Drive. */ MISSING,
    /** Plusieurs fichiers de ce nom sur Drive. */ CONFLICT,
    /** Google Document converti : pas de téléchargement direct. */ UNSUPPORTED,
    /** Fichier vide : l'assistant n'a pas fini. */ EMPTY,
    /** Déjà refusé et inchangé depuis (même identifiant, même somme md5). */ UNCHANGED,
}

/** [replace] : le fichier local de ce type est remplacé (l'ancien passe en `.old`) ; seuls « Refaire la synthèse » (le MD) et « Refaire la transcription » (le VTT et le MD) le demandent. */
data class FetchPlanItem(val kind: FileKind, val action: FetchAction, val file: DriveFile?, val replace: Boolean = false)

/** Choix des fichiers à récupérer, provenance et état. Sans dépendance Android. */
object AssistantFetch {
    private val kinds = listOf(FileKind.VTT, FileKind.MD)

    /**
     * Un élément par type de document. Le nom cherché est exactement celui que le message impose à l'assistant :
     * `<Type>-<AAAAMMJJHHMMSS>.vtt` ou `.md`. Un fichier local de ce type n'est jamais remplacé.
     */
    fun plan(
        recording: Recording, remote: List<DriveFile>, issues: List<AssistantIssue>, request: AssistantRequest? = null,
    ): List<FetchPlanItem> = kinds.map { kind ->
        val snapshot = request?.snapshotFor(kind)
        if (kind in recording.phoneFiles && snapshot == null) return@map FetchPlanItem(kind, FetchAction.SKIP_LOCAL, null)
        val fileName = RecordName.fileName(recording.type, recording.name, kind)
        val matching = remote.filter { it.name == fileName && (snapshot == null || DriveFileRef(it.id, it.md5Checksum) !in snapshot) }
        if (matching.size > 1) return@map FetchPlanItem(kind, FetchAction.CONFLICT, null)
        val file = matching.singleOrNull() ?: return@map FetchPlanItem(kind, FetchAction.MISSING, null)
        val action = when {
            file.mimeType?.startsWith("application/vnd.google-apps") == true -> FetchAction.UNSUPPORTED
            file.size <= 0L -> FetchAction.EMPTY
            file.md5Checksum != null && issues.any {
                it.recordingName == recording.name && it.driveFileId == file.id && it.md5Checksum == file.md5Checksum
            } -> FetchAction.UNCHANGED
            else -> FetchAction.DOWNLOAD
        }
        FetchPlanItem(kind, action, file.takeIf { action == FetchAction.DOWNLOAD }, replace = snapshot != null && action == FetchAction.DOWNLOAD)
    }

    /** Instantané des fichiers de ce type de document dans la demande : aucun d'eux ne compte comme le nouveau fichier. Nul : rien à remplacer. */
    private fun AssistantRequest.snapshotFor(kind: FileKind): List<DriveFileRef>? = when (kind) {
        FileKind.MD -> replaceMd
        FileKind.VTT -> replaceVtt
        else -> null
    }

    /** Les `<nom>.md` (ou `<nom>.vtt`) présents sur Drive, à garder dans la demande « Refaire… » : aucun d'eux ne compte comme le nouveau fichier. */
    fun snapshotOf(recording: Recording, remote: List<DriveFile>, kind: FileKind = FileKind.MD): List<DriveFileRef> {
        val fileName = RecordName.fileName(recording.type, recording.name, kind)
        return remote.filter { it.name == fileName }.map { DriveFileRef(it.id, it.md5Checksum) }
    }

    /**
     * Récupération au rafraîchissement : une attente ouverte, ou au moins un fichier local. Un enregistrement dont « Libérer l'espace »
     * a retiré tous les fichiers n'est pas retéléchargé ; le bouton « Vérifier sur Drive » n'a pas cette restriction.
     */
    fun eligibleForRefresh(recording: Recording, local: LocalState): Boolean =
        recording.phoneFiles.isNotEmpty() || local.assistantRequests.any { it.recordingName == recording.name }

    fun originFor(request: AssistantRequest?): DocumentOrigin = when (request?.assistant) {
        Assistant.CLAUDE -> DocumentOrigin.CLAUDE
        Assistant.GEMINI -> DocumentOrigin.GEMINI
        null -> DocumentOrigin.EXTERNAL
    }

    /** « Claude (Drive) », « Gemini (Drive) » ou « Assistant externe » tant que le fichier local est celui qui a été récupéré, sinon null. */
    fun provenanceLabel(fileName: String, localSha256: String?, local: LocalState): String? {
        if (localSha256 == null) return null
        val fetched = local.fetchedDocuments.firstOrNull { it.fileName == fileName && it.sha256 == localSha256 } ?: return null
        return when (fetched.origin) {
            DocumentOrigin.CLAUDE -> "Claude (Drive)"
            DocumentOrigin.GEMINI -> "Gemini (Drive)"
            DocumentOrigin.EXTERNAL -> "Assistant externe"
        }
    }

    /**
     * Ajoute à la liste Drive visible avec `drive.file` les fichiers récupérés qui y sont encore connus par leur preuve d'envoi :
     * sans eux, « Envoyer » croirait le document absent de Drive et en créerait un doublon.
     */
    fun withFetchedEntries(visible: List<DriveFile>, local: LocalState, destination: DriveDestination): List<DriveFile> {
        val extra = local.fetchedDocuments.mapNotNull { doc ->
            val receipt = local.driveReceipts.firstOrNull {
                it.destination == destination && it.fileName == doc.fileName && it.driveFileId == doc.driveFileId
            } ?: return@mapNotNull null
            if (visible.any { it.id == doc.driveFileId }) null else DriveFile(doc.driveFileId, receipt.fileName, 0L)
        }
        return visible + extra
    }

    /** Phrase affichée après « Vérifier sur Drive ». Elle ne cite jamais le contenu d'un fichier. */
    fun summary(items: List<FetchPlanItem>, outcome: FetchOutcome): String {
        val parts = mutableListOf<String>()
        val copied = outcome.fetched.map { it.kind }
        if (copied.isNotEmpty()) {
            parts += when {
                copied.size == 2 -> "Transcription et synthèse copiées depuis Drive."
                else -> "${copied.single().label()} copiée depuis Drive."
            }
        }
        outcome.rejected.forEach {
            parts += if (it.kind == FileKind.VTT) "La transcription de l'assistant est invalide : ${it.reason} Elle n'a pas été copiée."
            else "La synthèse de l'assistant n'a pas été copiée : ${it.reason}"
        }
        outcome.failures.firstOrNull()?.let { parts += "Récupération impossible : $it" }
        if (parts.isNotEmpty()) return parts.joinToString(" ")
        val actions = items.map { it.action }
        return when {
            FetchAction.CONFLICT in actions -> "Plusieurs fichiers portent le même nom dans le dossier Drive."
            FetchAction.UNSUPPORTED in actions ->
                "Un fichier de l'assistant est un Google Document converti. Demande-lui de le déposer en texte, sans conversion."
            FetchAction.EMPTY in actions -> "Un fichier de l'assistant est encore vide."
            actions.all { it == FetchAction.SKIP_LOCAL } -> "La transcription et la synthèse sont déjà sur le téléphone."
            actions.all { it == FetchAction.MISSING || it == FetchAction.SKIP_LOCAL } -> "Aucun fichier de l'assistant sur Drive pour l'instant."
            else -> "Aucun nouveau fichier à copier."
        }
    }

    private fun FileKind.label() = if (this == FileKind.VTT) "Transcription" else "Synthèse"

    /** Enregistre le résultat : documents et preuves d'envoi, raisons des refus, et fin de l'attente quand VTT et MD sont tous deux sur le téléphone. */
    fun apply(local: LocalState, recording: Recording, request: AssistantRequest?, outcome: FetchOutcome, destination: DriveDestination): LocalState {
        val origin = originFor(request)
        var state = local
        for (file in outcome.fetched) {
            state = state.copy(
                fetchedDocuments = state.fetchedDocuments.filterNot { it.fileName == file.fileName } +
                    FetchedDocument(file.fileName, file.driveFileId, file.sha256, origin),
                assistantIssues = state.assistantIssues.filterNot { it.recordingName == recording.name && it.driveFileId == file.driveFileId },
            ).withDriveReceipt(DriveReceipt(destination, file.fileName, file.driveFileId, file.sha256))
        }
        for (rejection in outcome.rejected) {
            state = state.copy(assistantIssues = state.assistantIssues
                .filterNot { it.recordingName == recording.name && it.driveFileId == rejection.file.id } +
                AssistantIssue(recording.name, rejection.file.id, rejection.file.md5Checksum, rejection.reason, rejection.kind))
        }
        outcome.fetched.firstNotNullOfOrNull { f -> f.subject?.takeIf { f.kind == FileKind.MD } }?.let { subject ->
            state = state.copy(recordingSubjects = state.recordingSubjects + (recording.name to subject))
        }
        val arrived = outcome.fetched.map { it.kind }.toSet()
        val replaced = kinds.filter { request?.snapshotFor(it) != null }
        // Un fichier de remplacement déjà copié par une récupération précédente (identifiant absent de l'instantané) compte comme arrivé.
        fun replacementArrived(kind: FileKind): Boolean = kind in arrived || state.fetchedDocuments.any { doc ->
            doc.fileName == RecordName.fileName(recording.type, recording.name, kind) &&
                request?.snapshotFor(kind)?.none { it.id == doc.driveFileId } == true
        }
        val complete = if (replaced.isNotEmpty()) replaced.all(::replacementArrived) else kinds.all { it in recording.phoneFiles || it in arrived }
        return if (complete) state.withoutAssistantRequest(recording.name) else state
    }
}

/** Fichier copié sur le téléphone. [subject] : le titre `# …` d'un MD, s'il en a un. */
data class FetchedFile(val kind: FileKind, val fileName: String, val driveFileId: String, val sha256: String, val subject: String? = null)

/** Fichier de l'assistant refusé, avec la raison affichée sur la fiche. */
data class FetchRejection(val kind: FileKind, val file: DriveFile, val reason: String)

data class FetchOutcome(val fetched: List<FetchedFile>, val rejected: List<FetchRejection>, val failures: List<String>)

/**
 * Télécharge les fichiers de l'assistant et les écrit sur le téléphone, par `.part` / `.old`, sans jamais remplacer un fichier local.
 * Un VTT invalide n'est pas écrit (le MD est quand même traité). Le journal ne reçoit jamais de contenu de fichier.
 */
class AssistantFetchJob(
    private val drive: DriveClient,
    private val store: PhoneStore,
    private val journal: Log,
    private val cacheDir: File,
) {
    fun run(recording: Recording, items: List<FetchPlanItem>): FetchOutcome {
        val fetched = mutableListOf<FetchedFile>()
        val rejected = mutableListOf<FetchRejection>()
        val failures = mutableListOf<String>()
        for (item in items) {
            val file = item.file?.takeIf { item.action == FetchAction.DOWNLOAD } ?: continue
            val fileName = RecordName.fileName(recording.type, recording.name, item.kind)
            val limit = if (item.kind == FileKind.VTT) MAX_VTT_BYTES else MAX_MD_BYTES
            val bytes = try {
                drive.download(file.id, limit)
            } catch (e: DriveException) {
                if (e.message == "Fichier trop volumineux") {
                    reject(rejected, item.kind, file, fileName, "Fichier trop volumineux.")
                } else {
                    journal.error(Source.ASSISTANT, "$fileName : ${e.message}")
                    failures += "$fileName : ${e.message}"
                }
                continue
            } catch (e: java.io.IOException) {
                journal.error(Source.ASSISTANT, "$fileName : ${e.message ?: e.javaClass.simpleName}")
                failures += "$fileName : ${e.message ?: e.javaClass.simpleName}"
                continue
            }
            val invalid = if (item.kind == FileKind.VTT) vttProblem(bytes) else null
            if (invalid != null) {
                reject(rejected, item.kind, file, fileName, invalid)
                continue
            }
            try {
                if (!item.replace && store.list().any { it.fileName == fileName }) {
                    journal.add(Source.ASSISTANT, "$fileName : un fichier local existe déjà, rien n'est remplacé")
                    continue
                }
                write(fileName, bytes, item.replace)
            } catch (e: PhoneStoreException) {
                journal.error(Source.ASSISTANT, "$fileName : ${e.journalText}")
                failures += "$fileName : ${e.message}"
                continue
            }
            fetched += FetchedFile(item.kind, fileName, file.id, sha256(bytes), if (item.kind == FileKind.MD) RecordingSubject.fromBytes(bytes) else null)
            journal.add(Source.ASSISTANT, "$fileName copié depuis Drive")
        }
        return FetchOutcome(fetched, rejected, failures)
    }

    private fun reject(into: MutableList<FetchRejection>, kind: FileKind, file: DriveFile, fileName: String, reason: String) {
        into += FetchRejection(kind, file, reason)
        journal.error(Source.ASSISTANT, "$fileName non copié : $reason")
    }

    /** Raison pour laquelle ce VTT n'est pas écrit : le contrôle WebVTT existant, puis l'UTF-8 (un octet invalide a déjà été remplacé à la lecture). */
    private fun vttProblem(bytes: ByteArray): String? {
        if (String(bytes, Charsets.UTF_8).contains('�')) return "Le VTT n'est pas de l'UTF-8 valide."
        return try {
            WebVtt.parse(bytes)
            null
        } catch (e: VttFormatException) {
            e.message
        }
    }

    private fun write(fileName: String, bytes: ByteArray, replace: Boolean) {
        val temp = File.createTempFile("assistant-", ".tmp", cacheDir)
        try {
            temp.writeBytes(bytes)
            store.writeGuarded(fileName, temp, replace) { promote -> promote() }
        } finally {
            temp.delete()
        }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_VTT_BYTES = 5 * 1024 * 1024
        const val MAX_MD_BYTES = 1024 * 1024
    }
}
