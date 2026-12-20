package top.supergeoff.dictee

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/** État affiché par les écrans : tout ce qu'ils lisent, réuni par [AppModel]. */
data class UiState(
    val local: LocalState = LocalState(),
    val initialized: Boolean = true,
    val initializationError: String? = null,
    val recordings: List<Recording> = emptyList(),
    val link: LinkStatus = LinkStatus.NONE,
    val refreshing: Boolean = false,
    val recovering: Boolean = false,
    val sending: Boolean = false,
    val recovery: Progress? = null,
    val send: Progress? = null,
    val driveSendRequest: DriveSendRequest? = null,
    val deletionRequest: UnifiedDeletionPlan? = null,
    val deleting: Boolean = false,
    val notice: String? = null,
    val settingBox: Boolean = false,      // écriture d'un réglage du boîtier en cours
    val boxStatusFresh: Boolean = false,  // lecture de la liaison courante correspondant au boîtier associé
    val phoneFolder: String? = null,      // chemin affiché, null sans dossier
    val phoneFolderOk: Boolean = false,
    val phoneRevision: Long = 0,
    val documentHashes: Map<String, String> = emptyMap(),
    val drive: DriveListing? = null,      // null si Drive est désactivé ou illisible
    val busy: Busy = Busy(),
    val message: String? = null,
    val noticeAction: NoticeAction? = null,
    val lastGoogleDenial: GoogleDenial? = null,
    val help: HelpSheet? = null,
    /** Vrai quand un parcours demande d'ouvrir les réglages de Drive ; l'écran le consomme avec [AppModel.dismissSettingsRequest]. */
    val settingsRequest: Boolean = false,
) {
    /** Enregistrements du boîtier à récupérer. */
    val toRecover: List<Recording>
        get() = Recordings.toRecover(recordings, drive)

    /** Enregistrements à envoyer : aucun si Drive est désactivé. */
    val toSend: List<Recording>
        get() = if (local.driveEnabled) Recordings.toSendCurrent(recordings, drive, local, documentHashes) else emptyList()
}

/** Action proposée avec une notice : « Refaire la synthèse avec <assistant> » après un renommage de locuteurs. */
data class NoticeAction(val label: String, val recordingName: String, val assistant: Assistant)

/**
 * Suit une étape asynchrone du parcours : [start] quand le travail commence vraiment, [finish] quand il se termine, quelle qu'en soit
 * l'issue (le parcours reprend alors), [resume] pour relancer le parcours après un accord Google demandé en cours d'étape.
 */
class StepHook(val start: () -> Unit, val finish: () -> Unit, val resume: () -> Unit)

/** Feuille « Comment ça marche » : [canContinue] vrai avant un premier lancement, faux quand elle s'ouvre depuis l'icône « ? ». */
data class HelpSheet(val canContinue: Boolean)

internal fun recordingListPresentation(recording: Recording, ui: UiState): PipelinePresentation =
    RecordingPipeline.calculate(PipelineInput(recording, ui.local, ui.busy, ui.drive,
        ui.link == LinkStatus.CONNECTED && !ui.recovering, ui.documentHashes))

/** État à afficher avant que les écrans puissent lire l'état local. */
internal fun initialUiState(local: LocalState?, initialization: LocalStateInitialization): UiState? =
    when (initialization) {
        LocalStateInitialization.Loading -> UiState(initialized = false)
        is LocalStateInitialization.Failed -> UiState(
            initialized = false,
            initializationError = initialization.error.message ?: initialization.error.javaClass.simpleName,
        )
        LocalStateInitialization.Ready -> if (local == null) UiState(initialized = false) else null
    }

/** Demande faite à l'activité, qui seule parle au système ; la réponse revient par la méthode `on...` de [AppModel]. */
sealed class UiRequest {
    data object BluetoothPermission : UiRequest()
    data object NotificationPermission : UiRequest()
    data object PickPhoneFolder : UiRequest()
    data class GoogleConsent(val intent: PendingIntent) : UiRequest()
    data class GooglePicker(val intent: PendingIntent) : UiRequest()
}

/** Contenu lisible d'un VTT : ses segments (locuteur = nom courant) et ses locuteurs avec leur origine. */
data class TranscriptFile(val cues: List<VttCue>, val speakers: List<SpeakerLabel>, val firstCueMs: Map<SpeakerLabel, Long>)

/** Dossier du téléphone tel que lu : ses fichiers, et s'il répond. */
internal data class PhoneSnapshot(val files: List<PhoneFile> = emptyList(), val ok: Boolean = false, val revision: Long = 0, val documentHashes: Map<String, String> = emptyMap(), val folderUri: String? = null) {
    fun hashesFor(folder: String?): Map<String, String> = if (ok && folder != null && folder == folderUri) documentHashes else emptyMap()
    fun afterPromotion(): PhoneSnapshot = copy(revision = revision + 1)
}

