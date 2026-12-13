package top.supergeoff.dictee

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.FileOutputStream
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.NoSuchFileException

/** Thème de l'interface, choisi dans les réglages. */
enum class ThemeChoice { LIGHT, DARK, SYSTEM }

/** Origine d'un dossier Drive connu : créé par l'app, ou choisi par l'utilisateur dans le sélecteur. */
enum class FolderOrigin { CREATED, PICKED }

/** Dossier Drive déjà utilisé, proposé à nouveau. */
data class KnownFolder(val id: String, val name: String, val origin: FolderOrigin)

/** Étape de traitement d'un enregistrement, dont l'erreur est gardée jusqu'à une réussite. */
enum class Step { RECOVER, SEND }

/**
 * Reste du traitement par serveur, supprimé en version 11 : [abandonedRecordings] porte les enregistrements dont une tâche de transcription
 * ou de synthèse était encore en cours.
 */
data class LegacyMigration(val abandonedRecordings: List<String>)

/** État local tenu dans `state.json`, version 11. */
data class LocalState(
    val deviceAddress: String? = null,
    val deviceName: String? = null,
    val boxList: List<ListItem.Entry> = emptyList(),
    val phoneTreeUri: String? = null,
    val driveEnabled: Boolean = false,
    /** Adresse du compte Google autorisé, nécessaire pour révoquer l'accès. */
    val driveAccount: String? = null,
    val knownFolders: List<KnownFolder> = emptyList(),
    val chosenFolderId: String? = null,
    val errors: Map<String, Map<Step, String>> = emptyMap(),   // nom → étape → dernière erreur
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    /** Sujet de chaque enregistrement : le titre que l'assistant a placé en tête du MD. */
    val recordingSubjects: Map<String, String> = emptyMap(),
    /** Prompt de synthèse choisi par l'utilisateur ; null suit le prompt par défaut. */
    val synthesisPrompt: String? = null,
    /** Profils de synthèse nommés, choisis au lancement d'un traitement ; le prompt ci-dessus reste le profil « Standard ». */
    val synthesisProfiles: List<SynthesisProfile> = emptyList(),
    /** Dernier profil choisi au lancement, présélectionné la fois suivante ; null pour « Standard ». */
    val lastProfile: String? = null,
    /** Glossaire transmis à l'assistant, une entrée par ligne. */
    val glossary: String = "",
    val driveSendChoice: DriveSendChoice = DriveSendChoice.ALL_FILES,
    val driveReceipts: List<DriveReceipt> = emptyList(),
    /** Dernière lecture du boîtier, valeurs brutes conservées ; null avant la première lecture. */
    val boxStatus: BoxStatus? = null,
    /** Carnet des noms de locuteurs, le plus récent en tête ; absent d'une version antérieure, il est vide. */
    val speakerNames: List<SpeakerName> = emptyList(),
    /** Modèles de message des assistants ; une valeur absente suit le modèle par défaut. Absent d'une version antérieure à 10, il est vide. */
    val assistantTemplates: AssistantTemplates = AssistantTemplates(),
    /** Traitements lancés dans Chrome et pas encore terminés, au plus un par enregistrement. Ce n'est pas la file serveur. */
    val assistantRequests: List<AssistantRequest> = emptyList(),
    /** Assistant du bouton « Traiter », celui des gestes et du toast « Refaire la synthèse ». */
    val defaultAssistant: Assistant = Assistant.CLAUDE,
    /** La feuille « Comment ça marche » ne s'ouvre plus d'elle-même avant le premier lancement. */
    val assistantHelpSeen: Boolean = false,
    /** VTT et MD copiés depuis Drive, avec l'assistant qui les a demandés quand l'appli le sait. */
    val fetchedDocuments: List<FetchedDocument> = emptyList(),
    /** Fichier de l'assistant refusé à la récupération, avec la raison affichée sur la fiche. */
    val assistantIssues: List<AssistantIssue> = emptyList(),
    /**
     * Ce que la lecture d'un état antérieur à la version 11 a laissé derrière elle. Jamais écrit : il disparaît dès que l'état
     * est réécrit en version 11, après le nettoyage fait par l'application.
     */
    val legacyMigration: LegacyMigration? = null,
) {
    /** Prompt de synthèse en vigueur. */
    val effectiveSynthesisPrompt: String get() = synthesisPrompt ?: DEFAULT_SYNTHESIS_PROMPT

    /** Prompt du profil [profile] ; le prompt standard quand le nom est nul ou ne correspond à aucun profil. */
    fun promptFor(profile: String?): String = synthesisProfiles.firstOrNull { it.name == profile }?.prompt ?: effectiveSynthesisPrompt

    /** Choix proposés au lancement : « Standard », puis les profils dans l'ordre. */
    val profileChoices: List<String> get() = listOf(SynthesisProfiles.STANDARD) + synthesisProfiles.map { it.name }

    /** Ouvre l'attente d'un enregistrement ; une attente déjà ouverte pour lui est remplacée. */
    fun withAssistantRequest(request: AssistantRequest): LocalState = copy(
        assistantRequests = assistantRequests.filterNot { it.recordingName == request.recordingName } + request,
    )

    fun withoutAssistantRequest(recordingName: String): LocalState =
        if (assistantRequests.none { it.recordingName == recordingName }) this
        else copy(assistantRequests = assistantRequests.filterNot { it.recordingName == recordingName })

    /** Ferme les attentes dont l'enregistrement a désormais son VTT et son MD sur le téléphone, quelle qu'en soit la provenance. */
    fun withoutCompletedAssistantRequests(recordings: List<Recording>): LocalState {
        val done = recordings.filter { FileKind.VTT in it.phoneFiles && FileKind.MD in it.phoneFiles }.map { it.name }.toSet()
        // Une demande « Refaire la synthèse » ou « Refaire la transcription » part d'un VTT et d'un MD déjà présents : elle se ferme à l'arrivée du nouveau MD.
        fun closed(request: AssistantRequest) = request.recordingName in done && request.replaceMd == null && request.replaceVtt == null
        return if (assistantRequests.none(::closed)) this
        else copy(assistantRequests = assistantRequests.filterNot(::closed))
    }

    /** Retire l'attente et le problème d'un enregistrement. Les documents déjà récupérés restent : ils décrivent des fichiers locaux. */
    fun withoutAssistantData(recordingName: String): LocalState = copy(
        assistantRequests = assistantRequests.filterNot { it.recordingName == recordingName },
        assistantIssues = assistantIssues.filterNot { it.recordingName == recordingName },
    )

    /** Remplace la preuve d'envoi du même nom vers la même destination. */
    fun withoutDriveReceipt(destination: DriveDestination, fileName: String): LocalState = copy(
        driveReceipts = driveReceipts.filterNot { it.destination == destination && it.fileName == fileName },
    )

    /** Retire les preuves d'envoi de ces fichiers Drive, quelle que soit leur destination. */
    fun withoutDriveReceipts(fileIds: Set<String>): LocalState = copy(
        driveReceipts = driveReceipts.filterNot { it.driveFileId in fileIds },
    )

    fun withDriveReceipt(receipt: DriveReceipt): LocalState = copy(
        driveReceipts = driveReceipts.filterNot {
            it.destination == receipt.destination && it.fileName == receipt.fileName
        } + receipt,
    )

    /** Ajoute l'erreur de cette étape, ou remplace celle qu'elle avait déjà pour ce nom. */
    fun withError(name: String, step: Step, message: String): LocalState =
        copy(errors = errors + (name to (errors[name].orEmpty() + (step to message))))

    /** Retire l'erreur de cette étape ; le nom disparaît quand il ne lui reste aucune erreur. */
    fun withoutError(name: String, step: Step): LocalState {
        val steps = errors[name]?.minus(step) ?: return this
        return copy(errors = if (steps.isEmpty()) errors - name else errors + (name to steps))
    }

    /** Retire l'erreur de cette étape pour tous les noms. */
    fun withoutErrors(step: Step): LocalState = errors.keys.fold(this) { state, name -> state.withoutError(name, step) }
}

