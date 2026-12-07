package top.supergeoff.dictee

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Présentation commune à la fiche et à la liste, calculée sans dépendance Android. */
enum class PipelineStage { PHONE, VTT, MD, DRIVE }
enum class PipelineStatus { DONE, RUNNING, WAITING, TODO, ERROR }
data class PipelineStep(val stage: PipelineStage, val status: PipelineStatus, val label: String, val reason: String? = null)
data class PipelineReason(val stage: PipelineStage, val text: String)
enum class PipelineAction {
    CANCEL_VTT, CANCEL_MD, REMOVE_FROM_QUEUE, RETRY_RECOVERY, RECOVER, RETRY_VTT,
    CREATE_VTT_AND_MD, CREATE_VTT, RETRY_MD, OPEN_SETTINGS, CREATE_MD, REDO_MD, RETRY_SEND, SEND,
    LAUNCH_CLAUDE, LAUNCH_GEMINI, CHECK_DRIVE, CANCEL_ASSISTANT_WAIT,
}
data class PipelineButton(val action: PipelineAction, val label: String, val enabled: Boolean = true, val secondary: Boolean = false)
data class PipelinePresentation(
    val steps: List<PipelineStep>, val reason: PipelineReason?, val button: PipelineButton?, val badge: String, val queueRank: Int?,
    /** Boutons du traitement par assistant, sous l'action principale : lancer Claude ou Gemini, ou vérifier et annuler pendant l'attente. */
    val assistantActions: List<PipelineButton> = emptyList(),
)
enum class SettingsDestination { STORAGE, TRANSCRIPTION, SYNTHESIS }

fun PipelinePresentation.settingsDestination(input: PipelineInput): SettingsDestination {
    val waiting = steps.single { it.stage == PipelineStage.VTT }
    if (button?.action != PipelineAction.OPEN_SETTINGS || waiting.status != PipelineStatus.WAITING) return SettingsDestination.SYNTHESIS
    val request = input.local.automaticProcessingRequests.lastOrNull {
        it.recordingName == input.recording.name && it.phase == AutomaticProcessingPhase.WAITING_SETTINGS
    }
    return if (request != null && request.folderUri != input.local.phoneTreeUri) SettingsDestination.STORAGE
    else SettingsDestination.TRANSCRIPTION
}

data class PipelineInput(
    val recording: Recording, val local: LocalState, val busy: Busy, val drive: DriveListing?, val connected: Boolean,
    val synthesisConfigured: Boolean, val provenance: ProvenanceStatus = ProvenanceStatus.UNKNOWN,
    val documentHashes: Map<String, String> = emptyMap(),
)

fun canRetrySuspendedSynthesis(task: TranscriptionTask): Boolean {
    val work = task.synthesis ?: return false
    val context = work.context ?: return false
    return task.phase == TranscriptionPhase.SYNTHESIZING && work.phase == SynthesisPhase.SUSPENDED &&
        (work.stagedSha256 != null || (!context.vttSha256.isNullOrBlank() && !context.systemPrompt.isNullOrBlank()))
}

