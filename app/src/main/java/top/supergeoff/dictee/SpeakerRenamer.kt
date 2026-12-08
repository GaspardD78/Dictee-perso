package top.supergeoff.dictee

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock as withJavaLock

/** Résultat d'un renommage groupé de locuteurs dans le VTT du téléphone. */
sealed interface SpeakerRenameResult {
    /** VTT mis à jour et noms entrés dans le carnet. */
    data object Done : SpeakerRenameResult
    data class Refused(val reason: String) : SpeakerRenameResult
}

/**
 * Applique des noms de locuteurs au VTT du téléphone. Les renommages passent l'un après l'autre.
 * Le MD n'est pas touché : c'est à l'utilisateur de refaire la synthèse avec les nouveaux noms.
 */
class SpeakerRenamer(
    private val repository: LocalStateRepository,
    private val phoneStore: (String) -> PhoneStore,
    private val onFilesPromoted: suspend (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: Log? = null,
    private val promotionGuard: ReentrantLock = ReentrantLock(),
) {
    private val mutex = Mutex()

    /**
     * Applique [renames] (locuteur vers nom) au VTT en une seule écriture. Un nom égal à l'origine du locuteur la rétablit ;
     * tout autre nom doit être valide. Refusé si un nom est invalide, si aucun nom ne change, ou si un locuteur n'est plus
     * dans le VTT. Un locuteur absent de [renames] reste inchangé ; plusieurs locuteurs vers le même nom fusionnent. Le contenu
     * est calculé et revalidé avant l'écriture, puis promu seulement si le VTT garde l'empreinte lue. Les noms utilisés entrent
     * dans le carnet, mais pas les origines rétablies.
     */
    suspend fun rename(vttName: String, folderUri: String, renames: Map<SpeakerLabel, String>): SpeakerRenameResult = mutex.withLock {
        val names = LinkedHashMap<SpeakerLabel, String>()
        for ((label, to) in renames) {
            names[label] = if (label.original != null && to == label.original) to
                else SpeakerNames.validate(to) ?: return@withLock SpeakerRenameResult.Refused("Nom invalide.")
        }
        val effective = names.filter { (label, name) -> label.current != name }
        if (effective.isEmpty()) return@withLock SpeakerRenameResult.Refused("Aucun nom modifié.")
        repository.awaitInitialized()
        withContext(Dispatchers.IO) { renameInVtt(folderUri, vttName, effective) }
    }

    private suspend fun renameInVtt(folderUri: String, vttName: String, renames: Map<SpeakerLabel, String>): SpeakerRenameResult {
        var vttWritten = false
        try {
            val phone = phoneStore(folderUri)
            val oldVtt = phone.open(vttName).use { it.readBytes() }
            val labels = SpeakerNames.labels(oldVtt)
            if (renames.keys.any { it !in labels }) return SpeakerRenameResult.Refused("Locuteur introuvable.")
            val newVtt = SpeakerNames.renameInVtt(oldVtt, renames)
            replaceGuarded(phone, vttName, newVtt, Hashing.sha256(oldVtt), "Le VTT a changé.")
            vttWritten = true
            val usedNames = renames.filter { (label, name) -> name != label.original }.values.distinct()
            if (usedNames.isNotEmpty()) repository.updateDurably { current ->
                current.copy(speakerNames = usedNames.fold(current.speakerNames) { book, name -> SpeakerNames.use(book, name, clock()) })
            }
            log?.add(Source.APP, "Locuteurs renommés")
            return SpeakerRenameResult.Done
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (vttWritten) {
                log?.error(Source.APP, "Locuteurs renommés dans le VTT, état local non enregistré")
                return SpeakerRenameResult.Refused("VTT renommé, mais l'état local n'a pas pu être enregistré.")
            }
            val reason = when (e) {
                is PhoneStoreException, is VttFormatException -> e.message
                is java.io.IOException -> "Dossier ou fichier inaccessible."
                else -> throw e
            } ?: "Renommage impossible."
            return SpeakerRenameResult.Refused(reason)
        } finally {
            if (vttWritten) {
                try { onFilesPromoted(folderUri) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* La lecture de la liste ne doit pas modifier le résultat de la promotion. */ }
            }
        }
    }

    /** Écrit [bytes] à la place de [fileName] si son contenu a toujours l'empreinte [expectedSha256] au moment de la promotion. */
    private fun replaceGuarded(phone: PhoneStore, fileName: String, bytes: ByteArray, expectedSha256: String, changedMessage: String) {
        val temp = java.io.File.createTempFile("speaker-", ".tmp")
        try {
            temp.writeBytes(bytes)
            phone.writeGuarded(fileName, temp, true) { promote -> promotionGuard.withJavaLock {
                if (Hashing.sha256(phone, fileName) != expectedSha256) throw PhoneStoreException(changedMessage)
                promote()
            } }
        } finally {
            temp.delete()
        }
    }
}
