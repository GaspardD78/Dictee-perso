package top.supergeoff.dictee

/** Étape du parcours « Traiter avec… », dans l'ordre où elles s'enchaînent. [label] est l'affichage pendant l'étape. */
enum class FlowStep(val label: String) {
    RECOVER("Récupération du MP3…"),
    UPLOAD_MP3("Envoi du MP3 sur Drive…"),
    UPLOAD_PARTS("Découpe et envoi des parties…"),
    UPLOAD_VTT("Envoi de la transcription sur Drive…"),
    LAUNCH("Ouverture de Chrome…"),
}

/** Variante du message : tout faire, ne refaire que la synthèse à partir d'une transcription existante, ou traiter plusieurs fichiers. */
enum class MessageKind { COMPLETE, SUMMARY_ONLY, BATCH }

sealed class FlowPlan {
    /** Les [steps] restant à faire pour un enregistrement ; la dernière est toujours [FlowStep.LAUNCH]. */
    data class Run(val steps: List<FlowStep>, val kind: MessageKind) : FlowPlan()

    /** Rien ne part. [needsDriveSettings] : le message mène aux réglages de Drive. */
    data class Refused(val reason: String, val needsDriveSettings: Boolean = false) : FlowPlan()
}

/** Pourquoi un enregistrement n'est pas dans un lot. */
enum class BatchExclusion(val label: String) {
    BUSY("en cours"), WAITING("en attente"), DONE("déjà traité"), RECOVERY_ERROR("récupération en erreur"),
    OUT_OF_RANGE("boîtier hors de portée"), NO_MP3("sans MP3"), TOO_LONG("trop long, à traiter seul"),
}

sealed class BatchPlan : FlowPlan() {
    /**
     * [included] garde l'ordre de la sélection ; [recover] et [upload] en sont les sous-ensembles à récupérer sur le boîtier puis à envoyer
     * sur Drive (MP3 seul). [excluded] associe chaque enregistrement écarté à sa raison.
     */
    data class Run(
        val steps: List<FlowStep>, val included: List<String>, val recover: List<String>, val upload: List<String>,
        val excluded: Map<String, BatchExclusion>,
    ) : BatchPlan()
}

/** Décide, sans dépendance Android, ce qu'il reste à faire avant d'ouvrir un assistant. */
object AssistantFlow {
    private const val DRIVE_DISABLED = "Active l'envoi vers Drive pour utiliser un assistant."
    private const val OUT_OF_RANGE = "Le boîtier est hors de portée. Rapproche-le et réessaie."
    private const val GEMINI_NO_AUDIO =
        "Gemini ne lit pas l'audio sur Drive. Transcris d'abord avec Claude, puis refais la synthèse avec Gemini."
    private const val LONG_NOT_ON_PHONE = "Ce MP3 est trop long pour Claude et n'est plus sur le téléphone. Récupère-le d'abord."

    /**
     * [redoTranscription] relance tout depuis l'audio, même si la transcription et la synthèse existent : seul Claude lit l'audio.
     * [assistant] nul : pas de règle propre à l'assistant. [partsReady] : les parties du MP3 long viennent d'être déposées sur Drive
     * (l'étape [FlowStep.UPLOAD_PARTS] est faite).
     */
    fun plan(
        recording: Recording, local: LocalState, drive: DriveListing?, connected: Boolean, busy: Boolean,
        redoSummary: Boolean = false, documentHashes: Map<String, String> = emptyMap(),
        assistant: Assistant? = null, partsReady: Boolean = false, redoTranscription: Boolean = false,
    ): FlowPlan {
        if (!local.driveEnabled) return FlowPlan.Refused(DRIVE_DISABLED, needsDriveSettings = true)
        local.assistantRequests.firstOrNull { it.recordingName == recording.name }?.let {
            return FlowPlan.Refused("En attente de ${it.assistant.label}.")
        }
        if (busy) return FlowPlan.Refused("Traitement en cours.")
        if (redoTranscription) {
            if (assistant == Assistant.GEMINI) return FlowPlan.Refused(GEMINI_NO_AUDIO)
            return planMp3(recording, local, drive, connected, partsReady)
        }
        val hasVtt = FileKind.VTT in recording.phoneFiles
        val hasMd = FileKind.MD in recording.phoneFiles
        if (redoSummary && !hasVtt) return FlowPlan.Refused("La transcription n'existe pas encore.")
        if (!redoSummary && hasVtt && hasMd) return FlowPlan.Refused("Déjà traité.")
        if (hasVtt) {
            val steps = if (vttIsCurrent(recording, local, drive, documentHashes)) listOf(FlowStep.LAUNCH)
            else listOf(FlowStep.UPLOAD_VTT, FlowStep.LAUNCH)
            return FlowPlan.Run(steps, MessageKind.SUMMARY_ONLY)
        }
        if (assistant == Assistant.GEMINI) return FlowPlan.Refused(GEMINI_NO_AUDIO)
        return planMp3(recording, local, drive, connected, partsReady)
    }

