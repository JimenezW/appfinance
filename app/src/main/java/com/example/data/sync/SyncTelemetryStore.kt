package com.example.data.sync

import android.content.Context
import com.example.domain.FiscalPeriodCalculator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SyncDailyTelemetry(
  val epochDay: Long = FiscalPeriodCalculator.todayEpochDay(),
  val batchCallsToday: Int = 0,
  val pullCallsToday: Int = 0,
  val pdfCallsToday: Int = 0,
  val pulledDocsToday: Int = 0,
  val lastFullHistoryPullMillis: Long = 0L,
) {
  val totalRequestsToday: Int
    get() = batchCallsToday + pullCallsToday + pdfCallsToday
}

interface SyncTelemetryRecorder {
  val telemetryState: StateFlow<SyncDailyTelemetry>

  fun snapshot(): SyncDailyTelemetry = telemetryState.value

  fun recordBatchCall()

  fun recordPullCall(pulledDocs: Int, isFullHistory: Boolean = false, nowMillis: Long = System.currentTimeMillis())

  fun recordPdfCall()
}

object NoOpSyncTelemetryRecorder : SyncTelemetryRecorder {
  private val _state = MutableStateFlow(SyncDailyTelemetry())
  override val telemetryState: StateFlow<SyncDailyTelemetry> = _state.asStateFlow()

  override fun recordBatchCall() = Unit

  override fun recordPullCall(pulledDocs: Int, isFullHistory: Boolean, nowMillis: Long) = Unit

  override fun recordPdfCall() = Unit
}

/**
 * Lightweight SharedPreferences-backed daily counter for backend API consumption
 * (batch pushes, differential pulls, PDF downloads, and pulled documents).
 * Resets daily counters automatically when the local calendar day changes.
 */
class SharedPrefsSyncTelemetryStore(
  context: Context,
  private val todayEpochDayProvider: () -> Long = { FiscalPeriodCalculator.todayEpochDay() },
) : SyncTelemetryRecorder {
  private val prefs =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val lock = Any()

  private val _telemetryState = MutableStateFlow(readNormalizedLocked())
  override val telemetryState: StateFlow<SyncDailyTelemetry> = _telemetryState.asStateFlow()

  private fun readNormalizedLocked(): SyncDailyTelemetry {
    val today = todayEpochDayProvider()
    val storedDay = prefs.getLong(KEY_EPOCH_DAY, -1L)
    val lastFullHistory = prefs.getLong(KEY_LAST_FULL_HISTORY_MILLIS, 0L)
    if (storedDay != today) {
      prefs
        .edit()
        .putLong(KEY_EPOCH_DAY, today)
        .putInt(KEY_BATCH_CALLS, 0)
        .putInt(KEY_PULL_CALLS, 0)
        .putInt(KEY_PDF_CALLS, 0)
        .putInt(KEY_PULLED_DOCS, 0)
        .apply()
      return SyncDailyTelemetry(
        epochDay = today,
        lastFullHistoryPullMillis = lastFullHistory,
      )
    }
    return SyncDailyTelemetry(
      epochDay = today,
      batchCallsToday = prefs.getInt(KEY_BATCH_CALLS, 0),
      pullCallsToday = prefs.getInt(KEY_PULL_CALLS, 0),
      pdfCallsToday = prefs.getInt(KEY_PDF_CALLS, 0),
      pulledDocsToday = prefs.getInt(KEY_PULLED_DOCS, 0),
      lastFullHistoryPullMillis = lastFullHistory,
    )
  }

  override fun snapshot(): SyncDailyTelemetry =
    synchronized(lock) {
      val current = readNormalizedLocked()
      _telemetryState.value = current
      current
    }

  override fun recordBatchCall() {
    synchronized(lock) {
      val cur = readNormalizedLocked()
      val updated = cur.copy(batchCallsToday = cur.batchCallsToday + 1)
      prefs.edit().putInt(KEY_BATCH_CALLS, updated.batchCallsToday).apply()
      _telemetryState.value = updated
    }
  }

  override fun recordPullCall(pulledDocs: Int, isFullHistory: Boolean, nowMillis: Long) {
    synchronized(lock) {
      val cur = readNormalizedLocked()
      val updated =
        cur.copy(
          pullCallsToday = cur.pullCallsToday + 1,
          pulledDocsToday = cur.pulledDocsToday + pulledDocs.coerceAtLeast(0),
          lastFullHistoryPullMillis =
            if (isFullHistory) nowMillis else cur.lastFullHistoryPullMillis,
        )
      prefs
        .edit()
        .putInt(KEY_PULL_CALLS, updated.pullCallsToday)
        .putInt(KEY_PULLED_DOCS, updated.pulledDocsToday)
        .apply {
          if (isFullHistory) {
            putLong(KEY_LAST_FULL_HISTORY_MILLIS, nowMillis)
          }
        }
        .apply()
      _telemetryState.value = updated
    }
  }

  override fun recordPdfCall() {
    synchronized(lock) {
      val cur = readNormalizedLocked()
      val updated = cur.copy(pdfCallsToday = cur.pdfCallsToday + 1)
      prefs.edit().putInt(KEY_PDF_CALLS, updated.pdfCallsToday).apply()
      _telemetryState.value = updated
    }
  }

  companion object {
    private const val PREFS_NAME = "mis_finanzas_sync_telemetry"
    private const val KEY_EPOCH_DAY = "epoch_day"
    private const val KEY_BATCH_CALLS = "batch_calls"
    private const val KEY_PULL_CALLS = "pull_calls"
    private const val KEY_PDF_CALLS = "pdf_calls"
    private const val KEY_PULLED_DOCS = "pulled_docs"
    private const val KEY_LAST_FULL_HISTORY_MILLIS = "last_full_history_millis"

    @Volatile private var INSTANCE: SharedPrefsSyncTelemetryStore? = null

    fun getInstance(context: Context): SharedPrefsSyncTelemetryStore {
      return INSTANCE
        ?: synchronized(this) {
          INSTANCE
            ?: SharedPrefsSyncTelemetryStore(context.applicationContext).also { INSTANCE = it }
        }
    }
  }
}
