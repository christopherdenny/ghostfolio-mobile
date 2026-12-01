package org.applebush.portfolio.work

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.applebush.portfolio.data.Market
import org.applebush.portfolio.data.Repository
import org.applebush.portfolio.data.Store
import org.applebush.portfolio.widget.PortfolioWidget
import java.util.concurrent.TimeUnit

/**
 * Keeps the cached snapshot (and so the home-screen widget) fresh.
 * Runs every 15 minutes (Android's minimum) but only calls Ghostfolio when the cache is
 * older than the market-hours budget, so nights and weekends cost almost nothing.
 */
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val store = Store(applicationContext)
        val repo = Repository.get(applicationContext) ?: return Result.success()
        val force = inputData.getBoolean(KEY_FORCE, false)
        val age = System.currentTimeMillis() - (store.snapshot()?.fetchedAt ?: 0L)
        if (!force && age < Market.widgetMaxAgeMillis()) return Result.success()

        try {
            store.saveSnapshot(repo.snapshot())
            store.lastError = null
        } catch (e: Exception) {
            store.lastError = e.message ?: e.javaClass.simpleName
        }
        PortfolioWidget().updateAll(applicationContext)
        // Always "success": a failed poll is shown on the widget; retrying with backoff would just
        // hammer a server that is down.
        return Result.success()
    }

    companion object {
        private const val KEY_FORCE = "force"
        private const val PERIODIC = "portfolio-refresh"
        private const val NOW = "portfolio-refresh-now"

        private val NETWORK = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES)
                .setConstraints(NETWORK)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<RefreshWorker>()
                .setInputData(workDataOf(KEY_FORCE to true))
                .setConstraints(NETWORK)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, req)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }
    }
}
