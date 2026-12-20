package com.kmnexus.codexmeter.refresh

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.kmnexus.codexmeter.domain.refresh.RefreshTrigger

/**
 * One-off refresh of every signed-in account, started from the widget's refresh button.
 * Runs through WorkManager so it isn't cut off by the short time limit a widget click gets.
 * Widgets are redrawn by the normal publish path once each account's refresh lands.
 */
class OnDemandQuotaRefreshWorker(
    appContext: Context,
    workerParameters: WorkerParameters,
) : CoroutineWorker(appContext, workerParameters) {
    override suspend fun doWork(): Result {
        val dependencies = applicationContext as? QuotaRefreshDependenciesProvider ?: return Result.failure()
        MultiAccountRefreshRunner(
            refreshCoordinator = dependencies.refreshCoordinator,
            exchangeRateRefresher = dependencies.exchangeRateRefresher,
        ).refresh(
            accounts = dependencies.activeQuotaRefreshAccounts(),
            trigger = RefreshTrigger.Widget,
        )
        return Result.success()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "codexmeter-on-demand-refresh"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<OnDemandQuotaRefreshWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}
