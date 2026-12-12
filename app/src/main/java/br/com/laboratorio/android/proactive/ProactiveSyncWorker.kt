package br.com.laboratorio.android.proactive

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class ProactiveSyncWorker(
    context: Context,
    params: WorkerParameters,
) : Worker(context, params) {

    override fun doWork(): Result {
        val store = ProactiveConfigStore(applicationContext)
        val config = store.load()
        if (!config.enabled || !config.isPaired) {
            return Result.success()
        }

        val repo = ProactiveRepository()
        val fetched = repo.fetchPendingEvents(config.baseUrl, config.deviceToken)
        val events = fetched.getOrElse { return Result.retry() }

        events.filter { it.urgency == ProactiveUrgency.URGENT }.forEach { event ->
            if (!store.hasNotified(event.id)) {
                ProactiveNotifier.notifyUrgentEvent(applicationContext, event)
                store.markNotified(event.id)
            }
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "mcf_proactive_radar_sync"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<ProactiveSyncWorker>(
                15,
                TimeUnit.MINUTES,
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }
    }
}
