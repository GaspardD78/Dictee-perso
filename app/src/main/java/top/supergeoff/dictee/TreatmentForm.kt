package top.supergeoff.dictee

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Brouillon en mémoire du prompt de synthèse et du glossaire, avant leur enregistrement dans l'état local. */
data class TreatmentDraft(
    val prompt: String = DEFAULT_SYNTHESIS_PROMPT,
    val glossary: String = "",
    val glossaryInput: String = "",
    val initialized: Boolean = false,
    val saving: Boolean = false,
    val message: String? = null,
)

/** Une seule opération à la fois, acceptée dès l'appel et avant la planification de la coroutine. */
class TreatmentForm(
    private val scope: CoroutineScope,
    /** Reçoit null quand le prompt égale le défaut : il suit alors un futur prompt par défaut. */
    private val savePrompt: suspend (String?) -> Unit,
    private val saveGlossary: suspend (String) -> Unit,
) {
    private val lock = Any()
    private val mutableState = MutableStateFlow(TreatmentDraft())
    val state = mutableState.asStateFlow()

    fun initialize(local: LocalState) = synchronized(lock) {
        if (!mutableState.value.initialized) {
            mutableState.value = TreatmentDraft(prompt = local.effectiveSynthesisPrompt, glossary = local.glossary, initialized = true)
        }
    }

    private fun edit(change: (TreatmentDraft) -> TreatmentDraft) = synchronized(lock) {
        val current = mutableState.value
        if (current.initialized && !current.saving) mutableState.value = change(current).copy(message = null)
    }

    fun setPrompt(value: String) = edit { it.copy(prompt = value) }
    fun setGlossaryInput(value: String) = edit { it.copy(glossaryInput = value) }
    fun removeGlossaryEntry(index: Int) = edit { it.copy(glossary = ComplementaryGlossary.remove(it.glossary, index)) }

    fun addGlossaryEntry(): Boolean = synchronized(lock) {
        val draft = mutableState.value
        if (!draft.initialized || draft.saving) return@synchronized false
        val candidate = ComplementaryGlossary.append(draft.glossary, draft.glossaryInput)
        val error = ComplementaryGlossary.validationError(candidate)
        mutableState.value = if (error == null) draft.copy(glossary = candidate, glossaryInput = "", message = null) else draft.copy(message = error)
        error == null
    }

    fun submitPrompt(): Boolean = synchronized(lock) {
        val draft = mutableState.value
        if (!draft.initialized || draft.saving) return@synchronized false
        if (draft.prompt.isBlank()) {
            mutableState.value = draft.copy(message = "Le prompt ne peut pas être vide.")
            return@synchronized false
        }
        val stored = draft.prompt.takeUnless { it == DEFAULT_SYNTHESIS_PROMPT }
        run(draft, "Prompt enregistré pour les prochaines synthèses.", "Impossible d’enregistrer le prompt. Réessaie.") { savePrompt(stored) }
        true
    }

    /** Enregistre le glossaire, saisie en attente comprise. */
    fun submitGlossary(): Boolean = synchronized(lock) {
        val draft = mutableState.value
        if (!draft.initialized || draft.saving) return@synchronized false
        val glossary = ComplementaryGlossary.append(draft.glossary, draft.glossaryInput)
        val error = ComplementaryGlossary.validationError(glossary)
        if (error != null) {
            mutableState.value = draft.copy(message = error)
            return@synchronized false
        }
        run(draft, "Glossaire enregistré.", "Impossible d’enregistrer le glossaire. Réessaie.", onSuccess = {
            it.copy(glossary = glossary, glossaryInput = "")
        }) { saveGlossary(glossary) }
        true
    }

    private fun run(
        draft: TreatmentDraft, done: String, failed: String,
        onSuccess: (TreatmentDraft) -> TreatmentDraft = { it }, block: suspend () -> Unit,
    ) {
        mutableState.value = draft.copy(saving = true, message = null)
        scope.launch {
            try {
                block()
                synchronized(lock) { mutableState.value = onSuccess(mutableState.value).copy(saving = false, message = done) }
            } catch (e: CancellationException) {
                synchronized(lock) { mutableState.value = mutableState.value.copy(saving = false, message = "Enregistrement interrompu. Réessaie.") }
                throw e
            } catch (_: Exception) {
                synchronized(lock) { mutableState.value = mutableState.value.copy(saving = false, message = failed) }
            }
        }
    }
}