/** Applique [change] à l'état, de façon atomique. Vrai si l'état a changé, donc s'il faut l'écrire sur le disque. */
internal fun MutableStateFlow<LocalState>.updateChanged(change: (LocalState) -> LocalState): Boolean {
    var changed = false
    update { old -> change(old).also { changed = it != old } }   // si le CAS rejoue le calcul, le dernier tour décide
    return changed
}

/** L'écriture a échoué avant publication certaine de l'état. */
internal class LocalStateWriteNotPublishedException(cause: Exception? = null) :
    IOException("Impossible de remplacer state.json", cause)

/** Lit et écrit `state.json`. */
class LocalStateStore(private val file: File, private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) }) {

    /** Lit l'état sans modifier le fichier en cas d'erreur de lecture ou de contenu. */
    @Synchronized
    fun load(): LocalState {
        val content = try {
            file.readText()
        } catch (e: FileNotFoundException) {
            // exists() retourne aussi false en cas d'accès interdit. Seul ENOENT confirme l'absence.
            try {
                Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
            } catch (_: NoSuchFileException) {
                return LocalState()
            }
            throw e
        }
        val json = JSONObject(content)
        return if (json.has("version")) read(json) else migrate(json)
    }

    /** Écrit l'état dans `state.json.tmp`, puis le renomme sur `state.json`. */
    fun save(state: LocalState) = write(state, markPreparationFailure = false)

