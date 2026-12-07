package top.supergeoff.dictee

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import android.os.PersistableBundle

/** Presse-papiers et ouverture de Chrome pour un assistant. Le message n'est jamais journalisé. */
object AssistantIntents {
    private const val CHROME = "com.android.chrome"

    /** Copie le message, marqué sensible quand Android le permet (API 33), pour que le clavier ne l'affiche pas en aperçu. */
    fun copy(context: Context, message: String) {
        val clip = ClipData.newPlainText("Message pour l'assistant", message)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }

    /** Ouvre [url] dans Chrome, sinon dans le navigateur par défaut. Faux si aucun navigateur ne répond. */
    fun open(context: Context, url: String): Boolean {
        val view = Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(Intent(view).setPackage(CHROME))
            true
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(view)
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
    }
}
