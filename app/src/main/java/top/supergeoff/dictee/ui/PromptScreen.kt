package top.supergeoff.dictee.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import top.supergeoff.dictee.SynthesisPrompt
import top.supergeoff.dictee.SynthesisProfiles
import top.supergeoff.dictee.TreatmentForm

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PromptScreen(form: TreatmentForm, onBack: () -> Unit) {
    val draft by form.state.collectAsState()
    val enabled = draft.initialized && !draft.saving
    var editor by remember(form) { mutableStateOf(TextFieldValue(draft.prompt)) }
    LaunchedEffect(draft.prompt) {
        if (editor.text != draft.prompt) editor = TextFieldValue(draft.prompt, TextRange(draft.prompt.length))
    }
    Column(Modifier.fillMaxSize().background(Dictee.colors.background)) {
        TopBar("Prompt et format", onBack)
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Profil de synthèse", style = Dictee.type.label, color = Dictee.colors.text)
            Text("Avec au moins un profil, l'app te demande lequel utiliser à chaque lancement. Le prompt « Standard » sert quand tu n'en as aucun.", style = Dictee.type.caption, color = Dictee.colors.textSecondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf<String?>(null) + draft.profiles.map { it.name }).forEach { name ->
                    val selected = draft.editing == name
                    val label = (name ?: SynthesisProfiles.STANDARD) + if (selected) " ✓" else ""
                    if (selected) PrimaryButton(label, enabled = enabled) { form.selectProfile(name) }
                    else SecondaryButton(label, enabled = enabled) { form.selectProfile(name) }
                }
            }
            val missing = SynthesisProfiles.STARTERS.filter { starter -> draft.profiles.none { it.name == starter.name } }
            if (missing.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                missing.forEach { SecondaryButton("Ajouter « ${it.name} »", enabled = enabled) { form.addStarter(it.name) } }
            }
            DicteeTextField(
                value = TextFieldValue(draft.newName, TextRange(draft.newName.length)),
                onValueChange = { form.setNewName(it.text) },
                enabled = enabled,
                minHeight = 48.dp,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Nom du nouveau profil" },
            )
            SecondaryButton("Créer un profil avec ce nom", enabled = enabled && draft.newName.isNotBlank()) { form.createProfile() }
            draft.editing?.let { editing ->
                SecondaryButton("Supprimer le profil « $editing »", enabled = enabled) { form.deleteProfile(editing) }
            }
            Text("Ces instructions sont insérées dans le message envoyé à l'assistant, à la place de {{synthese}}. Elles décrivent comment écrire la synthèse.", style = Dictee.type.caption, color = Dictee.colors.textSecondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("{{type}}", "{{date}}", "{{duree}}", "{{intervenants}}").forEach { variable ->
                    SecondaryButton(variable, enabled = enabled, mono = true) {
                        val start = editor.selection.min
                        val end = editor.selection.max
                        val text = editor.text.replaceRange(start, end, variable)
                        editor = TextFieldValue(text, TextRange(start + variable.length))
                        form.setPrompt(text)
                    }
                }
            }
            Text("Les valeurs viennent de l’enregistrement. Tant que la transcription n'existe pas, les intervenants valent « Non disponible ».", style = Dictee.type.caption, color = Dictee.colors.textSecondary)
            Text(draft.editing?.let { "Instructions du profil « $it »" } ?: "Instructions et format Markdown", style = Dictee.type.label, color = Dictee.colors.text)
            DicteeTextField(
                value = editor,
                onValueChange = { editor = it; form.setPrompt(it.text) },
                enabled = enabled,
                minHeight = 340.dp,
                modifier = Modifier.fillMaxWidth().testTag("prompt-text").semantics { contentDescription = "Instructions et format Markdown" },
            )
            SecondaryButton("Rétablir le prompt par défaut", enabled = enabled) {
                editor = TextFieldValue(SynthesisPrompt.DEFAULT, TextRange(SynthesisPrompt.DEFAULT.length))
                form.setPrompt(SynthesisPrompt.DEFAULT)
            }
            Text("Le nouveau prompt sera utilisé pour les prochains traitements.", style = Dictee.type.caption, color = Dictee.colors.textSecondary)
        }
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            draft.message?.let { Text(it, style = Dictee.type.bodySm, color = Dictee.colors.text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            PrimaryButton(
                if (draft.saving) "Enregistrement…" else if (draft.editing != null) "Enregistrer le profil" else "Enregistrer le prompt",
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) { form.submitPrompt() }
        }
    }
}