    private fun planMp3(recording: Recording, local: LocalState, drive: DriveListing?, connected: Boolean, partsReady: Boolean): FlowPlan {
        val onDrive = drive?.let { mp3Entries(recording.name, it) }.orEmpty()
        if (onDrive.size > 1) return FlowPlan.Refused("Plusieurs MP3 portent ce nom dans le dossier Drive.")
        val run = { steps: List<FlowStep> -> FlowPlan.Run(steps, MessageKind.COMPLETE) }
        if (Mp3Splitter.needsSplit(recording.size)) return planLongMp3(recording, local, onDrive.isNotEmpty(), connected, partsReady)
        if (onDrive.isNotEmpty()) return run(listOf(FlowStep.LAUNCH))
        val recoveryFailed = Step.RECOVER in local.errors[recording.name].orEmpty()
        val hasMp3 = FileKind.MP3 in recording.phoneFiles
        return when {
            hasMp3 && !recoveryFailed -> run(listOf(FlowStep.UPLOAD_MP3, FlowStep.LAUNCH))
            recording.onBox ->
                if (connected) run(listOf(FlowStep.RECOVER, FlowStep.UPLOAD_MP3, FlowStep.LAUNCH)) else FlowPlan.Refused(OUT_OF_RANGE)
            hasMp3 -> FlowPlan.Refused("La récupération a échoué et le MP3 n'est plus sur le boîtier.")
            else -> FlowPlan.Refused("Le MP3 n'est ni sur le téléphone, ni sur le boîtier, ni sur Drive.")
        }
    }

    /**
     * MP3 trop gros pour Claude : le fichier complet reste sur Drive comme avant, et ses parties sont coupées depuis la copie du téléphone,
     * qui doit donc être complète.
     */
    private fun planLongMp3(recording: Recording, local: LocalState, onDrive: Boolean, connected: Boolean, partsReady: Boolean): FlowPlan {
        val hasCompleteCopy = FileKind.MP3 in recording.phoneFiles && Step.RECOVER !in local.errors[recording.name].orEmpty()
        val recover = !hasCompleteCopy
        if (recover && !recording.onBox) return FlowPlan.Refused(LONG_NOT_ON_PHONE)
        if (recover && !connected) return FlowPlan.Refused(OUT_OF_RANGE)
        val steps = buildList {
            if (recover) add(FlowStep.RECOVER)
            if (!onDrive) add(FlowStep.UPLOAD_MP3)
            if (!partsReady) add(FlowStep.UPLOAD_PARTS)
            add(FlowStep.LAUNCH)
        }
        return FlowPlan.Run(steps, MessageKind.COMPLETE)
    }

