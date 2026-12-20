package top.supergeoff.dictee

/** Présentation commune à la fiche et à la liste, calculée sans dépendance Android. */
enum class PipelineStage { PHONE, VTT, MD, DRIVE }
enum class PipelineStatus { DONE, RUNNING, WAITING, TODO, ERROR }
data class PipelineStep(val stage: PipelineStage, val status: PipelineStatus, val label: String, val reason: String? = null)
data class PipelineReason(val stage: PipelineStage, val text: String)
enum class PipelineAction {
    RETRY_RECOVERY, RECOVER, RETRY_SEND, SEND, GRANT_ACCESS,
    TREAT_DEFAULT, TREAT_OTHER, CHECK_NOW, CANCEL_ASSISTANT_WAIT,
}
data class PipelineButton(val action: PipelineAction, val label: String, val enabled: Boolean = true, val secondary: Boolean = false)
data class PipelinePresentation(
    val steps: List<PipelineStep>, val reason: PipelineReason?, val button: PipelineButton?, val badge: String,
    /** Boutons du traitement par assistant, sous l'action principale : traiter avec l'assistant par défaut ou l'autre, ou vérifier et annuler pendant l'attente. */
    val assistantActions: List<PipelineButton> = emptyList(),
    /** Étape en cours du parcours « Traiter » (« Récupération du MP3… »), sinon null. */
    val treatingLabel: String? = null,
)

data class PipelineInput(
    val recording: Recording, val local: LocalState, val busy: Busy, val drive: DriveListing?, val connected: Boolean,
    val documentHashes: Map<String, String> = emptyMap(),
)

