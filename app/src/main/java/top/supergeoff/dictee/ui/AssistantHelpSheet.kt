package top.supergeoff.dictee.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Les trois temps du traitement, montrés avant le premier lancement et depuis l'icône « ? ». */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantHelpSheet(canContinue: Boolean, onContinue: (dontShowAgain: Boolean) -> Unit, onDismiss: () -> Unit) {
    var dontShowAgain by remember { mutableStateOf(true) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = Tokens.CARD_RADIUS_DP.dp, topEnd = Tokens.CARD_RADIUS_DP.dp),
        scrimColor = Dictee.colors.overlay,
        dragHandle = { BottomSheetDefaults.DragHandle(width = 36.dp, height = 4.dp) },
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Comment ça marche", style = Dictee.type.titleItem, color = Dictee.colors.text)
            listOf(
                "1. Dictée envoie l'audio sur ton Drive et copie le message.",
                "2. Chrome s'ouvre : colle le message et envoie-le à l'assistant.",
                "3. Reviens dans Dictée : la transcription et la synthèse arrivent toutes seules.",
            ).forEach { Text(it, style = Dictee.type.body, color = Dictee.colors.text) }
            if (canContinue) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(dontShowAgain, { dontShowAgain = it })
                    Text("Ne plus afficher", style = Dictee.type.body, color = Dictee.colors.text)
                }
                PrimaryButton("Continuer", true, Modifier.fillMaxWidth()) { onContinue(dontShowAgain) }
            } else SecondaryButton("Fermer", true, Modifier.fillMaxWidth(), onClick = onDismiss)
        }
    }
}
