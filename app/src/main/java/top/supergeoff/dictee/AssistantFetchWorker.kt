package top.supergeoff.dictee

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Seul travail planifié de l'app : relit le dossier Drive tant qu'une attente d'assistant est ouverte (au plus 2 h après la dernière)
 * et copie les fichiers prêts. Il s'arrête de lui-même quand plus rien n'attend.
 */
class AssistantFetchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val model = (applicationContext as DicteeApp).model
        if (!model.fetchWhileWaiting()) {
            stop(applicationContext)
            return Result.success()
        }
        return Result.success()
    }

    companion object {
        private const val UNIQUE = "assistant-fetch"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<AssistantFetchWorker>(FetchSchedule.INTERVAL_MINUTES, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(UNIQUE, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE)
        }
    }
}
