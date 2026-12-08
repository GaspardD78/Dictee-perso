package top.supergeoff.dictee.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import top.supergeoff.dictee.Assistant
import top.supergeoff.dictee.AssistantMessage
import top.supergeoff.dictee.AssistantTemplates
import top.supergeoff.dictee.MessageKind

/** Réglages > Assistants : un modèle de message par assistant, modifiable, avec retour au modèle par défaut. */
@Composable
internal fun AssistantsSection(
    templates: AssistantTemplates,
    onSave: (Assistant, MessageKind, String) -> String?,
    onReset: (Assistant, MessageKind) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Section("Assistants") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "« Traiter avec Claude » et « Traiter avec Gemini » copient un message, puis ouvrent Chrome. Tu lances le traitement toi-même ; " +
                        "l'assistant lit le MP3 sur Drive et dépose le VTT et le MD dans le même dossier.",
                    style = Dictee.type.caption, color = Dictee.colors.textSecondary,
                )
                Notice(
                    "Le message contient le nom du fichier, le nom du dossier Drive et le lien du MP3. " +
                        "L'audio est traité par Anthropic (Claude) ou par Google (Gemini) selon le bouton.",
                )
                Text(
                    "Variables : ${AssistantMessage.VARIABLES.joinToString(", ") { "{{$it}}" }}. {{synthese}} est le prompt de synthèse des réglages, " +
                        "ses propres variables comprises.",
                    style = Dictee.type.caption, color = Dictee.colors.textSecondary,
                )
            }
        }
        Assistant.entries.forEach { assistant -> MessageKind.entries.forEach { kind -> AssistantTemplateEditor(assistant, kind, templates, onSave, onReset) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssistantTemplateEditor(
    assistant: Assistant,
    kind: MessageKind,
    templates: AssistantTemplates,
    onSave: (Assistant, MessageKind, String) -> String?,
    onReset: (Assistant, MessageKind) -> Unit,
) {
    val stored = templates.templateFor(assistant, kind)
    var editor by remember(assistant, kind, stored) { mutableStateOf(TextFieldValue(stored)) }
    var message by remember(assistant, kind) { mutableStateOf<String?>(null) }
    Section("Modèle ${kindTitle(kind)} pour ${assistant.label}") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistantMessage.variablesFor(kind).map { "{{$it}}" }.forEach { variable ->
                    SecondaryButton(variable, mono = true) {
                        val start = editor.selection.min
                        val end = editor.selection.max
                        editor = TextFieldValue(editor.text.replaceRange(start, end, variable), TextRange(start + variable.length))
                        message = null
                    }
                }
            }
            DicteeTextField(
                value = editor,
                onValueChange = { editor = it; message = null },
                minHeight = 280.dp,
                modifier = Modifier.fillMaxWidth().testTag("assistant-template-${assistant.name}-${kind.name}")
                    .semantics { contentDescription = "Modèle pour ${assistant.label}" },
            )
            message?.let { Text(it, style = Dictee.type.bodySm, color = Dictee.colors.text) }
            PrimaryButton("Enregistrer le modèle ${assistant.label}", modifier = Modifier.fillMaxWidth()) {
                message = onSave(assistant, kind, editor.text) ?: AssistantMessage.savedMessage(editor.text, kind)
            }
            SecondaryButton("Rétablir le modèle par défaut", enabled = templates.isCustom(assistant, kind) || editor.text != stored,
                modifier = Modifier.fillMaxWidth()) {
                onReset(assistant, kind)
                editor = TextFieldValue(AssistantMessage.defaultFor(assistant, kind))
                message = "Modèle par défaut rétabli."
            }
        }
    }
}

private fun kindTitle(kind: MessageKind) = when (kind) {
    MessageKind.COMPLETE -> "complet"
    MessageKind.SUMMARY_ONLY -> "synthèse seule"
    MessageKind.BATCH -> "plusieurs fichiers"
}
