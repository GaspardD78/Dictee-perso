package top.supergeoff.dictee.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.supergeoff.dictee.ProfileChoice

/** Choix du profil de synthèse avant le lancement ; le dernier profil utilisé est en bouton principal. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileChoiceSheet(choice: ProfileChoice, onChoose: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = Tokens.CARD_RADIUS_DP.dp, topEnd = Tokens.CARD_RADIUS_DP.dp),
        scrimColor = Dictee.colors.overlay,
        dragHandle = { BottomSheetDefaults.DragHandle(width = 36.dp, height = 4.dp) },
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Quelle synthèse ?", style = Dictee.type.titleItem, color = Dictee.colors.text)
            Text("Le profil choisi décide de la forme de la synthèse. Tu les modifies dans Réglages, « Prompt et format ».", style = Dictee.type.caption, color = Dictee.colors.textSecondary)
            choice.options.forEach { option ->
                if (option == choice.selected) PrimaryButton(option, true, Modifier.fillMaxWidth()) { onChoose(option) }
                else SecondaryButton(option, true, Modifier.fillMaxWidth()) { onChoose(option) }
            }
            SecondaryButton("Annuler", true, Modifier.fillMaxWidth(), onClick = onDismiss)
        }
    }
}