object RecordingPipeline {
    fun calculate(input: PipelineInput): PipelinePresentation {
        val r = input.recording
        val errors = input.local.errors[r.name].orEmpty()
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
        val phone = when {
            hasMp3 -> step(PipelineStage.PHONE, PipelineStatus.DONE, "Fait")
            input.busy.recovering == r.name -> step(PipelineStage.PHONE, PipelineStatus.RUNNING, "${input.busy.recoveringPercent} %")
            errors[Step.RECOVER] != null -> step(PipelineStage.PHONE, PipelineStatus.ERROR, "Erreur", errors[Step.RECOVER])
            confirmedOnDrive(FileKind.MP3) -> step(PipelineStage.PHONE, PipelineStatus.DONE, "Sur Drive")
            presentOnDrive(FileKind.MP3) -> unverified(PipelineStage.PHONE)
            r.onBox -> step(PipelineStage.PHONE, PipelineStatus.TODO, "Sur le boîtier")
            else -> step(PipelineStage.PHONE, PipelineStatus.TODO, "Absent")
        }
        val vtt = when {
            hasVtt -> step(PipelineStage.VTT, PipelineStatus.DONE, "Fait")
            issueFor(FileKind.VTT) != null -> step(PipelineStage.VTT, PipelineStatus.TODO, "VTT invalide",
                "Le VTT de l'assistant est invalide : ${issueFor(FileKind.VTT)!!.reason} Il n'a pas été copié sur le téléphone.")
            assistantWaitLabel != null -> step(PipelineStage.VTT, PipelineStatus.WAITING, assistantWaitLabel, "Le traitement se fait dans Chrome.")
            confirmedOnDrive(FileKind.VTT) -> step(PipelineStage.VTT, PipelineStatus.DONE, "Sur Drive")
            presentOnDrive(FileKind.VTT) -> unverified(PipelineStage.VTT)
            !hasMp3 -> step(PipelineStage.VTT, PipelineStatus.TODO, "Absent")
            else -> step(PipelineStage.VTT, PipelineStatus.TODO, "À faire")
        }
        val md = when {
            hasMd -> step(PipelineStage.MD, PipelineStatus.DONE, "Fait")
            issueFor(FileKind.MD) != null -> step(PipelineStage.MD, PipelineStatus.TODO, "MD non copié",
                "Le MD de l'assistant n'a pas été copié : ${issueFor(FileKind.MD)!!.reason}")
            assistantWaitLabel != null -> step(PipelineStage.MD, PipelineStatus.WAITING, assistantWaitLabel, "Le traitement se fait dans Chrome.")
            confirmedOnDrive(FileKind.MD) -> step(PipelineStage.MD, PipelineStatus.DONE, "Sur Drive")
            presentOnDrive(FileKind.MD) -> unverified(PipelineStage.MD)
            !hasMp3 -> step(PipelineStage.MD, PipelineStatus.TODO, "Absent")
            else -> step(PipelineStage.MD, PipelineStatus.TODO, "À faire")
        }
        val drive = when {
            input.busy.sending == r.name -> step(PipelineStage.DRIVE, PipelineStatus.RUNNING, "Envoi")
            DriveAccess.isPending(errors) -> step(PipelineStage.DRIVE, PipelineStatus.ERROR, DriveAccess.STATUS, DriveAccess.REASON_TEXT)
            errors[Step.SEND] != null -> step(PipelineStage.DRIVE, PipelineStatus.ERROR, "Erreur", errors[Step.SEND])
            input.local.driveEnabled && input.drive != null && destination != null && DriveSync.isComplete(r, input.local.driveSendChoice, destination, input.drive.entries, input.documentHashes, input.local.driveReceipts) ->
                step(PipelineStage.DRIVE, PipelineStatus.DONE, "Sur Drive")
            !input.local.driveEnabled -> step(PipelineStage.DRIVE, PipelineStatus.TODO, "Désactivé")
            else -> step(PipelineStage.DRIVE, PipelineStatus.TODO, "À faire")
        }
        val steps = listOf(phone, vtt, md, drive)
        val reason = steps.firstOrNull { it.reason != null }?.let { PipelineReason(it.stage, it.reason!!) }
        val toSend = Recordings.toSendCurrent(listOf(r), input.drive, input.local, input.documentHashes).isNotEmpty()
        val button = when {
            input.busy.recovering == r.name -> null
            errors[Step.RECOVER] != null -> button(PipelineAction.RETRY_RECOVERY, "Réessayer", input.connected)
            !hasMp3 && r.onBox -> button(PipelineAction.RECOVER, "Récupérer", input.connected)
            DriveAccess.isPending(errors) && input.local.driveEnabled -> button(PipelineAction.GRANT_ACCESS, "Accorder l'accès Drive et relancer")
            !hasMp3 && input.local.driveEnabled && toSend -> button(PipelineAction.SEND, "Envoyer sur Drive")
            !hasMp3 -> null
            errors[Step.SEND] != null && input.local.driveEnabled -> button(PipelineAction.RETRY_SEND, "Réessayer l'envoi")
            input.local.driveEnabled && drive.status == PipelineStatus.TODO && toSend -> button(PipelineAction.SEND, "Envoyer sur Drive")
            else -> null
        }
        val badge = when {
            steps.any { it.status == PipelineStatus.ERROR } -> "Erreur"
            phone.status == PipelineStatus.RUNNING -> "Récupération ${input.busy.recoveringPercent} %"
            drive.status == PipelineStatus.RUNNING -> "Envoi…"
            assistantWaitLabel != null && (!hasVtt || !hasMd) -> assistantWaitLabel
            drive.status == PipelineStatus.DONE && md.status == PipelineStatus.DONE && vtt.status == PipelineStatus.DONE -> "Sur Drive"
            md.status == PipelineStatus.DONE -> "Synthèse"
            vtt.status == PipelineStatus.DONE -> "Transcription"
            phone.status == PipelineStatus.DONE -> "MP3"
            r.onBox -> "Sur le boîtier"
            else -> "Absent"
        }
        val mp3OnDrive = input.drive?.let { Recordings.mp3InDrive(r.name, it) } == true
        val treating = input.busy.treating[r.name]
        val default = input.local.defaultAssistant
        val assistantActions = when {
            treating != null -> emptyList()
            hasVtt && hasMd -> emptyList()
            assistantWait != null -> listOf(
                button(PipelineAction.CHECK_NOW, "Vérifier maintenant", secondary = true),
                button(PipelineAction.CANCEL_ASSISTANT_WAIT, "Annuler l'attente", secondary = true),
            )
            !(hasMp3 || mp3OnDrive || r.onBox) -> emptyList()
            else -> listOf(
                button(PipelineAction.TREAT_DEFAULT, "Traiter avec ${default.label}"),
                button(PipelineAction.TREAT_OTHER, "Utiliser ${default.other.label}", secondary = true),
            )
        }
        return PipelinePresentation(steps, reason, button, if (treating != null) treating.label else badge, assistantActions, treating?.label)
    }

    private fun step(stage: PipelineStage, status: PipelineStatus, label: String, reason: String? = null) = PipelineStep(stage, status, label, reason)
    private fun button(action: PipelineAction, label: String, enabled: Boolean = true, secondary: Boolean = false) =
        PipelineButton(action, label, enabled, secondary)
}