    internal fun saveForRepository(state: LocalState) = write(state, markPreparationFailure = true)

    @Synchronized
    private fun write(state: LocalState, markPreparationFailure: Boolean) {
        val json = try { prepareJson(state) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { if (markPreparationFailure) throw LocalStateWriteNotPublishedException(e) else throw e }
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(tmp).use { output ->
                output.write(json.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (e: Exception) { throw LocalStateWriteNotPublishedException(e) }
        // Une exception pendant le renommage ne garantit pas que celui-ci n'a pas eu lieu.
        if (!rename(tmp, file)) throw LocalStateWriteNotPublishedException()
    }

    private fun prepareJson(state: LocalState): String {
        val json = JSONObject()
            .put("version", VERSION)
            .put("deviceAddress", state.deviceAddress ?: JSONObject.NULL)
            .put("deviceName", state.deviceName ?: JSONObject.NULL)
            .put("boxList", JSONArray().apply {
                state.boxList.forEach { put(JSONObject().put("name", it.name).put("size", it.size).put("flag", it.flag)) }
            })
            .put("phoneTreeUri", state.phoneTreeUri ?: JSONObject.NULL)
            .put("driveEnabled", state.driveEnabled)
            .put("driveAccount", state.driveAccount ?: JSONObject.NULL)
            .put("knownFolders", JSONArray().apply {
                state.knownFolders.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("origin", it.origin.name)) }
            })
            .put("chosenFolderId", state.chosenFolderId ?: JSONObject.NULL)
            .put("errors", JSONObject().apply {
                state.errors.forEach { (name, steps) ->
                    put(name, JSONObject().apply { steps.forEach { (step, message) -> put(step.name, message) } })
                }
            })
            .put("theme", state.theme.name)
            .put("recordingSubjects", JSONObject().apply { state.recordingSubjects.forEach { (name, subject) -> put(name, subject) } })
            .put("synthesisPrompt", state.synthesisPrompt ?: JSONObject.NULL)
            .put("synthesisProfiles", JSONArray().apply {
                state.synthesisProfiles.forEach { put(JSONObject().put("name", it.name).put("prompt", it.prompt)) }
            })
            .put("lastProfile", state.lastProfile ?: JSONObject.NULL)
            .put("glossary", state.glossary)
            .put("driveSendChoice", state.driveSendChoice.name)
            .put("driveReceipts", JSONArray().apply {
                state.driveReceipts.forEach { receipt ->
                    put(JSONObject()
                        .put("destination", JSONObject().put("account", receipt.destination.account).put("folderId", receipt.destination.folderId))
                        .put("fileName", receipt.fileName)
                        .put("driveFileId", receipt.driveFileId)
                        .put("sha256", receipt.sha256))
                }
            })
            .put("boxStatus", state.boxStatus?.let { status -> JSONObject()
                .put("batteryPercent", status.batteryPercent)
                .put("totalMb", status.totalMb)
                .put("freeMb", status.freeMb)
                .put("noise", status.noise)
                .put("segmentDuration", status.segmentDuration)
                .put("backlight", status.backlight)
            } ?: JSONObject.NULL)
            .put("speakerNames", JSONArray().apply {
                state.speakerNames.forEach { put(JSONObject().put("name", it.name).put("lastUsedAt", it.lastUsedAt)) }
            })
            .put("defaultAssistant", state.defaultAssistant.name)
            .put("assistantHelpSeen", state.assistantHelpSeen)
            .put("assistantTemplates", JSONObject()
                .put("claude", state.assistantTemplates.claude ?: JSONObject.NULL)
                .put("gemini", state.assistantTemplates.gemini ?: JSONObject.NULL)
                .put("claudeSummary", state.assistantTemplates.claudeSummary ?: JSONObject.NULL)
                .put("geminiSummary", state.assistantTemplates.geminiSummary ?: JSONObject.NULL)
                .put("claudeBatch", state.assistantTemplates.claudeBatch ?: JSONObject.NULL)
                .put("geminiBatch", state.assistantTemplates.geminiBatch ?: JSONObject.NULL))
            .put("assistantRequests", JSONArray().apply {
                state.assistantRequests.forEach {
                    put(JSONObject().put("recordingName", it.recordingName).put("assistant", it.assistant.name)
                        .put("requestedAtMillis", it.requestedAtMillis)
                        .put("replaceMd", refsJson(it.replaceMd))
                        .put("replaceVtt", refsJson(it.replaceVtt)))
                }
            })
            .put("fetchedDocuments", JSONArray().apply {
                state.fetchedDocuments.forEach {
                    put(JSONObject().put("fileName", it.fileName).put("driveFileId", it.driveFileId)
                        .put("sha256", it.sha256).put("origin", it.origin.name))
                }
            })
            .put("assistantIssues", JSONArray().apply {
                state.assistantIssues.forEach {
                    put(JSONObject().put("recordingName", it.recordingName).put("driveFileId", it.driveFileId)
                        .put("md5Checksum", it.md5Checksum ?: JSONObject.NULL).put("reason", it.reason).put("kind", it.kind.name))
                }
            })
        return json.toString(2)
    }

    private fun read(json: JSONObject): LocalState {
        val version = json.getInt("version")
        return LocalState(
            deviceAddress = json.stringOrNull("deviceAddress"),
            deviceName = json.stringOrNull("deviceName"),
            boxList = json.arrayOrNull("boxList")?.let { readBoxList(it) }.orEmpty(),
            phoneTreeUri = json.stringOrNull("phoneTreeUri"),
            driveEnabled = json.booleanOr("driveEnabled", false),
            driveAccount = json.stringOrNull("driveAccount"),
            knownFolders = json.arrayOrNull("knownFolders")?.let { readKnownFolders(it) }.orEmpty(),
            chosenFolderId = json.stringOrNull("chosenFolderId"),
            errors = json.objectOrNull("errors")?.let { readErrors(it) }.orEmpty(),
            theme = json.stringOrNull("theme").toEnumOr(ThemeChoice.SYSTEM),
            recordingSubjects = if (version >= 5) json.objectOrNull("recordingSubjects")?.let { subjects ->
                subjects.keys().asSequence().mapNotNull { name -> subjects.stringOrNull(name)?.let { name to it } }.toMap()
            }.orEmpty() else emptyMap(),
            synthesisPrompt = if (version >= 11) json.stringOrNull("synthesisPrompt") else legacyPrompt(json, version),
            synthesisProfiles = json.arrayOrNull("synthesisProfiles")?.let { array ->
                List(array.length()) { i -> array.getJSONObject(i).let { SynthesisProfile(it.getString("name"), it.getString("prompt")) } }
            }.orEmpty(),
            lastProfile = json.stringOrNull("lastProfile"),
            glossary = if (version >= 11) json.stringOrNull("glossary").orEmpty() else legacyGlossary(json),
            driveSendChoice = if (version >= 7) {
                val choiceName = json.getString("driveSendChoice")
                DriveSendChoice.entries.firstOrNull { it.name == choiceName }
                    ?: throw JSONException("Choix d'envoi Drive inconnu : $choiceName")
            } else DriveSendChoice.ALL_FILES,
            driveReceipts = if (version >= 7) {
                val receipts = json.getJSONArray("driveReceipts")
                List(receipts.length()) { i ->
                    val receipt = receipts.getJSONObject(i)
                    val destination = receipt.getJSONObject("destination")
                    DriveReceipt(DriveDestination(destination.getString("account"), destination.getString("folderId")),
                        receipt.getString("fileName"), receipt.getString("driveFileId"), receipt.getString("sha256"))
                }
            } else emptyList(),
            boxStatus = if (version >= 8) readBoxStatus(json) else null,
            speakerNames = if (version >= 9) json.arrayOrNull("speakerNames")?.let { readSpeakerNames(it) }.orEmpty()
            else emptyList(),
            assistantTemplates = if (version >= 10) readAssistantTemplates(json.getJSONObject("assistantTemplates")) else AssistantTemplates(),
            defaultAssistant = json.stringOrNull("defaultAssistant")?.let { name ->
                Assistant.entries.firstOrNull { it.name == name } ?: throw JSONException("Assistant par défaut inconnu : $name")
            } ?: Assistant.CLAUDE,
            assistantHelpSeen = json.booleanOr("assistantHelpSeen", false),
            assistantRequests = if (version >= 10) json.getJSONArray("assistantRequests").let { readAssistantRequests(it) } else emptyList(),
            fetchedDocuments = if (version >= 10) json.getJSONArray("fetchedDocuments").let { readFetchedDocuments(it) } else emptyList(),
            assistantIssues = if (version >= 10) json.getJSONArray("assistantIssues").let { readAssistantIssues(it) } else emptyList(),
            legacyMigration = if (version < 11) LegacyMigration(abandonedRecordings(json)) else null,
        )
    }

    /** Prompt de synthèse des réglages de la version 10 ; le prompt par défaut, ancien ou actuel, reste le défaut (null). */
    private fun legacyPrompt(json: JSONObject, version: Int): String? {
        if (version < 4) return null
        val prompt = json.objectOrNull("synthesisSettings")?.stringOrNull("prompt") ?: return null
        return prompt.takeUnless { it.isBlank() || it == DEFAULT_SYNTHESIS_PROMPT || it == PREVIOUS_DEFAULT_SYNTHESIS_PROMPT }
    }

    private fun legacyGlossary(json: JSONObject): String =
        json.objectOrNull("transcriptionSettings")?.stringOrNull("glossary").orEmpty()

    /** Enregistrements dont une tâche de transcription ou de synthèse n'était ni terminée, ni échouée, ni annulée. */
    private fun abandonedRecordings(json: JSONObject): List<String> {
        val tasks = json.arrayOrNull("transcriptionTasks") ?: return emptyList()
        return (0 until tasks.length()).mapNotNull { i ->
            val task = tasks.optJSONObject(i) ?: return@mapNotNull null
            task.stringOrNull("recordingName")?.takeIf { task.stringOrNull("phase") !in FINISHED_TASK_PHASES }
        }.distinct()
    }

    /** Un modèle est du texte ou null ; tout autre contenu (nombre, objet) fait échouer le chargement. */
    private fun readTemplate(o: JSONObject, key: String): String? {
        if (!o.has(key)) throw JSONException("Modèle d'assistant absent : $key")
        val value = o.get(key)
        return if (value == JSONObject.NULL) null else value as? String ?: throw JSONException("Modèle d'assistant invalide : $key")
    }

    /** Les modèles complets existent depuis la version 10 ; les variantes « synthèse seule » et « lot » sont facultatives. */
    private fun readAssistantTemplates(o: JSONObject) = AssistantTemplates(
        claude = readTemplate(o, "claude"), gemini = readTemplate(o, "gemini"),
        claudeSummary = readOptionalTemplate(o, "claudeSummary"), geminiSummary = readOptionalTemplate(o, "geminiSummary"),
        claudeBatch = readOptionalTemplate(o, "claudeBatch"), geminiBatch = readOptionalTemplate(o, "geminiBatch"),
    )

    private fun readOptionalTemplate(o: JSONObject, key: String): String? = if (o.has(key)) readTemplate(o, key) else null

    private fun <E : Enum<E>> enumNamed(values: Array<E>, name: String, what: String): E =
        values.firstOrNull { it.name == name } ?: throw JSONException("$what inconnu : $name")

    private fun readAssistantRequests(array: JSONArray): List<AssistantRequest> = List(array.length()) { i ->
        val o = array.getJSONObject(i)
        AssistantRequest(o.getString("recordingName"), enumNamed(Assistant.entries.toTypedArray(), o.getString("assistant"), "Assistant"),
            o.getLong("requestedAtMillis"), readRefs(o.arrayOrNull("replaceMd")), readRefs(o.arrayOrNull("replaceVtt")))
    }

    private fun refsJson(refs: List<DriveFileRef>?): Any = refs?.let {
        JSONArray().apply { it.forEach { ref -> put(JSONObject().put("id", ref.id).put("md5Checksum", ref.md5Checksum ?: JSONObject.NULL)) } }
    } ?: JSONObject.NULL

    private fun readRefs(refs: JSONArray?): List<DriveFileRef>? = refs?.let {
        List(it.length()) { j -> it.getJSONObject(j).let { o -> DriveFileRef(o.getString("id"), o.stringOrNull("md5Checksum")) } }
    }

    private fun readFetchedDocuments(array: JSONArray): List<FetchedDocument> = List(array.length()) { i ->
        val o = array.getJSONObject(i)
        FetchedDocument(o.getString("fileName"), o.getString("driveFileId"), o.getString("sha256"),
            enumNamed(DocumentOrigin.entries.toTypedArray(), o.getString("origin"), "Origine de document"))
    }

    private fun readAssistantIssues(array: JSONArray): List<AssistantIssue> = List(array.length()) { i ->
        val o = array.getJSONObject(i)
        AssistantIssue(o.getString("recordingName"), o.getString("driveFileId"),
            if (o.isNull("md5Checksum")) null else o.getString("md5Checksum"), o.getString("reason"),
            enumNamed(FileKind.entries.toTypedArray(), o.getString("kind"), "Type de document"))
    }

    private fun readSpeakerNames(array: JSONArray): List<SpeakerName> = List(array.length()) { i ->
        val o = array.getJSONObject(i)
        SpeakerName(o.getString("name"), o.getLong("lastUsedAt"))
    }

    /** Une valeur nulle reste une absence de lecture ; un champ absent ou tout autre contenu invalide fait échouer le chargement. */
    private fun readBoxStatus(json: JSONObject): BoxStatus? {
        if (!json.has("boxStatus")) throw JSONException("Champ boxStatus absent en version 8")
        if (json.isNull("boxStatus")) return null
        val o = json.getJSONObject("boxStatus")
        val battery = o.getInt("batteryPercent")
        val totalMb = o.getLong("totalMb")
        val freeMb = o.getLong("freeMb")
        val noise = o.getInt("noise")
        val segmentDuration = o.getInt("segmentDuration")
        val backlight = o.getInt("backlight")
        if (battery !in 0..100 || totalMb !in 0..0xffff_ffffL || freeMb !in 0..0xffff_ffffL ||
            noise !in 0..0xff || segmentDuration !in 0..0xff || backlight !in 0..0xff)
            throw JSONException("État du boîtier hors plage : batterie $battery, capacité $totalMb, libre $freeMb, " +
                "bruit $noise, segments $segmentDuration, rétro-éclairage $backlight")
        return BoxStatus(battery, totalMb, freeMb, noise, segmentDuration, backlight)
    }

    /** Reprise de la 0.1.5 : boîtier et nom gardés, dossier Drive devenu dossier connu, enregistrements abandonnés. */
    private fun migrate(json: JSONObject): LocalState {
        val state = LocalState(
            deviceAddress = json.stringOrNull("deviceAddress"),
            deviceName = json.stringOrNull("deviceName"),
        )
        val folderId = json.stringOrNull("driveFolderId") ?: return state
        val origin = if (json.booleanOr("driveFolderPicked", false)) FolderOrigin.PICKED else FolderOrigin.CREATED
        return state.copy(
            driveEnabled = true,
            knownFolders = listOf(KnownFolder(folderId, json.stringOrNull("driveFolderName") ?: "dictee", origin)),
            chosenFolderId = folderId,
        )
    }

    private fun readBoxList(array: JSONArray): List<ListItem.Entry> = List(array.length()) { i ->
        val o = array.getJSONObject(i)
        ListItem.Entry(o.getString("name"), o.getLong("size"), o.intOr("flag", -1))
    }

    private fun readKnownFolders(array: JSONArray): List<KnownFolder> = List(array.length()) { i ->
        val o = array.getJSONObject(i)
        KnownFolder(o.getString("id"), o.getString("name"), o.stringOrNull("origin").toEnumOr(FolderOrigin.CREATED))
    }

    /** Les noms et les étapes inconnus sont ignorés, de même que les erreurs sans message. */
    private fun readErrors(obj: JSONObject): Map<String, Map<Step, String>> {
        val errors = mutableMapOf<String, Map<Step, String>>()
        for (name in obj.keys()) {
            val steps = obj.objectOrNull(name) ?: continue
            val byStep = mutableMapOf<Step, String>()
            for (stepName in steps.keys()) {
                val step = runCatching { Step.valueOf(stepName) }.getOrNull() ?: continue
                byStep[step] = steps.stringOrNull(stepName) ?: continue
            }
            if (byStep.isNotEmpty()) errors[name] = byStep
        }
        return errors
    }

    private companion object {
        const val VERSION = 11
        val FINISHED_TASK_PHASES = setOf("COMPLETED", "FAILED", "CANCELLED")
    }
}

/** État de la lecture initiale, qui peut être relancée après un échec. */
sealed interface LocalStateInitialization {
    data object Loading : LocalStateInitialization
    data object Ready : LocalStateInitialization
    data class Failed(val error: Exception) : LocalStateInitialization
}

/** Une file unique applique les transformations et écrit hors du thread appelant. */
class LocalStateRepository(
    private val store: LocalStateStore,
    private val load: () -> LocalState = { store.load() },
    private val onSaveError: (Exception) -> Unit = {},
) {
    private data class Change(
        val transform: (LocalState) -> LocalState,
        val forceSave: Boolean,
        val initialization: CompletableDeferred<LocalState>,
        val result: CompletableDeferred<Result<LocalState>>,
    )

    private val mutableState = MutableStateFlow<LocalState?>(null)
    /** Null jusqu'à la fin du chargement, puis uniquement des états enregistrés. */
    val state: StateFlow<LocalState?> = mutableState.asStateFlow()
    private val mutableInitialization = MutableStateFlow<LocalStateInitialization>(LocalStateInitialization.Loading)
    val initialization: StateFlow<LocalStateInitialization> = mutableInitialization.asStateFlow()
    private val initializationLock = Any()
    private var initialized = CompletableDeferred<LocalState>()
    private val queue = Channel<Change>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        launchLoad(initialized)
        scope.launch {
            for (change in queue) {
                val result = try {
                    change.initialization.await()
                    val old = checkNotNull(mutableState.value)
                    val next = change.transform(old)
                    if (change.forceSave || next != old) {
                        store.saveForRepository(next)
                        mutableState.value = next
                    }
                    Result.success(next)
                } catch (e: Exception) {
                    if (!change.forceSave) {
                        try { onSaveError(e) } catch (_: Exception) { }
                    }
                    Result.failure(e)
                }
                change.result.complete(result)
            }
        }
    }

