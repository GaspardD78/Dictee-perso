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
    /** Profils de synthèse enregistrés. */
    val profiles: List<SynthesisProfile> = emptyList(),
    /** Profil dont le prompt est en édition ; null pour le prompt standard. */
    val editing: String? = null,
    val newName: String = "",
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
    private val saveProfiles: suspend (List<SynthesisProfile>) -> Unit = {},
) {
    private val lock = Any()
    private val mutableState = MutableStateFlow(TreatmentDraft())
    val state = mutableState.asStateFlow()

    fun initialize(local: LocalState) = synchronized(lock) {
        if (!mutableState.value.initialized) {
            standardPrompt = local.effectiveSynthesisPrompt
            mutableState.value = TreatmentDraft(
                prompt = local.effectiveSynthesisPrompt, glossary = local.glossary, profiles = local.synthesisProfiles, initialized = true,
            )
        }
    }

    private fun edit(change: (TreatmentDraft) -> TreatmentDraft) = synchronized(lock) {
        val current = mutableState.value
        if (current.initialized && !current.saving) mutableState.value = change(current).copy(message = null)
    }

    fun setPrompt(value: String) = edit { it.copy(prompt = value) }
    fun setNewName(value: String) = edit { it.copy(newName = value) }

    /** Édite le prompt de [name], ou le prompt standard (enregistré) quand [name] est nul. Les modifications non enregistrées sont abandonnées. */
    fun selectProfile(name: String?) = edit { draft ->
        val prompt = name?.let { n -> draft.profiles.firstOrNull { it.name == n }?.prompt } ?: standardPrompt
        draft.copy(editing = name.takeIf { draft.profiles.any { it.name == name } }, prompt = prompt)
    }

    /** Dernier prompt standard enregistré, pour y revenir sans le perdre. */
    private var standardPrompt: String = DEFAULT_SYNTHESIS_PROMPT

    /** Ajoute le profil proposé au départ nommé [name], une seule fois, et le met en édition. */
    fun addStarter(name: String): Boolean = synchronized(lock) {
        val draft = mutableState.value
        val starter = SynthesisProfiles.STARTERS.firstOrNull { it.name == name } ?: return@synchronized false
        if (!draft.initialized || draft.saving) return@synchronized false
        val error = SynthesisProfiles.validateName(name, draft.profiles)
        if (error != null) { mutableState.value = draft.copy(message = error); return@synchronized false }
        addProfile(draft, starter)
        true
    }

    /** Crée le profil nommé [TreatmentDraft.newName] à partir du prompt standard en vigueur, et le met en édition. */
    fun createProfile(): Boolean = synchronized(lock) {
        val draft = mutableState.value
        if (!draft.initialized || draft.saving) return@synchronized false
        val error = SynthesisProfiles.validateName(draft.newName, draft.profiles)
        if (error != null) { mutableState.value = draft.copy(message = error); return@synchronized false }
        addProfile(draft, SynthesisProfile(draft.newName.trim(), standardPrompt))
        true
    }

    private fun addProfile(draft: TreatmentDraft, profile: SynthesisProfile) {
        val profiles = SynthesisProfiles.upsert(draft.profiles, profile)
        run(draft, "Profil « ${profile.name} » ajouté.", "Impossible d’enregistrer le profil. Réessaie.", onSuccess = {
            it.copy(profiles = profiles, editing = profile.name, prompt = profile.prompt, newName = "")
        }) { saveProfiles(profiles) }
    }

    fun deleteProfile(name: String): Boolean = synchronized(lock) {
        val draft = mutableState.value
        if (!draft.initialized || draft.saving || draft.profiles.none { it.name == name }) return@synchronized false
        val profiles = SynthesisProfiles.remove(draft.profiles, name)
        run(draft, "Profil « $name » supprimé.", "Impossible de supprimer le profil. Réessaie.", onSuccess = {
            if (it.editing == name) it.copy(profiles = profiles, editing = null, prompt = standardPrompt) else it.copy(profiles = profiles)
        }) { saveProfiles(profiles) }
        true
    }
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
        val editing = draft.editing
        if (editing != null) {
            val profiles = SynthesisProfiles.upsert(draft.profiles, SynthesisProfile(editing, draft.prompt))
            run(draft, "Profil « $editing » enregistré.", "Impossible d’enregistrer le profil. Réessaie.", onSuccess = { it.copy(profiles = profiles) }) {
                saveProfiles(profiles)
            }
            return@synchronized true
        }
        val stored = draft.prompt.takeUnless { it == DEFAULT_SYNTHESIS_PROMPT }
        run(draft, "Prompt enregistré pour les prochaines synthèses.", "Impossible d’enregistrer le prompt. Réessaie.", onSuccess = {
            standardPrompt = draft.prompt
            it
        }) { savePrompt(stored) }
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