object RecordingPipeline {
    fun calculate(input: PipelineInput): PipelinePresentation {
        val r = input.recording
        val errors = input.local.errors[r.name].orEmpty()
        val active = input.local.transcriptionTasks.filter { !it.phase.isTerminal() && !it.suspended && it.phase != TranscriptionPhase.CANCEL_REQUESTED }.sortedBy { it.recordingName }
        val rank = active.indexOfFirst { it.recordingName == r.name }.let { if (it < 0) null else it + 1 }
        val task = active.firstOrNull { it.recordingName == r.name }
            ?: input.local.transcriptionTasks.lastOrNull { it.recordingName == r.name }
        val synthesis = task?.synthesis
        val inSynthesis = task?.phase == TranscriptionPhase.SYNTHESIZING
        val hasMp3 = FileKind.MP3 in r.phoneFiles
        val hasVtt = FileKind.VTT in r.phoneFiles
        val hasMd = FileKind.MD in r.phoneFiles
        val destination = input.local.driveAccount?.let { account -> input.local.chosenFolderId?.let { DriveDestination(account, it) } }
        fun presentOnDrive(kind: FileKind): Boolean = input.drive?.let { listing ->
            if (kind == FileKind.MP3) Recordings.mp3InDrive(r.name, listing)
            else listing.files.keys.any { fileName ->
                RecordName.parse(fileName)?.let { it.name == r.name && it.kind == kind } == true
            }
        } == true
        fun confirmedOnDrive(kind: FileKind): Boolean = destination != null && input.drive?.let { listing ->
            DriveSync.hasConfirmedCopy(r.name, kind, destination, listing.entries, input.local.driveReceipts)
        } == true
        fun unverified(stage: PipelineStage) = step(stage, PipelineStatus.TODO, "Absent", "Copie distante non vérifiée.")
        val assistantWait = input.local.assistantRequests.firstOrNull { it.recordingName == r.name }
        val assistantWaitLabel = assistantWait?.let { "En attente de ${it.assistant.label}" }
        fun issueFor(kind: FileKind) = input.local.assistantIssues.lastOrNull { it.recordingName == r.name && it.kind == kind }
        val waitingReason = rank?.let { "${ordinal(it)} dans la file. Aucun appel n'est parti." }
        val phone = when {
            hasMp3 -> step(PipelineStage.PHONE, PipelineStatus.DONE, "Fait")
            input.busy.recovering == r.name -> step(PipelineStage.PHONE, PipelineStatus.RUNNING, "${input.busy.recoveringPercent} %")
            errors[Step.RECOVER] != null -> step(PipelineStage.PHONE, PipelineStatus.ERROR, "Erreur", errors[Step.RECOVER])
            confirmedOnDrive(FileKind.MP3) -> step(PipelineStage.PHONE, PipelineStatus.DONE, "Sur Drive")
            presentOnDrive(FileKind.MP3) -> unverified(PipelineStage.PHONE)
            r.onBox -> step(PipelineStage.PHONE, PipelineStatus.TODO, "Sur le boîtier")
            else -> step(PipelineStage.PHONE, PipelineStatus.TODO, "Absent")
        }
        val automaticWaiting = input.local.automaticProcessingRequests.lastOrNull {
            it.recordingName == r.name && it.phase == AutomaticProcessingPhase.WAITING_SETTINGS
        }?.takeIf { input.busy.recovering != r.name && rank == null && task?.phase != TranscriptionPhase.CANCEL_REQUESTED }
        val vttError = task?.takeIf { !inSynthesis && (it.phase == TranscriptionPhase.FAILED || it.suspended) }
        val vtt = when {
            task?.phase == TranscriptionPhase.CANCEL_REQUESTED || (rank == 1 && !inSynthesis) -> {
                val label = if (task?.phase == TranscriptionPhase.CANCEL_REQUESTED) "Annulation" else
                    task?.progress?.let { "${(it * 100).toInt().coerceIn(0, 100)} %" } ?: "Transcription"
                step(PipelineStage.VTT, PipelineStatus.RUNNING, label)
            }
            rank != null && !inSynthesis -> step(PipelineStage.VTT, PipelineStatus.WAITING, "En attente", waitingReason)
            vttError?.phase in setOf(TranscriptionPhase.SUBMITTING, TranscriptionPhase.UNKNOWN_SUBMISSION) -> step(PipelineStage.VTT, PipelineStatus.ERROR, "Envoi incertain", "La demande a peut-être été reçue. Relance impossible sans risque de double soumission.")
            vttError != null && isLocalTranscriptionAbandon(vttError) -> step(PipelineStage.VTT, PipelineStatus.ERROR, "Contexte incomplet", "La relance est indisponible car le contexte de transcription est incomplet.")
            vttError != null -> step(PipelineStage.VTT, PipelineStatus.ERROR, "Erreur", vttError.suspensionReason ?: vttError.error ?: "Transcription impossible.")
            errors[Step.TRANSCRIBE] != null && !hasVtt -> step(PipelineStage.VTT, PipelineStatus.ERROR, "Erreur", errors[Step.TRANSCRIBE])
            automaticWaiting != null -> step(PipelineStage.VTT, PipelineStatus.WAITING, "À configurer", automaticWaiting.reason)
            hasVtt -> step(PipelineStage.VTT, PipelineStatus.DONE, "Fait")
            issueFor(FileKind.VTT) != null -> step(PipelineStage.VTT, PipelineStatus.TODO, "VTT invalide",
                "Le VTT de l'assistant est invalide : ${issueFor(FileKind.VTT)!!.reason} Il n'a pas été copié sur le téléphone.")
            assistantWaitLabel != null -> step(PipelineStage.VTT, PipelineStatus.WAITING, assistantWaitLabel, "Le traitement se fait dans Chrome.")
            confirmedOnDrive(FileKind.VTT) -> step(PipelineStage.VTT, PipelineStatus.DONE, "Sur Drive")
            presentOnDrive(FileKind.VTT) -> unverified(PipelineStage.VTT)
            !hasMp3 -> step(PipelineStage.VTT, PipelineStatus.TODO, "Absent")
            else -> step(PipelineStage.VTT, PipelineStatus.TODO, "À faire")
        }
        val mdSuspended = synthesis?.phase == SynthesisPhase.SUSPENDED && input.synthesisConfigured
        val mdRetryAvailable = task != null && canRetrySuspendedSynthesis(task)
        val md = when {
            rank != null && inSynthesis && rank == 1 -> {
                val attempt = synthesis?.attempts?.coerceAtLeast(1) ?: 1
                val reason = synthesis?.takeIf { it.phase == SynthesisPhase.READY }?.nextAttemptAtMillis?.let {
                    "Nouvelle tentative à ${Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))}"
                }
                step(PipelineStage.MD, PipelineStatus.RUNNING, "Synthèse $attempt/3", reason)
            }
            rank != null && inSynthesis -> step(PipelineStage.MD, PipelineStatus.WAITING, "En attente", waitingReason)
            mdSuspended -> step(PipelineStage.MD, PipelineStatus.ERROR, "Suspendue", if (!mdRetryAvailable) "Relance indisponible : contexte de synthèse incomplet." else synthesis?.suspensionReason ?: task?.suspensionReason ?: "Synthèse suspendue.")
            hasMd && input.provenance == ProvenanceStatus.STALE -> step(PipelineStage.MD, PipelineStatus.TODO, "Ancien VTT", "Cette synthèse utilise l'ancien VTT.")
            hasMd -> step(PipelineStage.MD, PipelineStatus.DONE, "Fait")
            issueFor(FileKind.MD) != null -> step(PipelineStage.MD, PipelineStatus.TODO, "MD non copié",
                "Le MD de l'assistant n'a pas été copié : ${issueFor(FileKind.MD)!!.reason}")
            assistantWaitLabel != null -> step(PipelineStage.MD, PipelineStatus.WAITING, assistantWaitLabel, "Le traitement se fait dans Chrome.")
            confirmedOnDrive(FileKind.MD) -> step(PipelineStage.MD, PipelineStatus.DONE, "Sur Drive")
            presentOnDrive(FileKind.MD) -> unverified(PipelineStage.MD)
            !hasMp3 -> step(PipelineStage.MD, PipelineStatus.TODO, "Absent")
            !input.synthesisConfigured -> step(PipelineStage.MD, PipelineStatus.TODO, "À configurer", "Configure la synthèse dans les réglages.")
            else -> step(PipelineStage.MD, PipelineStatus.TODO, "À faire")
        }
        val drive = when {
            input.busy.sending == r.name -> step(PipelineStage.DRIVE, PipelineStatus.RUNNING, "Envoi")
            errors[Step.SEND] != null -> step(PipelineStage.DRIVE, PipelineStatus.ERROR, "Erreur", errors[Step.SEND])
            input.local.driveEnabled && input.drive != null && destination != null && DriveSync.isComplete(r, input.local.driveSendChoice, destination, input.drive.entries, input.documentHashes, input.local.driveReceipts) ->
                step(PipelineStage.DRIVE, PipelineStatus.DONE, "Sur Drive")
            !input.local.driveEnabled -> step(PipelineStage.DRIVE, PipelineStatus.TODO, "Désactivé")
            else -> step(PipelineStage.DRIVE, PipelineStatus.TODO, "À faire")
        }
        val steps = listOf(phone, vtt, md, drive)
        val reason = steps.firstOrNull { it.reason != null }?.let { PipelineReason(it.stage, it.reason!!) }
        val button = when {
            task?.phase == TranscriptionPhase.CANCEL_REQUESTED ->
                button(PipelineAction.CANCEL_VTT, "Annulation en cours", enabled = false, secondary = true)
            rank == 1 && inSynthesis -> button(PipelineAction.CANCEL_MD, "Annuler la synthèse", secondary = true)
            rank == 1 -> button(PipelineAction.CANCEL_VTT, "Annuler la transcription", secondary = true)
            rank != null -> button(PipelineAction.REMOVE_FROM_QUEUE, "Retirer de la file", secondary = true)
            input.busy.recovering == r.name -> null
            errors[Step.RECOVER] != null -> button(PipelineAction.RETRY_RECOVERY, "Réessayer", input.connected)
            !hasMp3 && r.onBox -> button(PipelineAction.RECOVER, "Récupérer", input.connected)
            automaticWaiting != null && vtt.status == PipelineStatus.WAITING -> button(PipelineAction.OPEN_SETTINGS, "Ouvrir les réglages")
            !hasMp3 && input.local.driveEnabled && Recordings.toSendCurrent(listOf(r), input.drive, input.local, input.documentHashes).isNotEmpty() ->
                button(PipelineAction.SEND, "Envoyer sur Drive")
            !hasMp3 -> null
            vttError != null && vttError.suspended && (vttError.phase in setOf(TranscriptionPhase.SUBMITTING, TranscriptionPhase.UNKNOWN_SUBMISSION) || isLocalTranscriptionAbandon(vttError)) -> button(PipelineAction.RETRY_VTT, "Relance indisponible", enabled = false)
            vtt.status == PipelineStatus.ERROR -> button(PipelineAction.RETRY_VTT, "Réessayer le VTT")
            !hasVtt && !hasMd -> button(PipelineAction.CREATE_VTT_AND_MD, "Créer le VTT et le MD")
            !hasVtt -> button(PipelineAction.CREATE_VTT, "Créer le VTT")
            mdSuspended -> button(PipelineAction.RETRY_MD, "Relancer le MD", enabled = mdRetryAvailable)
            !hasMd && !input.synthesisConfigured -> button(PipelineAction.OPEN_SETTINGS, "Ouvrir les réglages")
            !hasMd -> button(PipelineAction.CREATE_MD, "Créer le MD")
            input.provenance == ProvenanceStatus.STALE -> button(PipelineAction.REDO_MD, "Relancer le MD")
            errors[Step.SEND] != null && input.local.driveEnabled -> button(PipelineAction.RETRY_SEND, "Réessayer l'envoi")
            input.local.driveEnabled && drive.status == PipelineStatus.TODO && Recordings.toSendCurrent(listOf(r), input.drive, input.local, input.documentHashes).isNotEmpty() -> button(PipelineAction.SEND, "Envoyer sur Drive")
            else -> null
        }
        val badge = when {
            steps.any { it.status == PipelineStatus.ERROR } -> "Erreur"
            phone.status == PipelineStatus.RUNNING -> "Récupération ${input.busy.recoveringPercent} %"
            vtt.status == PipelineStatus.RUNNING -> if (vtt.label.endsWith("%")) "Transcription ${vtt.label}" else "Transcription…"
            md.status == PipelineStatus.RUNNING -> "Synthèse…"
            drive.status == PipelineStatus.RUNNING -> "Envoi…"
            assistantWaitLabel != null && (!hasVtt || !hasMd) -> assistantWaitLabel
            steps.any { it.status == PipelineStatus.WAITING } -> "En attente"
            drive.status == PipelineStatus.DONE && md.status == PipelineStatus.DONE && vtt.status == PipelineStatus.DONE -> "Sur Drive"
            md.status == PipelineStatus.DONE -> "MD"
            vtt.status == PipelineStatus.DONE -> "VTT"
            phone.status == PipelineStatus.DONE -> "MP3"
            r.onBox -> "Sur le boîtier"
            else -> "Absent"
        }
        val mp3OnDrive = input.drive?.let { Recordings.mp3InDrive(r.name, it) } == true
        val assistantActions = when {
            hasVtt && hasMd -> emptyList()
            assistantWait != null -> listOf(
                button(PipelineAction.CHECK_DRIVE, "Vérifier sur Drive", secondary = true),
                button(PipelineAction.CANCEL_ASSISTANT_WAIT, "Annuler l'attente", secondary = true),
            )
            !input.local.driveEnabled || !(hasMp3 || mp3OnDrive) -> emptyList()
            else -> listOf(
                button(PipelineAction.LAUNCH_CLAUDE, "Traiter avec Claude", enabled = rank == null, secondary = true),
                button(PipelineAction.LAUNCH_GEMINI, "Traiter avec Gemini", enabled = rank == null, secondary = true),
            )
        }
        return PipelinePresentation(steps, reason, button, badge, rank, assistantActions)
    }

    private fun step(stage: PipelineStage, status: PipelineStatus, label: String, reason: String? = null) = PipelineStep(stage, status, label, reason)
    private fun button(action: PipelineAction, label: String, enabled: Boolean = true, secondary: Boolean = false) =
        PipelineButton(action, label, enabled, secondary)
    private fun ordinal(rank: Int) = if (rank == 1) "1er" else "${rank}e"
}