    private fun launchLoad(attempt: CompletableDeferred<LocalState>) {
        scope.launch {
            try {
                val loaded = load()
                synchronized(initializationLock) {
                    mutableState.value = loaded
                    mutableInitialization.value = LocalStateInitialization.Ready
                    attempt.complete(loaded)
                }
            } catch (e: Exception) {
                synchronized(initializationLock) {
                    mutableInitialization.value = LocalStateInitialization.Failed(e)
                    attempt.completeExceptionally(e)
                }
            }
        }
    }

    /** Relance uniquement une lecture échouée, sans réinitialiser ni écrire les données. */
    fun retryInitialization(): Boolean = synchronized(initializationLock) {
        if (mutableInitialization.value !is LocalStateInitialization.Failed) return@synchronized false
        val attempt = CompletableDeferred<LocalState>()
        initialized = attempt
        mutableInitialization.value = LocalStateInitialization.Loading
        launchLoad(attempt)
        true
    }

    /** Attend la tentative en cours, ou propage son erreur sans exécuter l'opération. */
    suspend fun awaitInitialized(): LocalState {
        val attempt = synchronized(initializationLock) { initialized }
        attempt.await()
        return checkNotNull(mutableState.value)
    }

    /** L'enregistrement est mis en file avant le retour, sans attendre le disque. */
    fun update(change: (LocalState) -> LocalState): Deferred<Result<LocalState>> = enqueue(change, false)

