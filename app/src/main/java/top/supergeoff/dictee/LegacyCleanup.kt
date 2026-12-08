package top.supergeoff.dictee

import kotlinx.coroutines.CancellationException

/**
 * Nettoyage au premier démarrage après la suppression du traitement par serveur : les clés enregistrées, le travail planifié et les
 * fichiers privés partent, une ligne du journal dit quels traitements ont été abandonnés, puis l'état est réécrit sans la migration.
 * Les VTT et MD déjà dans le dossier du téléphone ne sont jamais touchés. Un nettoyage qui échoue est journalisé et ne bloque pas les autres.
 */
internal class LegacyCleanup(
    private val repository: LocalStateRepository,
    private val log: Log,
    private val removeKeys: () -> Unit,
    private val cancelWork: () -> Unit,
    private val removePrivateFiles: () -> Unit,
) {
    suspend fun run() {
        val migration = repository.awaitInitialized().legacyMigration ?: return
        attempt("Nettoyage des clés", removeKeys)
        attempt("Annulation du travail planifié", cancelWork)
        attempt("Nettoyage des fichiers privés", removePrivateFiles)
        val abandoned = migration.abandonedRecordings
        log.add(Source.APP, "Ancien traitement par serveur supprimé. " +
            if (abandoned.isEmpty()) "Aucun traitement en cours." else "Traitements abandonnés : ${abandoned.joinToString(", ")}.")
        repository.updateDurably { it.copy(legacyMigration = null) }
    }

    private fun attempt(what: String, action: () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error(Source.APP, "$what impossible : ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