    /** Plan d'un message unique pour plusieurs enregistrements. Un enregistrement trop long pour un seul MP3 se traite seul. */
    fun planBatch(
        recordings: List<Recording>, local: LocalState, drive: DriveListing?, connected: Boolean, busyNames: Set<String>,
        assistant: Assistant? = null,
    ): FlowPlan {
        if (!local.driveEnabled) return FlowPlan.Refused(DRIVE_DISABLED, needsDriveSettings = true)
        if (assistant == Assistant.GEMINI) return FlowPlan.Refused(GEMINI_NO_AUDIO)
        val included = mutableListOf<String>()
        val recover = mutableListOf<String>()
        val upload = mutableListOf<String>()
        val excluded = linkedMapOf<String, BatchExclusion>()
        for (recording in recordings) {
            val name = recording.name
            val onDrive = drive?.let { mp3Entries(name, it) }.orEmpty().isNotEmpty()
            val hasMp3 = FileKind.MP3 in recording.phoneFiles
            val reason = when {
                name in busyNames -> BatchExclusion.BUSY
                local.assistantRequests.any { it.recordingName == name } -> BatchExclusion.WAITING
                FileKind.VTT in recording.phoneFiles && FileKind.MD in recording.phoneFiles -> BatchExclusion.DONE
                Mp3Splitter.needsSplit(recording.size) -> BatchExclusion.TOO_LONG
                Step.RECOVER in local.errors[name].orEmpty() -> BatchExclusion.RECOVERY_ERROR
                onDrive || hasMp3 -> null
                recording.onBox -> if (connected) null else BatchExclusion.OUT_OF_RANGE
                else -> BatchExclusion.NO_MP3
            }
            if (reason != null) { excluded[name] = reason; continue }
            included += name
            if (!onDrive) {
                if (!hasMp3) recover += name
                upload += name
            }
        }
        if (included.isEmpty()) {
            return FlowPlan.Refused(exclusionSummary(excluded)?.let { "Rien à traiter : $it" } ?: "Aucun enregistrement à traiter.")
        }
        val steps = buildList {
            if (recover.isNotEmpty()) add(FlowStep.RECOVER)
            if (upload.isNotEmpty()) add(FlowStep.UPLOAD_MP3)
            add(FlowStep.LAUNCH)
        }
        return BatchPlan.Run(steps, included, recover, upload, excluded)
    }

    /** « 2 enregistrements ignorés (1 en attente, 1 déjà traité). », ou null sans exclusion. */
    fun exclusionSummary(excluded: Map<String, BatchExclusion>): String? {
        if (excluded.isEmpty()) return null
        val count = excluded.size
        val reasons = excluded.values.groupingBy { it }.eachCount().entries.joinToString(", ") { if (count == 1) it.key.label else "${it.value} ${it.key.label}" }
        return "$count enregistrement${if (count > 1) "s" else ""} ignoré${if (count > 1) "s" else ""} ($reasons)."
    }

    /** Le MP3 de l'enregistrement dans le dossier Drive, sous un nom préfixé ou sous le nom de la version 0.1.5 ; null s'il est absent ou ambigu. */
    fun driveMp3(name: String, drive: DriveListing?): DriveFile? = drive?.let { mp3Entries(name, it).singleOrNull() }

    fun driveVtt(name: String, drive: DriveListing?): DriveFile? =
        drive?.entries?.filter { entry -> RecordName.parse(entry.name)?.let { it.name == name && it.kind == FileKind.VTT } == true }?.singleOrNull()

    private fun mp3Entries(name: String, drive: DriveListing): List<DriveFile> {
        val names = setOf("$name.mp3") + RecordType.entries.map { RecordName.fileName(it, name, FileKind.MP3) }
        return drive.entries.filter { it.name in names }
    }

    /** Le VTT du téléphone est sur Drive avec un reçu qui correspond à son contenu actuel. */
    private fun vttIsCurrent(recording: Recording, local: LocalState, drive: DriveListing?, hashes: Map<String, String>): Boolean {
        val file = recording.phoneFiles[FileKind.VTT] ?: return false
        val destination = local.driveAccount?.let { account -> local.chosenFolderId?.let { DriveDestination(account, it) } } ?: return false
        val listing = drive ?: return false
        return DriveSync.action(file.fileName, FileKind.VTT, hashes[file.fileName], destination, listing.entries, local.driveReceipts) ==
            DriveWriteAction.SKIP
    }
}