    /** Attend l'écriture et propage son erreur, y compris pour un état inchangé. */
    suspend fun updateDurably(change: (LocalState) -> LocalState): LocalState =
        enqueue(change, true).await().getOrThrow()

    private fun enqueue(change: (LocalState) -> LocalState, forceSave: Boolean): Deferred<Result<LocalState>> {
        val result = CompletableDeferred<Result<LocalState>>()
        synchronized(initializationLock) {
            check(queue.trySend(Change(change, forceSave, initialized, result)).isSuccess)
        }
        return result
    }
}

/** Valeur d'une clé texte, ou null si elle est absente ou nulle. */
private fun JSONObject.stringOrNull(key: String): String? =
    if (isNull(key)) null else getString(key)

private fun JSONObject.booleanOr(key: String, default: Boolean): Boolean =
    if (isNull(key)) default else getBoolean(key)

private fun JSONObject.intOr(key: String, default: Int): Int =
    if (isNull(key)) default else getInt(key)

private fun JSONObject.arrayOrNull(key: String): JSONArray? =
    if (isNull(key)) null else getJSONArray(key)

private fun JSONObject.objectOrNull(key: String): JSONObject? =
    if (isNull(key)) null else getJSONObject(key)

/** Énumération lue par son nom, ou [default] quand le nom est absent ou inconnu. */
private inline fun <reified T : Enum<T>> String?.toEnumOr(default: T): T =
    enumValues<T>().firstOrNull { it.name == this } ?: default

