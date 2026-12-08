package top.supergeoff.dictee

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.app.Notification as AndroidNotification

/** « Transcription et synthèse prêtes » : une notification par enregistrement, qui ouvre sa fiche. */
object AssistantNotifier {
    const val EXTRA_RECORDING = "top.supergeoff.dictee.recording"
    const val TITLE = "Transcription et synthèse prêtes"
    private const val CHANNEL = "results"

    fun ready(context: Context, recordingName: String, subject: String?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Résultats des traitements", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_RECORDING, recordingName)
        notifications.notify(recordingName, 1, AndroidNotification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_info)
            .setContentTitle(TITLE)
            .setContentText(subject ?: recordingName)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, recordingName.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build())
    }
}