internal fun readDocumentHashes(files: List<PhoneFile>, readHash: (String) -> String, onError: (Exception) -> Unit): Map<String, String> =
    files.mapNotNull { file ->
        val kind = RecordName.parse(file.fileName)?.kind
        if (kind != FileKind.VTT && kind != FileKind.MD) null else {
            val hash = try { readHash(file.fileName) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { onError(e); null }
            hash?.let { file.fileName to it }
        }
    }.toMap()

/** Ce qui n'est pas dans `state.json` : travaux en cours avec leur avancement, et message à afficher. */
private data class Live(
    val refreshing: Boolean = false,
    val recovering: Boolean = false,
    val sending: Boolean = false,
    val recovery: Progress? = null,
    val recoveryName: String? = null,
    val send: Progress? = null,
    val sendName: String? = null,
    val sendNames: Set<String> = emptySet(),
    val driveSendRequest: DriveSendRequest? = null,
    val deletionRequest: UnifiedDeletionPlan? = null,
    val deleting: Boolean = false,
    val notice: String? = null,
    val recoveryNames: Set<String> = emptySet(),
    val connectingBoxLists: Int = 0,
    val boxStatusAddress: String? = null,
    val settingBox: Boolean = false,
    val message: String? = null,
    val messagePublication: BoxReadingPublication? = null,
    val treating: Map<String, FlowStep> = emptyMap(),
    val noticeAction: NoticeAction? = null,
    val lastGoogleDenial: GoogleDenial? = null,
    val help: HelpSheet? = null,
    val settingsRequest: Boolean = false,
)

internal fun deletionProtectedNames(recoveryNames: Set<String>, sendNames: Set<String>): Set<String> = recoveryNames + sendNames

/** Noms de la suppression qui sont déjà occupés (traitement, récupération, envoi) : un seul suffit à bloquer le lot. */
internal fun unifiedDeletionBusyNames(names: Set<String>, protectedNames: Set<String>, admittedBusy: Set<String>): Set<String> =
    names intersect (protectedNames + admittedBusy)

internal fun launchProcessingRequest(
    scope: CoroutineScope, guard: RecoveryDeletionGuard, names: Set<String>?, block: suspend () -> Unit,
): kotlinx.coroutines.Job? {
    val admission = guard.admitProcessing(names) ?: return null
    return try {
        scope.launch { block() }.also { it.invokeOnCompletion { admission.close() } }
    } catch (e: Throwable) {
        admission.close()
        throw e
    }
}

private val BLUETOOTH_PERMISSIONS = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
private const val PHONE_FOLDER_LOST = "Dossier du téléphone inaccessible. Choisis-le de nouveau dans Réglages."
private const val OUT_OF_RANGE = "Boîtier hors de portée."
private const val BOX_OUT_OF_RANGE = "hors de portée"
private const val NO_FOLDER = "Aucun dossier choisi"
private const val WAIT_FOR_TRANSFER = "Attends la fin du transfert pour changer de dossier."

/** Résultat de [block], ou l'exception qu'il a levée. L'annulation remonte. */
private inline fun <T> attempt(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

/**
 * Message d'une erreur, en déballant les enveloppes qui cachent la cause (initialiseur statique,
 * réflexion, classe rendue fautive par un premier échec) : le journal doit nommer l'erreur réelle.
 */
private fun reasonOf(e: Throwable): String {
    var cause: Throwable = e
    var depth = 0
    while (cause.cause != null && depth < 6 &&
        (cause is ExceptionInInitializerError || cause is java.lang.reflect.InvocationTargetException ||
            cause is NoClassDefFoundError || cause is ClassNotFoundException)) {
        cause = cause.cause!!
        depth++
    }
    return cause.message ?: cause.javaClass.simpleName
}

/**
 * Modèle de l'app : l'état local, la liste du téléphone, celle de Drive, la liaison et les travaux, réunis dans [ui].
 * Les écrans appellent ses actions. Ce qui demande le système (permission, dossier, accord Google) sort par [requests] :
 * l'action en attente est gardée, puis reprise par la méthode `on...` qui reçoit la réponse, ou abandonnée avec un message.
 */
class AppModel(
    private val app: Application,
    repository: LocalStateRepository? = null,
) {
    val journal = Journal(File(app.filesDir, "journal")) { LocalDateTime.now() }
    private val liveFlow = MutableStateFlow(Live())
    private val driveSendRequests = DriveSendRequests()
    private val refreshCoordinator = RefreshCoordinator { refreshing ->
        liveFlow.update { it.copy(refreshing = refreshing) }
    }
    val localRepository = repository ?: LocalStateRepository(LocalStateStore(File(app.filesDir, "state.json"))) { e ->
        val message = "Impossible d'enregistrer l'état local : ${reasonOf(e)}"
        say(message)
        journal.error(Source.FS, message)
    }
    private val localFlow: LocalState
        get() = checkNotNull(localRepository.state.value) { "L'état local n'est pas encore chargé" }
    private val appLocalState = AppLocalState(localRepository)
    val recoverySafety = RecoverySafety(localRepository)
    private val recoveryDeletionGuard = RecoveryDeletionGuard()
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> journal.error(Source.APP, reasonOf(e)) },
    )

    init {
        scope.launch(Dispatchers.IO) {
            journal.purge()
            journal.add(Source.APP, "dictee ${BuildConfig.VERSION_NAME} sur Android ${Build.VERSION.RELEASE}")
            val leftovers = File(app.filesDir, "audio").listFiles { file -> file.isFile && file.name.endsWith(".mp3") }?.size ?: 0
            if (leftovers > 0) journal.add(Source.APP, "$leftovers MP3 de la version 0.1.5 restent dans le stockage interne")
            LegacyCleanup(localRepository, journal, removeKeys = ::removeLegacyServerKeys, cancelWork = ::cancelLegacyServerWork,
                removePrivateFiles = { File(app.filesDir, "synthesis").deleteRecursively() }).run()
        }
    }

    init {
        // Le travail périodique n'existe que pendant une attente ouverte ; son propre contrôle l'arrête 2 h après la dernière.
        scope.launch {
            localRepository.state.filterNotNull().map { FetchSchedule.active(it.assistantRequests, System.currentTimeMillis()) }
                .distinctUntilChanged().collect { active -> if (active) AssistantFetchWorker.schedule(app) else AssistantFetchWorker.stop(app) }
        }
    }

    /** Fiche à l'écran, pour ne pas notifier ce que l'on regarde. */
    @Volatile private var viewing: String? = null
    fun setViewing(name: String?) { viewing = name }

    /**
     * Passe du travail périodique : copie ce qui est prêt. Faux quand plus aucune attente ne justifie le travail (il s'arrête alors).
     * Ne demande jamais d'accord : sans droit de lecture Drive déjà donné, rien n'est fait.
     */
    suspend fun fetchWhileWaiting(): Boolean {
        val local = localRepository.awaitInitialized()
        if (!FetchSchedule.active(local.assistantRequests, System.currentTimeMillis())) return false
        fetchAssistantFiles(null, manual = false)
        return true
    }

    /** Clés du serveur de transcription et de synthèse des versions précédentes : les préférences chiffrées et les clés du coffre Android. */
    private fun removeLegacyServerKeys() {
        listOf("transcription-credentials", "synthesis-credentials").forEach { app.deleteSharedPreferences(it) }
        val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        listOf("transcription-credentials-v1", "synthesis-credentials-v1").forEach { if (keyStore.containsAlias(it)) keyStore.deleteEntry(it) }
    }

    /** Le travail périodique des versions précédentes porte la balise du nom de sa classe, aujourd'hui supprimée. */
    private fun cancelLegacyServerWork() {
        androidx.work.WorkManager.getInstance(app).cancelAllWorkByTag("top.supergeoff.dictee.TranscriptionWorker").result.get()
    }

    private val auth = GoogleAuth(app)
    private val boxReadingPublisher = BoxReadingPublisher { reading ->
        recordBoxReading(localRepository, reading).deviceAddress == reading.address
    }
    private val box = BoxConnection(app, journal, boxReadingPublisher)
    private val saver = Dispatchers.IO.limitedParallelism(1)
    private val phoneFlow = MutableStateFlow(PhoneSnapshot())
    private val driveFlow = MutableStateFlow<DriveListing?>(null)
    private val requestFlow = MutableSharedFlow<UiRequest>(extraBufferCapacity = 8)
    private val phoneMutex = Mutex()
    private val deletionRequestLock = Any()
    private val boxSettingAdmission = BoxSettingAdmission()
    private val driveMutex = Mutex()
    private val loggedFlags = ConcurrentHashMap.newKeySet<String>()
    private val notificationAsked = AtomicBoolean(false)
    private val accountFailureNoted = AtomicBoolean(false)
    internal val jobs = ActiveWork()

    private val foregroundBoxGate = ForegroundBoxGate()

    @Volatile private var searching = false   // la feuille de recherche du boîtier est ouverte : le modèle ne rouvre pas la liaison
    @Volatile private var afterBluetooth: (() -> Unit)? = null
    @Volatile private var afterPhoneFolder: (() -> Unit)? = null
    @Volatile private var afterGoogle: (() -> Unit)? = null
    /** Portée de l'écran d'accord en cours, pour lire son résultat. */
    @Volatile private var pendingScope: String = DriveClient.SCOPE

    val requests: SharedFlow<UiRequest> = requestFlow.asSharedFlow()

    /**
     * Travaux interactifs lancés et pas finis, lus par [WorkService]. Ce compte observable monte avant le démarrage
     * du service et redescend même lorsqu'aucune modification de [ui] ne signale la fin.
     */
    val activeJobs: Int
        get() = jobs.value

    private data class LocalSnapshot(val state: LocalState?, val initialization: LocalStateInitialization)

    private val localSnapshot = combine(localRepository.state, localRepository.initialization) { state, initialization ->
        LocalSnapshot(state, initialization)
    }

    val ui: StateFlow<UiState> = combine(
        localSnapshot, phoneFlow, driveFlow, combine(box.status, boxReadingPublisher.publication) { link, publication -> link to publication }, liveFlow,
    ) { snapshot, phone, drive, linkSnapshot, live ->
        val (link, publication) = linkSnapshot
        initialUiState(snapshot.state, snapshot.initialization) ?: run {
            val projected = boxUiPublication(checkNotNull(snapshot.state), link, publication,
                boxReadingPublisher.publication.value, live.message, live.messagePublication)
            buildUi(projected.local, phone, drive, link, live.copy(
                boxStatusAddress = publication?.reading?.address.takeIf { projected.fresh }, message = projected.message))
        }
    }.stateIn(scope, SharingStarted.Eagerly, UiState(initialized = false))

    fun retryLocalState() {
        if (!localRepository.retryInitialization()) return
        scope.launch {
            try {
                refreshAfterInitializationRetry(localRepository, { foregroundBoxGate.isForeground }, refreshCoordinator, ::readForRefresh)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // L'écran d'initialisation affiche l'échec de cette tentative.
            }
        }
    }

    // --- Cycle de vie et rafraîchissement

    fun onForeground() {
        foregroundBoxGate.onForeground()
        scope.launch { refreshWhenForeground(refreshCoordinator, { foregroundBoxGate.isForeground }, ::readForRefresh) }
    }

    fun onBackground() {
        foregroundBoxGate.onBackground()
        scope.launch {
            foregroundBoxGate.closeIfBackground { if (!liveFlow.value.recovering) box.close() }
        }
    }

    /** Relit le dossier du téléphone, Drive et le boîtier. Ne demande rien au système. Un seul rafraîchissement à la fois. */
    fun refresh() {
        scope.launch { runRefresh(waitForCurrent = false) }
    }

    private suspend fun runRefresh(waitForCurrent: Boolean) {
        refreshCoordinator.run(waitForCurrent, ::readForRefresh)
    }

    private suspend fun readForRefresh() {
        localRepository.awaitInitialized()
        coroutineScope {
            launch { readPhone() }
            launch { readDrive() }
            if (hasBluetooth()) launch { readBoxList() }
        }
        fetchAssistantFiles(null, manual = false)
    }

    /** Relit la liste du boîtier ; un boîtier qui ne répond pas donne le message « Boîtier hors de portée. ». */
    fun connectBox() {
        if (hasBluetooth()) {
            liveFlow.update { it.copy(connectingBoxLists = it.connectingBoxLists + 1) }
            scope.launch {
                try { if (!readBoxList()) say(OUT_OF_RANGE) } finally {
                    liveFlow.update { it.copy(connectingBoxLists = it.connectingBoxLists - 1) }
                }
            }
        } else askBluetooth { connectBox() }
    }

    /**
     * Avant chaque recherche du boîtier : lève le drapeau de recherche, puis ferme la liaison de l'app et attend la fin de la fermeture.
     * Un boîtier connecté ne s'annonce plus, donc la recherche ne le verrait pas. Tant que le drapeau est levé, le modèle ne rouvre pas la liaison.
     * Pendant une récupération, la liaison sert au transfert : elle reste ouverte plutôt que d'attendre la fin du transfert.
     */
    suspend fun closeForSearch() {
        searching = true
        if (!liveFlow.value.recovering) box.close()
    }

    /** La feuille de recherche est fermée : baisse le drapeau, le modèle peut rouvrir la liaison. */
    fun endSearch() {
        searching = false
    }

    /**
     * Recherche annulée : baisse le drapeau, puis relit la liste du boîtier ([connectBox]), laissée de côté pendant la recherche.
     * Un [refresh] en cours ferait sauter cette lecture, alors que [connectBox] ne dépend pas du drapeau `refreshing`.
     */
    fun cancelSearch() {
        endSearch()
        connectBox()
    }

    /**
     * Baisse le drapeau de recherche, associe le boîtier, puis lit sa liste sous le même drapeau `refreshing` que [refresh] : la liste vide dit
     * alors qu'elle se lit. `refreshing` monte avant le changement d'adresse et avant la fermeture de la liaison, pour que la liste vide
     * n'affiche jamais « hors de portée » avant la lecture.
     */
    fun associate(name: String, address: String) {
        endSearch()
        val started = refreshCoordinator.tryStart()
        scope.launch {
            try {
                val saved = recoverySafety.withTransferLock {
                    update { it.copy(deviceAddress = address, deviceName = name, boxList = emptyList(), boxStatus = null) }.await()
                }
                if (saved.isFailure) return@launch
                liveFlow.update { it.copy(boxStatusAddress = null) }
                note("Boîtier associé : $name ($address)")
                box.close()
                if (hasBluetooth()) readBoxList()
            } finally {
                if (started) refreshCoordinator.finish()
            }
        }
    }

    /**
     * Écrit un réglage du boîtier après admission unique : une seconde demande simultanée est
     * ignorée, les contrôles sont grisés pendant l'écriture. L'écriture est refusée sans message
     * si un travail occupe la liaison ou si la lecture n'est pas fraîche ; l'adresse et les
     * occupations sont revalidées sous le verrou de transfert avant l'émission.
     */
    fun setBoxSetting(setting: BoxSetting) {
        if (!boxSettingAdmission.tryStart()) return
        liveFlow.update { it.copy(settingBox = true) }
        scope.launch {
            try {
                writeBoxSetting(setting)
            } finally {
                liveFlow.update { it.copy(settingBox = false) }
                boxSettingAdmission.finish()
            }
        }
    }

    private suspend fun writeBoxSetting(setting: BoxSetting) {
        localRepository.awaitInitialized()
        val address = localFlow.deviceAddress ?: return
        if (!boxSettingWritable(address)) return
        recoverySafety.withTransferLock {
            val current = localRepository.awaitInitialized()
            if (current.deviceAddress != address || !boxSettingWritable(address)) return@withTransferLock
            withContext(Dispatchers.IO) {
                var publication: BoxReadingPublication? = null
                deliverBoxSetting(setting, send = {
                    val (result, published) = box.writeSetting(address, it)
                    publication = published
                    result
                }, onMessage = { message ->
                    liveFlow.update { it.copy(message = message, messagePublication = publication) }
                })
            }
        }
    }

    /** Une écriture exige une lecture fraîche de la liaison courante et aucun travail occupant le boîtier. */
    private fun boxSettingWritable(address: String): Boolean {
        val live = liveFlow.value
        return isBoxStatusFresh(address, boxReadingPublisher.publication.value?.reading?.address, box.status.value) &&
            !live.recovering && !live.deleting && !live.refreshing && live.connectingBoxLists == 0 && !searching
    }

    // --- Récupération

    /** [names] nul : tout ce qui manque. [hook] suit l'étape « Récupération » d'un parcours « Traiter avec… ». */
    fun recover(names: List<String>?, hook: StepHook? = null) {
        scope.launch {
            localRepository.awaitInitialized()
            recoverReady(names, hook)
        }
    }

    private fun recoverReady(names: List<String>?, hook: StepHook?) {
        if (liveFlow.value.recovering) {
            hook?.also { say("Une récupération est déjà en cours.") }
            return
        }
        when {
            !hasBluetooth() -> askBluetooth { recover(names, hook) }
            localFlow.phoneTreeUri == null -> askPhoneFolder { recover(names, hook) }
            else -> scope.launch { recoverNow(names, hook) }
        }
    }

    private suspend fun recoverNow(names: List<String>?, hook: StepHook? = null) {
        val uri = localFlow.phoneTreeUri?.toUri() ?: return
        val address = localFlow.deviceAddress ?: return
        val entries = recoveryEntries(names)
        if (entries.isEmpty()) return
        val recoveryToken = recoveryDeletionGuard.capture(entries.map { it.name }.toSet()) ?: run {
            say("Suppression en cours, récupération annulée.")
            return
        }
        if (!withContext(Dispatchers.IO) { PhoneFolder.hasAccess(app, uri) }) {
            say(PHONE_FOLDER_LOST)
            return
        }
        if (liveFlow.getAndUpdate { if (it.recovering) it else it.copy(recovering = true, recoveryNames = entries.map { entry -> entry.name }.toSet()) }.recovering) return
        jobs.begin()
        hook?.start?.invoke()
        try {
            startWork()
            runRecovery(address, uri, entries, recoveryToken)
        } finally {
            jobs.end()
            liveFlow.update { it.copy(recovering = false, recovery = null, recoveryName = null, recoveryNames = emptySet()) }
            hook?.finish?.invoke()
        }
    }

    private fun recoveryEntries(names: List<String>?): List<ListItem.Entry> {
        val wanted = names?.toSet() ?: buildUi(localFlow, phoneFlow.value, driveFlow.value, box.status.value, liveFlow.value)
            .toRecover.mapTo(mutableSetOf()) { it.name }
        return localFlow.boxList.filter { it.name in wanted }
    }

    /**
     * Une connexion qui échoue donne « Boîtier hors de portée. » ; une exception plus tard marque l'enregistrement en cours.
     * La liaison se ferme après un échec qui arrête la file, puis à la fin si l'app est en arrière-plan.
     */
    private suspend fun runRecovery(address: String, uri: Uri, entries: List<ListItem.Entry>, recoveryToken: Map<String, Long>) {
        var connected = false
        val outcome = run {
            attempt {
                withContext(Dispatchers.IO) {
                    recoverySafety.withTransferLock {
                        if (localFlow.deviceAddress != address) throw RecoveryGuardException(IllegalStateException("Le boîtier a changé."))
                        box.withSession(address) { session ->
                            connected = true
                            RecoveryJob(session, PhoneFolder(app, uri), File(app.cacheDir, "recovery"), journal)
                                .run(entries, ::publishRecovery, { readPhone() },
                                    beforeRecovery = { entry ->
                                        if (!recoveryDeletionGuard.isCurrent(recoveryToken, entry.name) ||
                                            localFlow.phoneTreeUri != uri.toString() || recoveryEntries(names = listOf(entry.name)).none { it == entry })
                                            throw RecoveryGuardException(IllegalStateException("La sélection ou le dossier a changé."))
                                        recoverySafety.begin(entry.name)
                                    },
                                    validateResult = { result -> recoverySafety.finishDurably(result) })
                        }
                    }
                }
            }
        }
        outcome.onSuccess { results -> if ((results.lastOrNull() as? RecoveryResult.Failed)?.stopsQueue == true) box.close() }
        outcome.onFailure { e ->
            if (e is RecoveryGuardException) {
                val message = reasonOf(e)
                say(message)
                journal.error(Source.FS, message)
            } else if (connected) markRecoveryFailed(e) else say(OUT_OF_RANGE)
        }
        readPhone()
        if (!foregroundBoxGate.isForeground) box.close()
    }

    /** Publie l'avancement quand son libellé change : le boîtier notifie tous les 244 octets environ. */
    private fun publishRecovery(name: String, progress: Progress) {
        val current = liveFlow.value
        if (current.recoveryName == name && current.recovery?.label() == progress.label()) return
        liveFlow.update { it.copy(recovery = progress, recoveryName = name) }
    }

    private suspend fun markRecoveryFailed(e: Throwable) {
        liveFlow.value.recoveryName?.let { name ->
            recoverySafety.withTransferLock {
                recoverySafety.finishDurably(RecoveryResult.Failed(name, reasonOf(e), true))
            }
        }
    }

    private fun deletionProtectedNames(): Set<String> {
        val live = liveFlow.value
        return deletionProtectedNames(live.recoveryNames, live.sendNames)
    }

    /** Suppression du dossier du téléphone, sous le verrou fourni : un appelant qui tient déjà le verrou de transfert passe un verrou transparent. */
    private fun phoneDeletionOrchestrator(
        folderUri: String, recordings: List<Recording>,
        withTransferLock: suspend (suspend () -> DeletionOutcome) -> DeletionOutcome,
    ) = PhoneDeletionOrchestrator(
        withTransferLock = withTransferLock,
        withPhoneLock = { block -> phoneMutex.withLock { block() } },
        snapshot = {
            val local = localRepository.awaitInitialized()
            val folder = local.phoneTreeUri
            if (folder != null && folder == folderUri) {
                val fresh = withContext(Dispatchers.IO) { readFolder(folder.toUri(), phoneFlow.value) }
                phoneFlow.value = fresh
                if (!fresh.ok) throw PhoneStoreException(PHONE_FOLDER_LOST)
            }
            val current = buildUi(local, phoneFlow.value, driveFlow.value, box.status.value, liveFlow.value)
            DeletionSnapshot(folder, current.recordings, deletionProtectedNames())
        },
        delete = { plan -> withContext(Dispatchers.IO) { PhoneDeletion.execute(plan, PhoneFolder(app, plan.folderUri.toUri())) } },
        reread = { result ->
            val folder = localRepository.awaitInitialized().phoneTreeUri
            if (folder != folderUri) throw PhoneStoreException("Le dossier du téléphone a changé.")
            val fresh = withContext(Dispatchers.IO) { readFolder(folder.toUri(), phoneFlow.value) }.afterPromotion()
            phoneFlow.value = fresh
            if (!fresh.ok) throw PhoneStoreException("Lecture du dossier après suppression impossible.")
            localRepository.updateDurably { state ->
                recordings.fold(state) { current, recording ->
                    val removed = recording.phoneFiles.values.any { it.fileName in result.deleted }
                    if (!removed) current else {
                        var cleaned = current.withoutError(recording.name, Step.SEND)
                        if (recording.phoneFiles[FileKind.MP3]?.fileName in result.deleted)
                            cleaned = cleaned.withoutError(recording.name, Step.RECOVER)
                        cleaned
                    }
                }
            }
        },
    )

    // --- Suppression unifiée

    /**
     * Plan de [mode] pour [names] avec l'état courant : dossier du téléphone lu (sinon vu comme vide et signalé illisible),
     * empreintes actuelles des documents, liste Drive brute pour « Supprimer partout » (qui doit voir une liste absente).
     */
    private fun deletionPlan(mode: DeletionMode, names: Set<String>, local: LocalState, protectedNames: Set<String>): UnifiedDeletionPlan {
        val phone = phoneFlow.value
        val phoneReadable = phone.ok && local.phoneTreeUri != null && phone.folderUri == local.phoneTreeUri
        val knownPhone = if (phoneReadable) phone else phone.copy(files = emptyList())
        val current = buildUi(local, knownPhone, driveFlow.value, box.status.value, liveFlow.value)
        val drive = if (mode == DeletionMode.EVERYWHERE) driveFlow.value else driveFlow.value.takeIf { local.driveEnabled }
        return UnifiedDeletion.plan(mode, current.recordings, names, protectedNames, drive, local,
            local.deviceAddress, local.phoneTreeUri, current.documentHashes, phoneReadable || local.phoneTreeUri == null)
    }

    /**
     * Prépare la confirmation de « Supprimer partout » ou « Libérer l'espace » pour [names].
     * Aucune fenêtre sans cible. Le Bluetooth n'est demandé que si un niveau boîtier est visé.
     */
    fun requestDeletion(mode: DeletionMode, names: Set<String>) {
        val local = localRepository.state.value ?: return
        if (liveFlow.value.deleting) {
            liveFlow.update { it.copy(notice = "Suppression en cours.") }
            return
        }
        val plan = deletionPlan(mode, names, local, deletionProtectedNames())
        if (plan.targets.isEmpty()) {
            liveFlow.update { it.copy(notice = "Rien à supprimer.") }
            return
        }
        requestBoxDeletionWithPermission(plan.targets.none { it.box } || hasBluetooth(), { askBluetooth { requestDeletion(mode, names) } }) {
            synchronized(deletionRequestLock) {
                if (!liveFlow.value.deleting) liveFlow.update { it.copy(deletionRequest = plan) }
            }
        }
    }

    fun cancelDeletion() = synchronized(deletionRequestLock) {
        liveFlow.update { it.copy(deletionRequest = null) }
    }

    fun dismissNotice() = liveFlow.update { it.copy(notice = null, noticeAction = null) }

    /** Vrai quand la suppression est lancée ; faux si la demande a disparu, est bloquée ou une suppression est déjà en cours. */
    fun confirmDeletion(): Boolean {
        val plan = synchronized(deletionRequestLock) {
            val live = liveFlow.value
            val request = live.deletionRequest ?: return false
            if (live.deleting || !unifiedDeletionCanConfirm(request, false)) return false
            liveFlow.update { it.copy(deletionRequest = null, deleting = true, notice = null) }
            request
        }
        jobs.begin()
        scope.launch {
            try {
                startWork()
                runUnifiedDeletion(plan)
            } catch (e: CancellationException) {
                journal.error(Source.APP, "Suppression interrompue ; état non vérifié.")
                throw e
            } catch (e: Exception) {
                journal.error(Source.APP, "suppression : ${reasonOf(e)}")
                liveFlow.update { it.copy(notice = "Suppression incomplète : ${reasonOf(e)} (voir le journal)") }
            } finally {
                synchronized(deletionRequestLock) { liveFlow.update { it.copy(deleting = false) } }
                jobs.end()
            }
        }
        return true
    }

    /**
     * Toute l'exécution tient le verrou de transfert et la garde de suppression des cibles : un envoi admis avant la capture
     * rend le plan bloqué. Les niveaux appellent donc les pièces de bas niveau sans reprendre le verrou de transfert.
     */
    private suspend fun runUnifiedDeletion(plan: UnifiedDeletionPlan) {
        val names = plan.targets.map { it.name }.toSet()
        var executed = plan
        var dropped = emptyList<String>()
        var outcome: UnifiedDeletionOutcome? = null
        var busyNames = emptySet<String>()
        recoverySafety.withTransferLock {
            recoveryDeletionGuard.withDeletionSnapshot(names) { admittedSends ->
                val local = localRepository.awaitInitialized()
                busyNames = unifiedDeletionBusyNames(names, deletionProtectedNames(), admittedSends)
                if (busyNames.isEmpty()) {
                    // Le plan confirmé peut dater : le dossier, les empreintes et les erreurs sont relus, et seule l'intersection part.
                    val revalidated = UnifiedDeletion.restrict(plan, freshDeletionPlan(plan))
                    executed = revalidated.plan
                    dropped = revalidated.dropped
                    if (executed.targets.isNotEmpty()) outcome = unifiedDeletionOrchestrator(executed).execute(executed)
                }
            }
        }
        if (busyNames.isNotEmpty()) {
            liveFlow.update { it.copy(notice = "Enregistrements occupés : ${busyNames.sorted().joinToString()}") }
            return
        }
        if (dropped.isNotEmpty()) journal.add(Source.APP, "Suppression réduite, l'état a changé depuis la confirmation : ${dropped.joinToString(", ")}")
        val failures = outcome?.failures.orEmpty()
        if (executed.targets.any { it.phone }) readPhone()
        if (executed.targets.any { it.driveFiles.isNotEmpty() }) readDrive()
        failures.forEach { failure -> journal.error(failureSource(failure), failure) }
        liveFlow.update { it.copy(notice = unifiedDeletionNotice(failures, dropped)) }
    }

    /** Relit le dossier du téléphone, puis recalcule le plan du même mode pour les mêmes enregistrements. Appelé sous le verrou de transfert. */
    private suspend fun freshDeletionPlan(plan: UnifiedDeletionPlan): UnifiedDeletionPlan {
        val local = localRepository.awaitInitialized()
        val folder = local.phoneTreeUri
        if (folder != null) phoneMutex.withLock {
            phoneFlow.value = withContext(Dispatchers.IO) { readFolder(folder.toUri(), phoneFlow.value) }
        }
        return deletionPlan(plan.mode, plan.targets.map { it.name }.toSet(), local, emptySet())
    }

    private fun failureSource(failure: String): Source = when {
        failure.startsWith("Drive") -> Source.DRIVE
        failure.startsWith("Téléphone") -> Source.FS
        failure.startsWith("Boîtier") -> Source.BLE
        else -> Source.APP
    }

    private fun unifiedDeletionOrchestrator(plan: UnifiedDeletionPlan) = UnifiedDeletionOrchestrator(
        trashDrive = { file -> trashOnDrive(file.id) },
        deletePhone = { phoneNames ->
            val folder = plan.folderUri ?: throw PhoneStoreException(PHONE_FOLDER_LOST)
            val recordings = buildUi(localFlow, phoneFlow.value, driveFlow.value, box.status.value, liveFlow.value)
                .recordings.filter { it.name in phoneNames && it.phoneFiles.isNotEmpty() }
            val runner = phoneDeletionOrchestrator(folder, recordings) { block -> block() }
            when (val result = runner.execute(folder, phoneNames)) {
                DeletionOutcome.FolderChanged, is DeletionOutcome.Blocked -> null
                is DeletionOutcome.Completed ->
                    if (result.readError == null) result.result
                    else result.result.copy(failures = result.result.failures + ("dossier" to result.readError))
            }
        },
        deleteBox = { boxNames ->
            val address = plan.boxAddress
            if (address == null || localRepository.awaitInitialized().deviceAddress != address) throw IllegalStateException(BOX_OUT_OF_RANGE)
            withContext(Dispatchers.IO) {
                var connected = false
                val result = try {
                    box.withSession(address) { session ->
                        connected = true
                        BoxDeletionJob(session::deleteRecord, session::listRecords, { entries ->
                            localRepository.updateDurably { state ->
                                if (state.deviceAddress == address) state.copy(boxList = entries) else state
                            }
                        }).run(boxNames)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (connected) throw e else throw IllegalStateException(BOX_OUT_OF_RANGE, e)
                }
                if (result.error != null || !foregroundBoxGate.isForeground) box.close()
                result
            }
        },
        onDriveTrashed = { ids -> localRepository.updateDurably { it.withoutDriveReceipts(ids) } },
    )

    // --- Envoi vers Drive

    /**
     * [names] nul : tout ce qui manque dans Drive si sa liste est connue, sinon tout ce qui a un fichier sur le téléphone.
     * Sans envoi vers Drive activé, rien ne part. [choice] nul garde le dernier choix confirmé.
     */
    fun send(names: List<String>?, onConfirmed: (() -> Unit)? = null, choice: DriveSendChoice? = null) {
        val local = localRepository.state.value ?: return
        synchronized(driveSendRequests) {
            if (!local.driveEnabled || liveFlow.value.sending) return
            driveSendRequests.open(names, choice ?: local.driveSendChoice, onConfirmed)
            liveFlow.update { it.copy(driveSendRequest = driveSendRequests.current) }
        }
    }

    fun cancelDriveSend() = synchronized(driveSendRequests) {
        driveSendRequests.cancel()
        liveFlow.update { it.copy(driveSendRequest = null) }
    }

    /** Envoi sans fenêtre pour le parcours « Traiter avec… » : [choice] n'est jamais gardé dans l'état. */
    private fun sendWithoutDialog(names: List<String>, choice: DriveSendChoice, hook: StepHook) {
        val local = localRepository.state.value ?: return
        synchronized(driveSendRequests) {
            if (!local.driveEnabled || liveFlow.value.sending || driveSendRequests.current != null) {
                say("Un envoi est déjà en cours. Réessaie dans un instant.")
                return
            }
            driveSendRequests.open(names, choice)
            confirmDriveSend(choice, names.toSet(), hook)
        }
    }

    fun confirmDriveSend(choice: DriveSendChoice, displayedNames: Set<String>, hook: StepHook? = null) {
        synchronized(driveSendRequests) {
            if (driveSendRequests.current == null) return
            val admission = recoveryDeletionGuard.admitSend(displayedNames) ?: run {
                say("Suppression en cours, envoi annulé.")
                return
            }
            val request = try { driveSendRequests.confirm(choice) } catch (e: Throwable) {
                admission.close()
                throw e
            } ?: run { admission.close(); return }
            liveFlow.update { it.copy(driveSendRequest = null, sending = true, sendNames = displayedNames.toSet()) }
            val folder = localFlow.phoneTreeUri
            scope.launch { sendNow(request, folder, displayedNames, hook) }.invokeOnCompletion { admission.close() }
        }
    }

    // --- Traitement par assistant (Chrome)

    /** Parcours en cours ; [tried] garde les étapes déjà lancées, pour qu'une étape sans effet ne boucle pas. */
    private data class Treatment(
        val names: List<String>, val assistant: Assistant, val redoSummary: Boolean, val tried: Set<FlowStep> = emptySet(),
    )

    @Volatile private var pendingHelp: Treatment? = null

    /**
     * « Traiter avec <assistant> » pour un ou plusieurs enregistrements : récupération du MP3 si besoin, envoi du MP3 seul sur Drive,
     * puis message copié et Chrome ouvert. Un seul enregistrement suit son parcours ; plusieurs partagent un seul message.
     * [redoSummary] refait la seule synthèse d'une transcription existante. La feuille d'aide s'ouvre avant le premier lancement.
     */
    fun treat(names: List<String>, assistant: Assistant? = null, redoSummary: Boolean = false) {
        if (names.isEmpty()) return
        scope.launch {
            val local = localRepository.awaitInitialized()
            val treatment = Treatment(names, assistant ?: local.defaultAssistant, redoSummary)
            if (!local.assistantHelpSeen) {
                pendingHelp = treatment
                liveFlow.update { it.copy(help = HelpSheet(canContinue = true)) }
                return@launch
            }
            treatNext(treatment)
        }
    }

    /** « Continuer » de la feuille d'aide : [dontShowAgain] garde qu'elle a été vue, puis le parcours reprend. */
    fun confirmHelp(dontShowAgain: Boolean) {
        val treatment = pendingHelp.also { pendingHelp = null }
        liveFlow.update { it.copy(help = null) }
        scope.launch {
            if (dontShowAgain && update { it.copy(assistantHelpSeen = true) }.await().isFailure) return@launch
            treatment?.let { treatNext(it) }
        }
    }

    /** Icône « ? » : la feuille s'ouvre sans condition et sans bouton « Continuer ». */
    fun showHelp() = liveFlow.update { it.copy(help = HelpSheet(canContinue = false)) }

    fun dismissHelp() {
        pendingHelp = null
        liveFlow.update { it.copy(help = null) }
    }

    fun dismissSettingsRequest() = liveFlow.update { it.copy(settingsRequest = false) }

    fun setDefaultAssistant(assistant: Assistant) {
        update { it.copy(defaultAssistant = assistant) }
    }

    private fun stepHook(treatment: Treatment, step: FlowStep) = StepHook(
        start = { liveFlow.update { it.copy(treating = it.treating + treatment.names.associateWith { step }) } },
        finish = {
            liveFlow.update { it.copy(treating = it.treating - treatment.names.toSet()) }
            scope.launch { treatNext(treatment.copy(tried = treatment.tried + step)) }
        },
        resume = { scope.launch { treatNext(treatment) } },
    )

    /** Fait la première étape qui reste ; chaque étape asynchrone rappelle cette méthode en finissant. */
    private suspend fun treatNext(treatment: Treatment) {
        val local = localRepository.awaitInitialized()
        val current = buildUi(local, phoneFlow.value, driveFlow.value, box.status.value, liveFlow.value)
        val recordings = treatment.names.mapNotNull { name -> current.recordings.firstOrNull { it.name == name } }
        if (recordings.isEmpty()) return
        val connected = current.link == LinkStatus.CONNECTED && !current.recovering
        val busy = deletionProtectedNames() + current.busy.treating.keys
        val plan = if (recordings.size == 1) {
            AssistantFlow.plan(recordings.single(), local, current.drive, connected, recordings.single().name in busy,
                treatment.redoSummary, current.documentHashes, treatment.assistant, partsFolders.containsKey(recordings.single().name))
        } else AssistantFlow.planBatch(recordings, local, current.drive, connected, busy, treatment.assistant)
        when (plan) {
            is FlowPlan.Refused -> {
                say(plan.reason)
                if (plan.needsDriveSettings) liveFlow.update { it.copy(settingsRequest = true) }
            }
            is FlowPlan.Run -> runStep(treatment, plan.steps.first(), plan.kind, treatment.names, recordings, local, emptyMap())
            is BatchPlan.Run -> {
                plan.excluded.let { AssistantFlow.exclusionSummary(it) }?.let { say(it) }
                val included = recordings.filter { it.name in plan.included }
                val step = plan.steps.first()
                val names = when (step) {
                    FlowStep.RECOVER -> plan.recover
                    FlowStep.UPLOAD_MP3 -> plan.upload
                    else -> plan.included
                }
                runStep(treatment.copy(names = plan.included), step, MessageKind.BATCH, names, included, local, plan.excluded)
            }
        }
    }

    private suspend fun runStep(
        treatment: Treatment, step: FlowStep, kind: MessageKind, stepNames: List<String>, recordings: List<Recording>, local: LocalState,
        excluded: Map<String, BatchExclusion>,
    ) {
        if (step != FlowStep.LAUNCH && step in treatment.tried) {
            say("« ${step.label.removeSuffix("…")} » n'a pas abouti. Réessaie.")
            return
        }
        // L'accord de lecture Drive passe avant tout : sans lui, rien ne se récupère et rien ne s'envoie pour rien.
        if (!authorizeFullOrAsk { scope.launch { treatNext(treatment) } }) return
        when (step) {
            FlowStep.RECOVER -> recover(stepNames, stepHook(treatment, step))
            FlowStep.UPLOAD_MP3 -> sendWithoutDialog(stepNames, DriveSendChoice.MP3_ONLY, stepHook(treatment, step))
            FlowStep.UPLOAD_VTT -> sendWithoutDialog(stepNames, DriveSendChoice.VTT_ONLY, stepHook(treatment, step))
            FlowStep.UPLOAD_PARTS -> scope.launch { uploadParts(stepNames.single(), stepHook(treatment, step)) }
            FlowStep.LAUNCH -> launchAssistant(treatment, kind, recordings, local)
        }
    }

    /** Dossiers Drive des parties déjà déposées pendant cette session, par enregistrement. Une relance les redépose sans renvoyer ce qui y est. */
    private val partsFolders = ConcurrentHashMap<String, PartsFolder>()

    /**
     * Étape « Découpe et envoi des parties » d'un MP3 trop long pour Claude : le MP3 du téléphone est coupé entre deux trames en parties de dix
     * minutes, déposées dans un dossier `<nom>.parties` du dossier Drive choisi. Le MP3 d'origine n'est ni modifié ni remplacé.
     */
    private suspend fun uploadParts(name: String, hook: StepHook) {
        if (liveFlow.value.sending) { say("Un envoi est déjà en cours. Réessaie dans un instant."); return }
        val admission = recoveryDeletionGuard.admitSend(setOf(name)) ?: run { say("Suppression en cours, envoi annulé."); return }
        jobs.begin()
        hook.start()
        liveFlow.update { it.copy(sending = true, sendNames = setOf(name)) }
        try {
            if (!authorizeOrAsk { hook.resume() }) return
            recoverySafety.withTransferLock {
                val captured = localRepository.awaitInitialized()
                val uri = captured.phoneTreeUri?.toUri() ?: return@withTransferLock
                val account = captured.driveAccount?.takeIf { it.isNotBlank() } ?: run {
                    say("Adresse du compte Google indisponible, envoi annulé.")
                    return@withTransferLock
                }
                readPhone()
                if (!phoneFlow.value.ok) { say(PHONE_FOLDER_LOST); return@withTransferLock }
                val recording = buildUi(captured, phoneFlow.value, driveFlow.value, box.status.value, liveFlow.value)
                    .recordings.firstOrNull { it.name == name }
                val file = recording?.phoneFiles?.get(FileKind.MP3) ?: run { say("Le MP3 n'est pas sur le téléphone."); return@withTransferLock }
                startWork()
                try {
                    partsFolders[name] = withContext(Dispatchers.IO) {
                        val drive = driveClientForCapturedAccount(LoggingHttp(UrlHttp(), { journal.add(Source.DRIVE, it) }), account, auth::tokens)
                        val (folder, _) = resolveFolder(captured, drive)
                        val store = PhoneFolder(app, uri)
                        val open = { store.open(file.fileName) }
                        val parts = Mp3Splitter.plan(open)
                        journal.add(Source.DRIVE, "${file.fileName} coupé en ${parts.size} parties de moins de ${Mp3Splitter.PART_SECONDS / 60} min")
                        PartsJob(drive, journal).run(folder.id, recording.type, name, parts, open) { done, total ->
                            publishSend(name, Progress(ProgressKind.SEND, minOf(done + 1, total), total, Progress.UNKNOWN))
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: IllegalArgumentException) {
                    journal.error(Source.DRIVE, "${file.fileName} : ${reasonOf(e)}")
                    say("Ce MP3 ne se découpe pas : ${reasonOf(e).replaceFirstChar { it.lowercase() }}.")
                } catch (e: Exception) {
                    journal.error(Source.DRIVE, "parties de ${file.fileName} : ${reasonOf(e)}")
                    say(if (e is DriveException && e.code == 401) DriveClient.RENEW_MESSAGE else reasonOf(e))
                }
                readDrive()
            }
        } finally {
            jobs.end()
            admission.close()
            liveFlow.update { it.copy(sending = false, send = null, sendName = null, sendNames = emptySet()) }
            hook.finish()
        }
    }

    /** Dernière étape : le message est construit, copié, Chrome s'ouvre et les attentes sont enregistrées. */
    private suspend fun launchAssistant(treatment: Treatment, kind: MessageKind, recordings: List<Recording>, local: LocalState) {
        val names = recordings.map { it.name }
        liveFlow.update { it.copy(treating = it.treating + names.associateWith { FlowStep.LAUNCH }) }
        try {
            val assistant = treatment.assistant
            val drive = driveFlow.value
            val folderName = local.knownFolders.firstOrNull { it.id == local.chosenFolderId }?.name ?: DriveClient.DEFAULT_FOLDER
            val template = local.assistantTemplates.templateFor(assistant, kind)
            val snapshots = mutableMapOf<String, List<DriveFileRef>>()
            val message: String
            val journalLine: String
            when (kind) {
                MessageKind.COMPLETE -> {
                    val recording = recordings.single()
                    val mp3 = AssistantFlow.driveMp3(recording.name, drive) ?: run { say("Le MP3 n'est pas sur Drive. Réessaie."); return }
                    val parts = if (Mp3Splitter.needsSplit(recording.size)) {
                        partsFolders[recording.name] ?: run { say("Les parties du MP3 ne sont pas sur Drive. Réessaie."); return }
                    } else null
                    message = AssistantMessage.render(template, recording, mp3.id, folderName, local.effectiveSynthesisPrompt, local.glossary, parts)
                    journalLine = AssistantLaunch.journalLine(assistant, mp3.name)
                }
                MessageKind.SUMMARY_ONLY -> {
                    val recording = recordings.single()
                    val vtt = AssistantFlow.driveVtt(recording.name, drive) ?: run { say("La transcription n'est pas sur Drive. Réessaie."); return }
                    if (treatment.redoSummary) {
                        val listing = listFolderReadonly(local) ?: run { say("Impossible de lire le dossier Drive. Réessaie."); return }
                        snapshots[recording.name] = AssistantFetch.snapshotOf(recording, listing)
                    }
                    message = AssistantMessage.renderSummaryOnly(template, recording, vtt.id, folderName, local.effectiveSynthesisPrompt, local.glossary)
                    journalLine = AssistantLaunch.journalLine(assistant, vtt.name)
                }
                MessageKind.BATCH -> {
                    val files = recordings.map { recording ->
                        recording to (AssistantFlow.driveMp3(recording.name, drive)?.id ?: run { say("Un MP3 n'est pas sur Drive. Réessaie."); return })
                    }
                    message = AssistantMessage.renderBatch(template, files, folderName, local.effectiveSynthesisPrompt, local.glossary)
                    journalLine = AssistantLaunch.batchJournalLine(assistant, files.size)
                }
            }
            val now = System.currentTimeMillis()
            val saved = update { state ->
                names.fold(state) { acc, name -> acc.withAssistantRequest(AssistantRequest(name, assistant, now, snapshots[name])) }
            }.await()
            if (saved.isFailure) return
            journal.add(Source.ASSISTANT, journalLine)
            val opened = withContext(Dispatchers.Main) {
                AssistantIntents.copy(app, message)
                AssistantIntents.open(app, AssistantLaunch.url(assistant, message).url)
            }
            if (opened) say(AssistantLaunch.COPIED_TOAST)
            else {
                update { state -> names.fold(state) { acc, name -> acc.withoutAssistantRequest(name) } }
                say("Aucun navigateur disponible. Le message est copié : colle-le dans ${assistant.label}.")
            }
        } finally {
            liveFlow.update { it.copy(treating = it.treating - names.toSet()) }
        }
    }

    /** Liste du dossier Drive choisi avec le droit de lecture ; null si elle ne se lit pas (l'erreur est au journal). */
    private suspend fun listFolderReadonly(local: LocalState): List<DriveFile>? {
        val folderId = local.chosenFolderId ?: return null
        val account = local.driveAccount?.takeIf { it.isNotBlank() } ?: return null
        val client = DriveClient(LoggingHttp(UrlHttp(), { journal.add(Source.DRIVE, it) }), auth.tokens(account, full = true))
        return attempt { withContext(Dispatchers.IO) { client.listEntries(folderId) } }.getOrElse { e ->
            journal.error(Source.DRIVE, "lecture du dossier Drive (assistant) : ${reasonOf(e)}")
            null
        }
    }

    private val assistantFetchMutex = Mutex()

    /** « Vérifier sur Drive » : copie le VTT et le MD de l'assistant absents du téléphone. Sans restriction d'éligibilité. */
    fun checkAssistantFiles(name: String) {
        scope.launch { fetchAssistantFiles(name, manual = true) }
    }

    /**
     * Copie sur le téléphone les VTT et MD déposés dans le dossier Drive choisi, lus avec le droit complet `drive`.
     * [only] nul : les enregistrements éligibles du rafraîchissement, sans jamais ouvrir d'écran d'accord (le droit doit déjà être donné).
     * [manual] : l'accord est demandé au premier usage et le résultat est annoncé.
     */
    private suspend fun fetchAssistantFiles(only: String?, manual: Boolean) {
        var local = localRepository.awaitInitialized()
        val folderId = local.chosenFolderId
        val account = local.driveAccount?.takeIf { it.isNotBlank() }
        val phoneUri = local.phoneTreeUri
        fun recordings() = buildUi(localFlow, phoneFlow.value, driveFlow.value, box.status.value, liveFlow.value).recordings
        if (local.assistantRequests.isNotEmpty()) update { it.withoutCompletedAssistantRequests(recordings()) }
        if (!local.driveEnabled || folderId == null || account == null || phoneUri == null) {
            if (manual) say("Active l'envoi vers Drive et choisis un dossier d'abord.")
            return
        }
        val candidates = recordings().filter { r ->
            if (only != null) r.name == only
            else AssistantFetch.eligibleForRefresh(r, local) && (FileKind.VTT !in r.phoneFiles || FileKind.MD !in r.phoneFiles)
        }
        if (candidates.isEmpty()) return
        if (manual) { if (!authorizeFullOrAsk { checkAssistantFiles(only!!) }) return }
        else if (attempt { auth.authorizeFull() }.getOrNull() !is AuthState.Granted) return
        assistantFetchMutex.withLock {
            if (liveFlow.value.deleting) { if (manual) say("Suppression en cours, vérification annulée."); return }
            val client = DriveClient(LoggingHttp(UrlHttp(), { journal.add(Source.DRIVE, it) }), auth.tokens(account, full = true))
            val remote = attempt { withContext(Dispatchers.IO) { client.listEntries(folderId) } }.getOrElse { e ->
                journal.error(Source.DRIVE, "lecture du dossier Drive (assistant) : ${reasonOf(e)}")
                if (manual) say(if (e is DriveException && e.code == 401) DriveClient.RENEW_MESSAGE else reasonOf(e))
                return
            }
            val destination = DriveDestination(account, folderId)
            val store = PhoneFolder(app, phoneUri.toUri())
            var wrote = false
            for (recording in candidates) {
                local = localFlow
                val items = AssistantFetch.plan(recording, remote, local.assistantIssues)
                val outcome = if (items.any { it.action == FetchAction.DOWNLOAD })
                    withContext(Dispatchers.IO) { AssistantFetchJob(client, store, journal, app.cacheDir).run(recording, items) }
                else FetchOutcome(emptyList(), emptyList(), emptyList())
                val request = local.assistantRequests.firstOrNull { it.recordingName == recording.name }
                if (outcome.fetched.isNotEmpty() || outcome.rejected.isNotEmpty()) {
                    wrote = wrote || outcome.fetched.isNotEmpty()
                    var closed = false
                    if (update { state -> AssistantFetch.apply(state, recording, request, outcome, destination).also { closed = request != null && it.assistantRequests.none { r -> r.recordingName == recording.name } } }.await().isFailure) return
                    if (closed && !(viewing == recording.name && foregroundBoxGate.isForeground)) AssistantNotifier.ready(app, recording.name, localFlow.recordingSubjects[recording.name])
                }
                if (manual) say(AssistantFetch.summary(items, outcome))
            }
            if (wrote) readPhoneAfterPromotion(phoneUri)
        }
    }

    /** Enregistre le modèle d'un assistant. Renvoie la raison du refus (modèle vide), ou null une fois enregistré. */
    fun saveAssistantTemplate(assistant: Assistant, kind: MessageKind, template: String): String? {
        AssistantMessage.validate(template)?.let { return it }
        update { it.copy(assistantTemplates = it.assistantTemplates.with(assistant, kind, template)) }
        return null
    }

    fun resetAssistantTemplate(assistant: Assistant, kind: MessageKind) {
        update { it.copy(assistantTemplates = it.assistantTemplates.reset(assistant, kind)) }
    }

    /** Annule l'attente d'un assistant : elle n'arrête pas l'assistant dans Chrome et ne touche à aucun fichier. */
    fun cancelAssistantWait(name: String) {
        update { it.withoutAssistantRequest(name) }
        note("Attente de l'assistant annulée : $name")
    }

    /**
     * Droit complet sur Drive (`drive`), demandé en autorisation incrémentale. Vrai s'il est donné ; sinon un message clair précède l'écran d'accord,
     * qui est émis, et [resume] reprendra l'action ; ou l'erreur est notée.
     */
    private suspend fun authorizeFullOrAsk(resume: () -> Unit): Boolean {
        val state = attempt { auth.authorizeFull() }.getOrElse { e ->
            failAuthorization(e, DriveClient.SCOPE_FULL)
            return false
        }
        return when (state) {
            is AuthState.Granted -> true
            is AuthState.NeedsUser -> {
                pendingScope = DriveClient.SCOPE_FULL
                afterGoogle = resume
                say(DriveAccess.ASK_MESSAGE)
                ask(UiRequest.GoogleConsent(state.intent))
                false
            }
        }
    }

    private val speakerRenamer by lazy {
        SpeakerRenamer(localRepository, phoneStore = { folder -> PhoneFolder(app, folder.toUri()) },
            onFilesPromoted = { folder -> readPhoneAfterPromotion(folder) }, log = journal)
    }

    /**
     * Applique [renames] (locuteur vers nom, ou origine rétablie) au VTT de l'enregistrement [name] en une écriture. Le résultat sort en message.
     * Sans VTT ou sans dossier du téléphone, rien n'est tenté. Le MD n'est pas touché.
     */
    fun renameSpeakers(name: String, renames: Map<SpeakerLabel, String>) {
        scope.launch {
            jobs.track {
                try {
                    val state = localRepository.awaitInitialized()
                    val recording = ui.value.recordings.firstOrNull { it.name == name }
                    val folderUri = state.phoneTreeUri
                    val vtt = recording?.phoneFiles?.get(FileKind.VTT)
                    if (recording == null || folderUri == null || vtt == null) {
                        say("La transcription n'est pas disponible sur le téléphone.")
                        return@track
                    }
                    when (val result = speakerRenamer.rename(vtt.fileName, folderUri, renames)) {
                        SpeakerRenameResult.Done -> {
                            val assistant = state.defaultAssistant
                            liveFlow.update {
                                it.copy(notice = speakerRenameMessage(result), noticeAction = NoticeAction("Refaire la synthèse avec ${assistant.label}", name, assistant))
                            }
                        }
                        is SpeakerRenameResult.Refused -> say(speakerRenameMessage(result))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    journal.error(Source.APP, "nommage de locuteur : ${reasonOf(e)}")
                    say(reasonOf(e))
                }
            }
        }
    }

    private suspend fun sendNow(request: DriveSendRequest, folder: String?, displayedNames: Set<String>, hook: StepHook? = null) {
        jobs.begin()
        hook?.start?.invoke()
        try {
            if (request.choice.persisted && update { it.copy(driveSendChoice = request.choice) }.await().isFailure) {
                say("Impossible d'enregistrer le choix Drive, envoi annulé.")
                return
            }
            if (!authorizeOrAsk { hook?.resume?.invoke() ?: send(request.names) }) return
            recoverySafety.withTransferLock {
                val captured = localRepository.awaitInitialized()
                if (captured.phoneTreeUri != folder) return@withTransferLock
                val uri = captured.phoneTreeUri?.toUri() ?: return@withTransferLock
                val account = captured.driveAccount?.takeIf { it.isNotBlank() } ?: run {
                    say("Adresse du compte Google indisponible, envoi annulé.")
                    return@withTransferLock
                }
                readPhone()
                if (!phoneFlow.value.ok) { say(PHONE_FOLDER_LOST); return@withTransferLock }
                val current = buildUi(captured, phoneFlow.value, driveFlow.value, box.status.value, liveFlow.value)
                val safeRecordings = DriveSync.confirmedSendable(current.recordings, current.drive, captured,
                    current.documentHashes, request, request.choice, displayedNames)
                if (safeRecordings.isEmpty()) return@withTransferLock
                // Le droit complet n'est demandé que pour écrire un fichier d'assistant que `drive.file` ne laisse pas modifier ; s'il est déjà donné, il sert à l'envoi.
                val fullState = attempt { auth.authorizeFull() }
                val full = fullState.getOrNull() is AuthState.Granted
                val destination = captured.chosenFolderId?.let { DriveDestination(account, it) }
                if (!full && destination != null && DriveSync.needsFullAccess(safeRecordings, request.choice, destination,
                        current.drive?.entries.orEmpty(), current.documentHashes, captured)) {
                    val resume = { hook?.resume?.invoke() ?: send(request.names) }
                    when (val asked = fullState.getOrNull()) {
                        is AuthState.NeedsUser -> {
                            pendingScope = DriveClient.SCOPE_FULL
                            afterGoogle = resume
                            say(DriveAccess.ASK_MESSAGE)
                            ask(UiRequest.GoogleConsent(asked.intent))
                        }
                        else -> failAuthorization(fullState.exceptionOrNull() ?: DriveException(401, DriveClient.RENEW_MESSAGE), DriveClient.SCOPE_FULL)
                    }
                    return@withTransferLock
                }
                startWork()
                withContext(Dispatchers.IO) { sendRecordings(uri, safeRecordings, request, captured, account, full) }
                readDrive()
            }
        } finally {
            jobs.end()
            liveFlow.update { it.copy(sending = false, send = null, sendName = null, sendNames = emptySet()) }
            hook?.finish?.invoke()
        }
    }

    /** Le compte, le dossier et les enregistrements proviennent de la confirmation. */
    private suspend fun sendRecordings(uri: Uri, recordings: List<Recording>, request: DriveSendRequest, captured: LocalState, account: String, full: Boolean) {
        val drive = driveClientForCapturedAccount(LoggingHttp(UrlHttp(), { journal.add(Source.DRIVE, it) }), account) { auth.tokens(it, full = full) }
        val folder = try {
            val (folder, resolved) = resolveFolder(captured, drive)
            if (captured.chosenFolderId == null && update {
                    if (it.chosenFolderId == captured.chosenFolderId && it.driveAccount == captured.driveAccount) it.withFoldersOf(resolved) else it
                }.await().isFailure) return
            folder
        } catch (e: Exception) {
            val message = folderMessage(e)
            journal.error(Source.DRIVE, message)
            say(message)
            return
        }
        val outcome = SendJob(drive, PhoneFolder(app, uri), journal, app.cacheDir)
            .run(folder, recordings, request.choice, DriveDestination(account, folder.id), captured.driveReceipts, ::publishSend, { result ->
                if (result is SendResult.Sent && result.receipt != null) {
                    localRepository.updateDurably { it.withDriveReceipt(result.receipt) }
                }
                // Le refus ne change pas le fichier : la preuve retirée avant la mise à jour est remise, pour ne pas le croire absent.
                if (result is SendResult.AccessDenied && result.restore != null) {
                    localRepository.updateDurably { it.withDriveReceipt(result.restore) }
                }
            }, explicitSelection = request.names != null, beforeUpdate = { destination, fileName ->
                localRepository.updateDurably { it.withoutDriveReceipt(destination, fileName) }
            }, mergeListing = { visible -> AssistantFetch.withFetchedEntries(visible, captured, DriveDestination(account, folder.id)) })
        update { applySendOutcome(it, outcome) }
        if (outcome is SendOutcome.Stopped) say(outcome.reason)
    }

    private fun publishSend(name: String, progress: Progress) {
        val current = liveFlow.value
        if (current.sendName == name && current.send?.label() == progress.label()) return
        liveFlow.update { it.copy(send = progress, sendName = name) }
    }

    /** Relance l'étape de l'erreur affichée, la première dans l'ordre de [Step]. */
    fun retry(name: String) {
        scope.launch {
            localRepository.awaitInitialized()
            val step = localFlow.errors[name]?.keys?.minByOrNull { it.ordinal }
            when {
                step == Step.RECOVER -> recover(listOf(name))
                step == Step.SEND -> send(listOf(name))
            }
        }
    }

    /**
     * « Accorder l'accès Drive et relancer » : demande le droit complet (écran de Google au besoin), retire l'état « Accès Drive à accorder »
     * de l'enregistrement, puis rouvre la fenêtre d'envoi pour lui seul. Sans cette action, un refus n'est jamais retenté.
     */
    fun grantDriveAccess(name: String) {
        scope.launch {
            localRepository.awaitInitialized()
            if (!authorizeFullOrAsk { grantDriveAccess(name) }) return@launch
            if (update { it.withoutError(name, Step.SEND) }.await().isFailure) return@launch
            send(listOf(name))
        }
    }

    // --- Réponses du système

    fun onBluetoothPermission(granted: Boolean) {
        val resume = afterBluetooth.also { afterBluetooth = null }
        if (granted && hasBluetooth()) resume?.invoke() else say("Les permissions Bluetooth sont nécessaires")
    }

    /**
     * Émet la demande de dossier ; elle sert aussi aux Réglages (« Changer »), sans action en attente.
     * Ignorée pendant une récupération ou un envoi : changer de dossier relâcherait le droit que le travail en cours utilise.
     * Un dossier reçu pendant un travail est ignoré de la même façon par [onPhoneFolderPicked].
     */
    fun choosePhoneFolder() {
        if (activeJobs > 0) return
        ask(UiRequest.PickPhoneFolder)
    }

    fun onPhoneFolderPicked(uri: Uri?) {
        val resume = afterPhoneFolder.also { afterPhoneFolder = null }
        if (uri == null) {
            say(NO_FOLDER)
            return
        }
        if (activeJobs > 0) {
            say(WAIT_FOR_TRANSFER)
            return
        }
        scope.launch {
            if (!recoverySafety.withTransferLock { keepPhoneFolder(uri) }) return@launch
            readPhone()
            resume?.invoke()
        }
    }

    /** Retient le droit sur le nouveau dossier, puis relâche celui de l'ancien. Faux si le système refuse. Les fichiers de l'ancien dossier restent en place. */
    private suspend fun keepPhoneFolder(uri: Uri): Boolean {
        localRepository.awaitInitialized()
        val previous = localFlow.phoneTreeUri
        try {
            withContext(Dispatchers.IO) { PhoneFolder.keep(app, uri) }
        } catch (e: SecurityException) {
            journal.error(Source.FS, PHONE_FOLDER_LOST)
            say(PHONE_FOLDER_LOST)
            return false
        }
        if (update { it.copy(phoneTreeUri = uri.toString()) }.await().isFailure) {
            if (previous != uri.toString()) withContext(Dispatchers.IO) { releasePhoneFolder(uri.toString()) }
            return false
        }
        journal.add(Source.FS, "Dossier du téléphone : ${PhoneFolder.displayPath(uri)}")
        if (previous != null && previous != uri.toString()) {
            journal.add(Source.APP, "Dossier du téléphone changé : ${displayPathOf(previous)} vers ${PhoneFolder.displayPath(uri)}")
            phoneFlow.value = PhoneSnapshot()
            withContext(Dispatchers.IO) { releasePhoneFolder(previous) }
        }
        return true
    }

    /** Chemin affiché d'un dossier gardé sous forme d'adresse ; l'adresse elle-même si elle ne se lit pas. */
    private fun displayPathOf(treeUri: String): String = runCatching { PhoneFolder.displayPath(treeUri.toUri()) }.getOrDefault(treeUri)

    private fun releasePhoneFolder(treeUri: String) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { app.contentResolver.releasePersistableUriPermission(treeUri.toUri(), flags) }
    }

    fun onGoogleResult(resultCode: Int, data: Intent?) {
        val resume = afterGoogle.also { afterGoogle = null }
        val scope = pendingScope
        when (val result = auth.result(resultCode, data, scope)) {
            GoogleResult.Granted -> resume?.invoke()
            is GoogleResult.Refused -> refuse(result.denied, scope)
        }
    }

    /** Refus de l'autorisation : message court à l'écran, détail au journal (message, code, nom du statut, portée), dernier refus gardé pour le diagnostic. */
    private fun refuse(denied: GoogleDenied, scope: String) {
        journal.error(Source.DRIVE, GoogleDiagnostic.journalLine(denied, GoogleDiagnostic.scopeLabel(scope)))
        liveFlow.update { it.copy(lastGoogleDenial = GoogleDenial(denied.message, System.currentTimeMillis())) }
        say(denied.message)
    }

    /**
     * Échec avant l'écran Google : une erreur de Google se détaille comme un refus ; un délai garde son message ; tout autre cas demande
     * de renouveler l'accès, avec la raison au journal.
     */
    private fun failAuthorization(e: Throwable, scope: String) {
        val denied = auth.describe(e)
        if (denied != null) return refuse(denied, scope)
        journal.error(Source.DRIVE, "accord Google (${GoogleDiagnostic.scopeLabel(scope)}) : ${reasonOf(e)}")
        say(if (e is TimeoutException) reasonOf(e) else DriveClient.RENEW_MESSAGE)
    }

    // --- Google Drive

    /** L'envoi n'est utile qu'avec l'accord Google : l'activer le demande tout de suite. */
    fun setDriveEnabled(on: Boolean) {
        val saved = update { if (on) it.copy(driveEnabled = true) else it.copy(driveEnabled = false).withoutErrors(Step.SEND) }
        scope.launch {
            if (saved.await().isFailure) return@launch
            note(if (on) "Envoi vers Drive activé" else "Envoi vers Drive désactivé")
            if (!on) {
                driveFlow.value = null
                return@launch
            }
            if (!authorizeOrAsk { setDriveEnabled(true) }) return@launch
            if (localFlow.chosenFolderId == null) rememberAccount()
            readDrive()
        }
    }

    fun chooseFolder(id: String) {
        val saved = update { it.copy(chosenFolderId = id) }
        scope.launch {
            val state = saved.await().getOrNull() ?: return@launch
            note("Dossier Drive choisi : ${state.knownFolders.firstOrNull { it.id == id }?.name ?: id}")
            folderChanged()
        }
    }

    /** Retire le dossier de la liste sans toucher à Drive. Retirer le dossier de dépôt revient au dossier par défaut « Dictée ». */
    fun forgetFolder(id: String) {
        val wasChosen = localFlow.chosenFolderId == id
        val name = localFlow.knownFolders.firstOrNull { it.id == id }?.name ?: id
        val saved = update { state ->
            state.copy(
                knownFolders = state.knownFolders.filter { it.id != id },
                chosenFolderId = state.chosenFolderId.takeIf { it != id },
            )
        }
        scope.launch {
            if (saved.await().isFailure) return@launch
            note("Dossier Drive retiré de la liste : $name")
            if (wasChosen) folderChanged()
        }
    }

    fun useDefaultFolder() {
        driveFolderAction({ useDefaultFolder() }, ::folderMessage) { drive ->
            resolveFolder(localFlow.copy(chosenFolderId = null), drive).second
        }
    }

    fun createFolder(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        driveFolderAction({ createFolder(name) }, ::folderMessage) { drive ->
            val folder = drive.createFolder(clean)
            val known = localFlow.knownFolders.filter { it.id != folder.id } + KnownFolder(folder.id, folder.name, FolderOrigin.CREATED)
            localFlow.copy(knownFolders = known, chosenFolderId = folder.id)
        }
    }

    fun openPicker() {
        scope.launch {
            val intent = attempt { auth.picker() }
                .onFailure { journal.error(Source.DRIVE, "sélecteur : ${reasonOf(it)}") }
                .getOrNull()
            if (intent == null) say("Sélecteur Drive indisponible") else ask(UiRequest.GooglePicker(intent))
        }
    }

    /** Le contrôle du dossier choisi, son ajout aux dossiers connus (origine [FolderOrigin.PICKED]) et son choix sont ceux de [resolveFolder]. */
    fun onPickerResult(data: Intent?) {
        val id = auth.picked(data)
        if (id == null) {
            say(NO_FOLDER)
            return
        }
        driveFolderAction({ onPickerResult(data) }, { "Dossier refusé : ${reasonOf(it)}" }) { drive ->
            resolveFolder(localFlow.copy(chosenFolderId = id), drive).second
        }
    }

    /** Dossier connu → accessible. Sans accord Google, aucun ne l'est. */
    suspend fun folderAccess(): Map<String, Boolean> = withContext(Dispatchers.IO) {
        localRepository.awaitInitialized()
        val folders = localFlow.knownFolders
        if (folders.isEmpty()) return@withContext emptyMap()
        val drive = driveClient()
        folders.associate { it.id to attempt { drive.checkFolder(it.id) }.isSuccess }
    }

    /**
     * Révoque l'accès, puis efface le compte et désactive l'envoi, même si Google n'a pas répondu : l'erreur est au journal.
     * L'adresse est relue dans Drive, car celle qui est gardée peut venir d'un autre compte ; si la lecture échoue, la gardée sert.
     * Sans aucune adresse, l'accès n'est pas révoqué.
     */
    fun disconnectGoogle() {
        scope.launch {
            localRepository.awaitInitialized()
            val account = readAccount() ?: localFlow.driveAccount
            if (account == null) {
                journal.add(Source.DRIVE, "Compte Google inconnu, accès non révoqué")
            } else {
                attempt { auth.revoke(account) }.onFailure { journal.error(Source.DRIVE, "révocation : ${reasonOf(it)}") }
            }
            if (update { it.copy(driveAccount = null, driveEnabled = false).withoutErrors(Step.SEND) }.await().isSuccess) {
                driveFlow.value = null
            }
        }
    }

    // --- Divers

    fun setTheme(theme: ThemeChoice) { appLocalState.setTheme(theme) }

    /** Renomme [old] dans le carnet des locuteurs ; un [new] invalide n'est pas écrit. */
    fun renameSpeakerName(old: String, new: String) {
        val name = SpeakerNames.validate(new) ?: return
        update { it.copy(speakerNames = SpeakerNames.rename(it.speakerNames, old, name)) }
    }

    fun removeSpeakerName(name: String) { update { it.copy(speakerNames = SpeakerNames.remove(it.speakerNames, name)) } }

    val treatmentForm = TreatmentForm(scope,
        savePrompt = { prompt -> update { it.copy(synthesisPrompt = prompt) }.await().getOrThrow() },
        saveGlossary = { glossary -> update { it.copy(glossary = glossary) }.await().getOrThrow() })

    /** Adresse du fichier dans le dossier du téléphone, null s'il est absent ou inaccessible. Lit le dossier : à appeler hors du fil principal. */
    suspend fun phoneUri(fileName: String): Uri? {
        localRepository.awaitInitialized()
        return localFlow.phoneTreeUri?.let { PhoneFolder(app, it.toUri()).uriOf(fileName) }
    }

    /** Segments du VTT affichés sur la fiche et leurs locuteurs (nom courant et origine). Le fichier n'est jamais modifié ; échec : message lisible. À appeler hors du fil principal. */
    suspend fun readTranscript(fileName: String): Result<TranscriptFile> {
        localRepository.awaitInitialized()
        val tree = localFlow.phoneTreeUri ?: return Result.failure(PhoneStoreException(PHONE_FOLDER_LOST))
        return try {
            val bytes = PhoneFolder(app, tree.toUri()).open(fileName).use { it.readBytes() }
            Result.success(TranscriptFile(WebVtt.parse(bytes), SpeakerNames.labels(bytes), SpeakerNames.firstCueStarts(bytes)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Texte du MD depuis le dossier courant, hors du fil principal. */
    suspend fun readSynthesis(mdName: String): Result<String> {
        val state = localRepository.awaitInitialized()
        val tree = state.phoneTreeUri ?: return Result.failure(PhoneStoreException(PHONE_FOLDER_LOST))
        return try {
            Result.success(PhoneFolder(app, tree.toUri()).open(mdName).use { it.readBytes() }.toString(Charsets.UTF_8))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun consumeMessage() = liveFlow.update { it.copy(message = null, messagePublication = null) }

    // --- Lectures

    private suspend fun readPhone() {
        localRepository.awaitInitialized()
        phoneMutex.withLock {
            val uri = localFlow.phoneTreeUri?.toUri()
            phoneFlow.value = if (uri == null) PhoneSnapshot() else withContext(Dispatchers.IO) { readFolder(uri, phoneFlow.value) }
        }
    }

    private suspend fun readPhoneAfterPromotion(folder: String) {
        localRepository.awaitInitialized()
        phoneMutex.withLock {
            if (localFlow.phoneTreeUri != folder) return@withLock
            val snapshot = try {
                withContext(Dispatchers.IO) { readFolder(folder.toUri(), phoneFlow.value) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                journal.error(Source.FS, "Lecture du dossier après promotion : ${reasonOf(e)}")
                phoneFlow.value.copy(ok = false, documentHashes = emptyMap())
            }
            if (localFlow.phoneTreeUri == folder) phoneFlow.value = snapshot.afterPromotion()
        }
    }

    /** Fichiers du dossier ; s'il ne répond pas, la dernière lecture marquée inaccessible, avec l'erreur au journal. */
    private fun readFolder(uri: Uri, last: PhoneSnapshot): PhoneSnapshot =
        try {
            if (!PhoneFolder.hasAccess(app, uri)) throw PhoneStoreException(PHONE_FOLDER_LOST)
            val folder = PhoneFolder(app, uri)
            val files = folder.list()
            val hashes = readDocumentHashes(files, { Hashing.sha256(folder, it) }) {
                journal.error(Source.FS, "Lecture du document : ${reasonOf(it)}")
            }
            last.copy(files = files, ok = true, documentHashes = hashes, folderUri = uri.toString())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            journal.error(Source.FS, if (e is PhoneStoreException) e.journalText else reasonOf(e))
            last.copy(ok = false, documentHashes = emptyMap())
        }

    /**
     * La liste du boîtier remplace `boxList` ; un échec garde la dernière, et [BoxConnection] l'a déjà noté au journal.
     * Faux si le boîtier n'a pas répondu ; vrai si la liste est lue, ou si rien n'est à lire (aucun boîtier, récupération ou recherche en cours).
     */
    private suspend fun readBoxList(): Boolean = recoverySafety.withTransferLock {
        readBoxListForForeground(foregroundBoxGate, localRepository, { liveFlow.value.recovering || searching })
            { address -> attempt { box.list(address) } }
    }

    /**
     * Sans accord Google, la liste reste nulle et une ligne DRIVE le note. Un échec de lecture garde la dernière liste.
     * Avec l'accord, l'adresse du compte est lue après la liste et hors du verrou : un Drive lent ne retient pas les autres lectures.
     */
    private suspend fun readDrive() {
        localRepository.awaitInitialized()
        if (driveMutex.withLock { readDriveLocked() }) rememberAccount()
    }

    /** Lit la liste du dossier choisi sous le verrou de [readDrive]. Vrai si l'accord Google est donné. */
    private suspend fun readDriveLocked(): Boolean {
        val state = localFlow
        val folderId = state.chosenFolderId
        if (!state.driveEnabled || folderId == null) {
            driveFlow.value = null
            return false
        }
        val granted = attempt { auth.authorize() }.getOrElse { e ->
            journal.error(Source.DRIVE, "accord Google : ${reasonOf(e)}")
            return false
        }
        return when (granted) {
            is AuthState.NeedsUser -> {
                driveFlow.value = null
                journal.add(Source.DRIVE, "Accord Google à donner, liste du dossier Drive non lue")
                false
            }
            is AuthState.Granted -> {
                readListing(folderId)
                true
            }
        }
    }

    private suspend fun readListing(folderId: String) {
        attempt { withContext(Dispatchers.IO) { driveClient().listEntries(folderId) } }
            .onSuccess { visible ->
                if (localFlow.chosenFolderId != folderId) return@onSuccess
                // Les fichiers récupérés d'un assistant ne sont pas visibles avec `drive.file` : leur preuve les garde connus, pour ne pas les renvoyer en doublon.
                val entries = localFlow.driveAccount?.let { AssistantFetch.withFetchedEntries(visible, localFlow, DriveDestination(it, folderId)) } ?: visible
                driveFlow.value = DriveListing(entries.associate { it.name to it.size }, entries)
            }
            .onFailure { journal.error(Source.DRIVE, "lecture du dossier Drive : ${reasonOf(it)}") }
    }

    // --- Aides

    /**
     * Applique et enregistre [change] par le même dépôt que les futures écritures durables.
     * Le dépôt publie l'état seulement après la réussite de l'écriture.
     */
    private fun update(change: (LocalState) -> LocalState) = localRepository.update(change)

    private fun say(message: String) = liveFlow.update { it.copy(message = message, messagePublication = null) }

    /**
     * Une action de l'utilisateur au journal, source APP, écrite hors du fil principal et dans l'ordre des actions.
     * Un journal illisible ou un disque plein ne lève rien ([Journal.add]) : la ligne manque, l'action a eu lieu.
     */
    private fun note(message: String) {
        scope.launch(saver) { journal.add(Source.APP, message) }
    }

    private fun ask(request: UiRequest) {
        requestFlow.tryEmit(request)
    }

    private fun askBluetooth(resume: () -> Unit) {
        afterBluetooth = resume
        ask(UiRequest.BluetoothPermission)
    }

    private fun askPhoneFolder(resume: () -> Unit) {
        afterPhoneFolder = resume
        ask(UiRequest.PickPhoneFolder)
    }

    private fun hasBluetooth(): Boolean = BLUETOOTH_PERMISSIONS.all { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Démarre le service de premier plan, et demande l'autorisation des notifications une fois par lancement de l'app. */
    private fun startWork() {
        WorkService.start(app)
        val needed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needed && notificationAsked.compareAndSet(false, true)) ask(UiRequest.NotificationPermission)
    }

    /**
     * Vrai si l'accord Google est donné. Sinon, la demande d'accord est émise et [resume] reprendra l'action, ou l'erreur est notée avec un message.
     * Un délai dépassé donne le message du délai, pas celui du renouvellement de l'accès.
     */
    private suspend fun authorizeOrAsk(resume: () -> Unit): Boolean {
        val state = attempt { auth.authorize() }.getOrElse { e ->
            failAuthorization(e, DriveClient.SCOPE)
            return false
        }
        return when (state) {
            is AuthState.Granted -> true
            is AuthState.NeedsUser -> {
                pendingScope = DriveClient.SCOPE
                afterGoogle = resume
                ask(UiRequest.GoogleConsent(state.intent))
                false
            }
        }
    }

    /** Action sur les dossiers Drive : accord Google, puis [action] hors du fil principal, qui rend l'état dont les dossiers sont retenus. */
    private fun driveFolderAction(resume: () -> Unit, describe: (Throwable) -> String, action: (DriveClient) -> LocalState) {
        scope.launch {
            localRepository.awaitInitialized()
            if (!authorizeOrAsk(resume)) return@launch
            attempt { withContext(Dispatchers.IO) { action(driveClient()) } }
                .onSuccess { resolved ->
                    if (update { it.withFoldersOf(resolved) }.await().isFailure) return@launch
                    note("Dossier Drive choisi : ${resolved.knownFolders.firstOrNull { it.id == resolved.chosenFolderId }?.name ?: resolved.chosenFolderId}")
                    folderChanged()
                }
                .onFailure { e ->
                    val message = describe(e)
                    journal.error(Source.DRIVE, message)
                    say(message)
                }
        }
    }

    /** La liste Drive affichée était celle de l'ancien dossier : elle est retirée, puis relue. */
    private fun folderChanged() {
        driveFlow.value = null
        scope.launch { readDrive() }
    }

    private fun folderMessage(e: Throwable): String =
        if (e is DriveException && e.code == UNAUTHORIZED) DriveClient.RENEW_MESSAGE else "Dossier Drive inaccessible : ${reasonOf(e)}"

    /**
     * Sans adresse gardée, lit celle du compte dans Drive et la garde. Une adresse gardée n'est pas relue, et une adresse absente ne l'efface pas.
     * Appelée une fois par lecture de Drive, après la liste, et par [setDriveEnabled] tant qu'aucun dossier n'est choisi.
     * La lecture est lente : si l'envoi vers Drive a été désactivé entre-temps (par exemple par [disconnectGoogle]), l'adresse lue n'est pas gardée.
     */
    private suspend fun rememberAccount() {
        if (localFlow.driveAccount != null) return
        readAccount()?.let { email -> update { if (it.driveEnabled) it.copy(driveAccount = email) else it }.await() }
    }

    /**
     * Adresse du compte Google, lue dans Drive hors du fil principal, ou null. Un échec, ou une réponse sans adresse, donne une ligne
     * DRIVE d'erreur, une seule par lancement de l'app : cet accord est donné à chaque lecture de Drive.
     * Elle ne dit pas que l'accès ne se révoquera pas : une adresse gardée peut encore servir ([disconnectGoogle]).
     */
    private suspend fun readAccount(): String? {
        val result = attempt { withContext(Dispatchers.IO) { driveClient().accountEmail() } }
        val email = result.getOrNull()
        if (email == null && accountFailureNoted.compareAndSet(false, true)) {
            val reason = result.exceptionOrNull()?.let(::reasonOf) ?: "absente de la réponse de Drive"
            journal.error(Source.DRIVE, "adresse du compte Google : $reason")
        }
        return email
    }

    private fun LocalState.withFoldersOf(other: LocalState) = copy(knownFolders = other.knownFolders, chosenFolderId = other.chosenFolderId)

    private fun driveClient() = DriveClient(LoggingHttp(UrlHttp(), { journal.add(Source.DRIVE, it) }), auth.tokens())

    /**
     * Met un fichier Drive à la corbeille. Les VTT et MD déposés par un assistant ne sont pas créés par l'app : avec `drive.file`, Drive
     * refuse (403). On essaie donc d'abord avec le droit complet `drive`, s'il est déjà accordé ; sinon (jeton à demander, 401) avec
     * `drive.file`. Un refus « fichier créé par un assistant » est remplacé par un message qui dit quoi faire.
     */
    private suspend fun trashOnDrive(fileId: String) = withContext(Dispatchers.IO) {
        val account = localRepository.awaitInitialized().driveAccount?.takeIf { it.isNotBlank() }
        val http = LoggingHttp(UrlHttp(), { journal.add(Source.DRIVE, it) })
        try {
            try {
                DriveClient(http, auth.tokens(account, full = true)).trash(fileId)
            } catch (e: DriveException) {
                if (e.code != 401) throw e
                DriveClient(http, auth.tokens(account)).trash(fileId)
            }
        } catch (e: Exception) {
            if (DriveAccess.isFileDenied(e)) throw DriveException(403, DriveAccess.DELETE_MESSAGE, DriveAccess.REASON)
            throw e
        }
    }

    /** Un indicateur inconnu donne une ligne BLE par nom et par lancement de l'app : la liste est fusionnée à chaque changement. */
    private fun noteUnknownFlag(name: String, flag: Int) {
        if (!loggedFlags.add(name)) return
        val text = if (flag < 0) "absent" else "%02x inconnu".format(flag)
        journal.add(Source.BLE, "$name : indicateur $text, type Note retenu")
    }

    private fun buildUi(local: LocalState, phone: PhoneSnapshot, drive: DriveListing?, link: LinkStatus, live: Live): UiState {
        val listing = drive.takeIf { local.driveEnabled }
        val busy = Busy(live.recoveryName, live.recovery?.percent ?: 0, live.sendName, live.treating)
        return UiState(
            local = local,
            recordings = Recordings.merge(local.boxList, phone.files, listing, local.errors, busy, ::noteUnknownFlag),
            link = if (local.deviceAddress == null) LinkStatus.NONE else link,
            refreshing = live.refreshing || live.connectingBoxLists > 0,
            recovering = live.recovering,
            sending = live.sending,
            recovery = live.recovery,
            send = live.send,
            driveSendRequest = live.driveSendRequest,
            deletionRequest = live.deletionRequest,
            deleting = live.deleting,
            notice = live.notice,
            settingBox = live.settingBox,
            boxStatusFresh = isBoxStatusFresh(local.deviceAddress, live.boxStatusAddress, link),
            phoneFolder = local.phoneTreeUri?.let { runCatching { PhoneFolder.displayPath(it.toUri()) }.getOrDefault(it) },
            phoneFolderOk = phone.ok,
            phoneRevision = phone.revision,
            documentHashes = phone.hashesFor(local.phoneTreeUri),
            drive = listing,
            busy = busy,
            message = live.message,
            noticeAction = live.noticeAction,
            lastGoogleDenial = live.lastGoogleDenial,
            help = live.help,
            settingsRequest = live.settingsRequest,
        )
    }

    private companion object {
        const val UNAUTHORIZED = 401
    }
}