/** Sérialise les transferts et marque durablement un MP3 avant de pouvoir l'écrire.
 * La création d'une tâche lisant un MP3 partage ce verrou ; une tâche active protège ensuite son enregistrement. */
class RecoverySafety(private val repository: LocalStateRepository) {
    private val transferMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun <T> withTransferLock(block: suspend () -> T): T = locked(block)

    /** [onWaited] est appelé quand l'attente du verrou dépasse [waitThresholdMs], avant l'exécution de [block]. */
    suspend fun <T> withTransferLock(waitThresholdMs: Long, onWaited: () -> Unit, block: suspend () -> T): T =
        locked(block, waitThresholdMs, onWaited)

    private suspend fun <T> locked(block: suspend () -> T, waitThresholdMs: Long? = null, onWaited: (() -> Unit)? = null): T {
        repository.awaitInitialized()
        val started = System.currentTimeMillis()
        transferMutex.lock()
        if (waitThresholdMs != null && System.currentTimeMillis() - started > waitThresholdMs) onWaited?.invoke()
        try { return block() } finally { transferMutex.unlock() }
    }

    suspend fun begin(name: String) {
        try {
            repository.updateDurably { it.withError(name, Step.RECOVER, "Récupération interrompue ou en cours") }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw RecoveryGuardException(e)
        }
    }

    /** Comme [finish], mais l'état est écrit sur le disque avant le retour, et un échec d'écriture devient une [RecoveryGuardException]. */
    suspend fun finishDurably(result: RecoveryResult) {
        try {
            repository.updateDurably { state ->
                when (result) {
                    is RecoveryResult.Ok -> state.withoutError(result.name, Step.RECOVER)
                    is RecoveryResult.Failed -> state.withError(result.name, Step.RECOVER, result.reason)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { throw RecoveryGuardException(e) }
    }

    suspend fun finish(result: RecoveryResult) {
        repository.update { state ->
            when (result) {
                is RecoveryResult.Ok -> state.withoutError(result.name, Step.RECOVER)
                is RecoveryResult.Failed -> state.withError(result.name, Step.RECOVER, result.reason)
            }
        }.await()
    }
}

class RecoveryGuardException(cause: Exception) : IOException("Impossible de sécuriser la récupération : ${cause.message}", cause)

/** Le modèle et les autres composants reçoivent le même dépôt. */
class AppLocalState(val repository: LocalStateRepository) {
    fun setTheme(theme: ThemeChoice) = repository.update { it.copy(theme = theme) }
}
