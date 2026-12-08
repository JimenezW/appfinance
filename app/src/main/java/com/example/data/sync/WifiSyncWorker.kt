package com.example.data.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.local.AppDatabase
import java.util.concurrent.TimeUnit

/**
 * Background CoroutineWorker that pushes pending offline records (and optionally pulls
 * differential changes on periodic runs) whenever the device connects to an unmetered Wi-Fi network.
 */
class WifiSyncWorker(
  appContext: Context,
  workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

  override suspend fun doWork(): Result {
    val dao = AppDatabase.getInstance(applicationContext).financeDao()
    val settings = dao.getSyncSettingsOnce() ?: return Result.success()

    if (!settings.autoSyncOnWifi || settings.isDeviceRevoked || settings.apiEndpointUrl.isBlank()) {
      return Result.success()
    }

    val pullAfterPush = inputData.getBoolean(WifiSyncScheduler.KEY_PULL_AFTER_PUSH, false)
    val syncManager = SyncManager.shared(applicationContext)
    val status =
      syncManager.syncPendingIfReady(
        isWifiConnected = true,
        forceAttemptWhenNotWifi = false,
        pullAfterPush = pullAfterPush,
        respectBackoff = true,
        respectPullCooldown = true,
      )

    return when (status.phase) {
      SyncPhase.SYNCED -> {
        if (status.lastSentCount > 0 || status.lastPulledCount > 0) {
          com.example.data.notifications.AppNotificationHelper.notifyWifiSyncCompleted(
            context = applicationContext,
            sentCount = status.lastSentCount,
            pulledCount = status.lastPulledCount,
          )
        }
        if (status.lastPulledCount > 0) {
          com.example.data.notifications.FinanceAlertEvaluator.evaluateAndNotifyAll(
            context = applicationContext,
            dao = dao,
          )
        }
        Result.success()
      }
      SyncPhase.IDLE,
      SyncPhase.WAITING_API_CONFIG,
      SyncPhase.REVOKED -> Result.success()
      SyncPhase.WAITING_WIFI,
      SyncPhase.SYNCING -> Result.retry()
      SyncPhase.ERROR -> if (status.isRetryableFailure) Result.retry() else Result.success()
    }
  }
}

object WifiSyncScheduler {
  private const val UNIQUE_ONETIME_WORK = "mis_finanzas_wifi_sync_once"
  private const val UNIQUE_PERIODIC_WORK = "mis_finanzas_wifi_sync_periodic"
  const val KEY_PULL_AFTER_PUSH = "pull_after_push"

  private fun wifiConstraints(): Constraints =
    Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()

  fun scheduleImmediateOnWifi(context: Context) {
    runCatching {
      val request =
        OneTimeWorkRequestBuilder<WifiSyncWorker>()
          .setConstraints(wifiConstraints())
          .setInputData(Data.Builder().putBoolean(KEY_PULL_AFTER_PUSH, false).build())
          .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
          .build()
      WorkManager.getInstance(context.applicationContext)
        .enqueueUniqueWork(UNIQUE_ONETIME_WORK, ExistingWorkPolicy.KEEP, request)
    }
  }

  fun schedulePeriodicOnWifi(context: Context) {
    runCatching {
      val request =
        PeriodicWorkRequestBuilder<WifiSyncWorker>(12, TimeUnit.HOURS)
          .setConstraints(wifiConstraints())
          .setInputData(Data.Builder().putBoolean(KEY_PULL_AFTER_PUSH, true).build())
          .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES)
          .build()
      WorkManager.getInstance(context.applicationContext)
        .enqueueUniquePeriodicWork(UNIQUE_PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
  }

  fun cancelAll(context: Context) {
    runCatching {
      val wm = WorkManager.getInstance(context.applicationContext)
      wm.cancelUniqueWork(UNIQUE_ONETIME_WORK)
      wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
    }
  }
}
