package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.DatabaseSeeder
import com.example.data.local.FinanceTransactionEntity
import com.example.data.local.SyncSettingsEntity
import com.example.data.local.TransactionTypes
import com.example.data.repository.FinanceRepository
import com.example.data.security.DeviceAuthContext
import com.example.data.sync.SharedPrefsSyncTelemetryStore
import com.example.data.sync.SyncManager
import com.example.data.sync.SyncPhase
import com.example.data.sync.SyncTransport
import com.example.data.sync.SyncTransportResult
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyncQuotaOptimizationTest {
  private lateinit var context: Context
  private lateinit var db: AppDatabase
  private lateinit var repository: FinanceRepository

  @Before
  fun setup() = runTest {
    context = ApplicationProvider.getApplicationContext()
    context.getSharedPreferences("mis_finanzas_sync_telemetry", Context.MODE_PRIVATE)
      .edit()
      .clear()
      .commit()
    db =
      Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    DatabaseSeeder.seedIfEmpty(db.financeDao())
    repository = FinanceRepository(db.financeDao())
    repository.ensureSeeded()
    repository.saveSyncSettings(
      SyncSettingsEntity(
        deviceId = UUID.randomUUID().toString(),
        apiEndpointUrl = "https://api.ejemplo.com",
        isDeviceEnrolled = true,
        autoSyncOnWifi = true,
        lastSyncServerMillis = 1_700_000_000_000L,
      )
    )
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun recordSampleTx(amountCents: Long, merchant: String? = null): String {
    val cls = repository.classifications.first().first { TransactionTypes.isExpense(it.typeId) }
    val det = repository.details.first().first { it.classificationId == cls.id }
    val acc = repository.accounts.first().first()
    val txId = UUID.randomUUID().toString()
    repository.recordTransaction(
      tx =
        FinanceTransactionEntity(
          id = txId,
          createdAtMillis = 1_700_000_000_000L,
          operationEpochDay = 20_770L,
          fiscalPeriodKey = "2026-11",
          fiscalPeriodLabel = "nov 2026",
          typeId = TransactionTypes.GASTO_UUID,
          classificationId = cls.id,
          detailId = det.id,
          accountId = acc.id,
          merchantName = merchant,
          amountCents = amountCents,
        ),
      ensureMerchantName = merchant,
    )
    return txId
  }

  @Test
  fun pushOnlyBatch_groupsFiveCapturesIntoSinglePost_updatesServerCursor_andSkipsPull() = runTest {
    var postCalls = 0
    var getCalls = 0
    var lastPayload = ""

    val fakeTransport =
      object : SyncTransport {
        override suspend fun postJson(
          endpointUrl: String,
          jsonPayload: String,
          authContext: DeviceAuthContext,
          idempotencyKey: String?,
        ): SyncTransportResult {
          postCalls++
          lastPayload = jsonPayload
          return SyncTransportResult.Success(
            httpCode = 200,
            responseBody =
              """{"success":true,"data":{"serverTimestampMillis":1700000555000,"failedItems":[]}}""",
          )
        }

        override suspend fun getJson(
          endpointUrl: String,
          authContext: DeviceAuthContext,
        ): SyncTransportResult {
          getCalls++
          return SyncTransportResult.Success(
            httpCode = 200,
            responseBody =
              """{"success":true,"data":{"serverTimestampMillis":1700000556000,"changes":{}}}""",
          )
        }
      }

    var now = 1_700_000_100_000L
    val telemetry = SharedPrefsSyncTelemetryStore(context)
    val syncManager =
      SyncManager(
        dao = db.financeDao(),
        transport = fakeTransport,
        clockMillis = { now },
        telemetry = telemetry,
      )

    repeat(5) { idx -> recordSampleTx(amountCents = (idx + 1) * 1000L, merchant = "Comercio $idx") }

    val result =
      syncManager.syncPendingIfReady(
        isWifiConnected = true,
        pullAfterPush = false,
        respectBackoff = true,
        respectPullCooldown = true,
      )

    assertEquals(SyncPhase.SYNCED, result.phase)
    assertEquals(1, postCalls)
    assertEquals(0, getCalls)
    // Compact JSON over the wire (no pretty-print newlines)
    assertFalse(lastPayload.contains("\n"))
    val sentRoot = JSONObject(lastPayload)
    assertEquals(5, sentRoot.getJSONArray("capturedTransactions").length())
    assertEquals(5, sentRoot.getJSONObject("adminChanges").getJSONArray("merchants").length())

    val settings = db.financeDao().getSyncSettingsOnce()!!
    assertEquals(1_700_000_555_000L, settings.lastSyncServerMillis)
    assertEquals(0, settings.consecutiveFailures)
    assertEquals(0L, settings.nextAllowedAttemptMillis)
    assertEquals(1, telemetry.snapshot().batchCallsToday)
    assertEquals(0, telemetry.snapshot().pullCallsToday)
  }

  @Test
  fun pullCooldown60Min_blocksAutomaticPulls_andHandlesEmptyChangesGracefully() = runTest {
    val requestedUrls = mutableListOf<String>()
    val fakeTransport =
      object : SyncTransport {
        override suspend fun postJson(
          endpointUrl: String,
          jsonPayload: String,
          authContext: DeviceAuthContext,
          idempotencyKey: String?,
        ): SyncTransportResult =
          SyncTransportResult.Failure(message = "unexpected POST")

        override suspend fun getJson(
          endpointUrl: String,
          authContext: DeviceAuthContext,
        ): SyncTransportResult {
          requestedUrls.add(endpointUrl)
          return SyncTransportResult.Success(
            httpCode = 200,
            responseBody =
              """
              {
                "success": true,
                "data": {
                  "serverTimestampMillis": 1700001000000,
                  "changes": {
                    "transactionTypes": [],
                    "classifications": [],
                    "details": [],
                    "accounts": [],
                    "merchants": [],
                    "scheduledRules": [],
                    "transactions": [],
                    "budgets": [],
                    "budgetItems": []
                  }
                }
              }
              """.trimIndent(),
          )
        }
      }

    var now = 1_700_001_000_000L
    val telemetry = SharedPrefsSyncTelemetryStore(context)
    val syncManager =
      SyncManager(
        dao = db.financeDao(),
        transport = fakeTransport,
        clockMillis = { now },
        telemetry = telemetry,
      )

    // 1. First automatic pull executes with ?since=<cursor> and succeeds with 0 changes
    val firstPull =
      syncManager.pullRemoteChanges(
        isWifiConnected = true,
        respectBackoff = true,
        respectPullCooldown = true,
      )
    assertEquals(SyncPhase.SYNCED, firstPull.phase)
    assertEquals(0, firstPull.lastPulledCount)
    assertEquals(1, requestedUrls.size)
    assertTrue(requestedUrls.first().endsWith("/api/v1/sync/changes?since=1700000000000"))
    val afterFirst = db.financeDao().getSyncSettingsOnce()!!
    assertEquals(1_700_001_000_000L, afterFirst.lastSyncServerMillis)
    assertEquals(now, afterFirst.lastPullSuccessMillis)

    // 2. 30 minutes later (< 60 min cooldown) -> automatic pull is skipped (0 network calls)
    now += 30L * 60L * 1000L
    val skippedPull =
      syncManager.pullRemoteChanges(
        isWifiConnected = true,
        respectBackoff = true,
        respectPullCooldown = true,
      )
    assertEquals(SyncPhase.SYNCED, skippedPull.phase)
    assertEquals(1, requestedUrls.size)

    // 3. 61 minutes after first pull -> automatic pull is allowed again with updated cursor
    now += 31L * 60L * 1000L
    val secondPull =
      syncManager.pullRemoteChanges(
        isWifiConnected = true,
        respectBackoff = true,
        respectPullCooldown = true,
      )
    assertEquals(SyncPhase.SYNCED, secondPull.phase)
    assertEquals(2, requestedUrls.size)
    assertTrue(requestedUrls.last().endsWith("/api/v1/sync/changes?since=1700001000000"))
  }

  @Test
  fun quotaExhaustedAnd429_persistExponentialBackoff_andBlockAutomaticRetries() = runTest {
    var postCalls = 0
    var currentFailure =
      SyncTransportResult.Failure(
        httpCode = 500,
        errorCode = "RESOURCE_EXHAUSTED",
        message = "8 RESOURCE_EXHAUSTED: Quota exceeded",
      )

    val fakeTransport =
      object : SyncTransport {
        override suspend fun postJson(
          endpointUrl: String,
          jsonPayload: String,
          authContext: DeviceAuthContext,
          idempotencyKey: String?,
        ): SyncTransportResult {
          postCalls++
          return currentFailure
        }

        override suspend fun getJson(
          endpointUrl: String,
          authContext: DeviceAuthContext,
        ): SyncTransportResult = SyncTransportResult.Failure(message = "unexpected GET")
      }

    var now = 1_700_002_000_000L
    val syncManager =
      SyncManager(
        dao = db.financeDao(),
        transport = fakeTransport,
        clockMillis = { now },
      )

    recordSampleTx(amountCents = 5000L)

    // Attempt 1 fails with 500 RESOURCE_EXHAUSTED -> 30s persisted backoff, non-retryable by WorkManager
    val fail1 =
      syncManager.syncPendingIfReady(
        isWifiConnected = true,
        pullAfterPush = false,
        respectBackoff = true,
      )
    assertEquals(SyncPhase.ERROR, fail1.phase)
    assertTrue(fail1.isBackoffActive)
    assertFalse(fail1.isRetryableFailure)
    assertEquals(1, postCalls)
    val s1 = db.financeDao().getSyncSettingsOnce()!!
    assertEquals(1, s1.consecutiveFailures)
    assertEquals(now + 30_000L, s1.nextAllowedAttemptMillis)

    // 10s later -> blocked by persisted backoff (even on a brand new SyncManager instance!)
    now += 10_000L
    val freshManager =
      SyncManager(
        dao = db.financeDao(),
        transport = fakeTransport,
        clockMillis = { now },
      )
    val blocked =
      freshManager.syncPendingIfReady(
        isWifiConnected = true,
        pullAfterPush = false,
        respectBackoff = true,
      )
    assertEquals(SyncPhase.ERROR, blocked.phase)
    assertTrue(blocked.isBackoffActive)
    assertFalse(blocked.isRetryableFailure)
    assertEquals(1, postCalls)

    // After 30s -> Attempt 2 fails with 429 -> 120s (2m) persisted backoff
    now += 25_000L
    currentFailure =
      SyncTransportResult.Failure(
        httpCode = 429,
        errorCode = "RATE_LIMIT_EXCEEDED",
        message = "Too many requests",
      )
    val fail2 =
      freshManager.syncPendingIfReady(
        isWifiConnected = true,
        pullAfterPush = false,
        respectBackoff = true,
      )
    assertEquals(SyncPhase.ERROR, fail2.phase)
    assertEquals(2, postCalls)
    val s2 = db.financeDao().getSyncSettingsOnce()!!
    assertEquals(2, s2.consecutiveFailures)
    assertEquals(now + 120_000L, s2.nextAllowedAttemptMillis)

    // After 2m -> Attempt 3 fails -> 600s (10m) cap
    now += 125_000L
    val fail3 =
      freshManager.syncPendingIfReady(
        isWifiConnected = true,
        pullAfterPush = false,
        respectBackoff = true,
      )
    assertEquals(SyncPhase.ERROR, fail3.phase)
    assertEquals(3, postCalls)
    val s3 = db.financeDao().getSyncSettingsOnce()!!
    assertEquals(3, s3.consecutiveFailures)
    assertEquals(now + 600_000L, s3.nextAllowedAttemptMillis)
  }

  @Test
  fun permanentAuthError401_isMarkedNonRetryableForWorkManager() = runTest {
    val fakeTransport =
      object : SyncTransport {
        override suspend fun postJson(
          endpointUrl: String,
          jsonPayload: String,
          authContext: DeviceAuthContext,
          idempotencyKey: String?,
        ): SyncTransportResult =
          SyncTransportResult.Failure(
            httpCode = 401,
            errorCode = "INVALID_SIGNATURE",
            message = "Invalid signature",
          )

        override suspend fun getJson(
          endpointUrl: String,
          authContext: DeviceAuthContext,
        ): SyncTransportResult = SyncTransportResult.Failure(message = "unexpected GET")
      }

    val syncManager = SyncManager(dao = db.financeDao(), transport = fakeTransport)
    recordSampleTx(amountCents = 2500L)

    val result =
      syncManager.syncPendingIfReady(
        isWifiConnected = true,
        pullAfterPush = false,
        respectBackoff = true,
      )
    assertEquals(SyncPhase.ERROR, result.phase)
    assertFalse(result.isRetryableFailure)
    assertFalse(result.isBackoffActive)
  }

  @Test
  fun fullHistoryPull_enforces5MinuteCooldown() = runTest {
    var getCalls = 0
    val fakeTransport =
      object : SyncTransport {
        override suspend fun postJson(
          endpointUrl: String,
          jsonPayload: String,
          authContext: DeviceAuthContext,
          idempotencyKey: String?,
        ): SyncTransportResult = SyncTransportResult.Failure(message = "unexpected POST")

        override suspend fun getJson(
          endpointUrl: String,
          authContext: DeviceAuthContext,
        ): SyncTransportResult {
          getCalls++
          return SyncTransportResult.Success(
            httpCode = 200,
            responseBody = """{"success":true,"data":{"serverTimestampMillis":1700003000000,"changes":{}}}""",
          )
        }
      }

    var now = 1_700_003_000_000L
    val telemetry = SharedPrefsSyncTelemetryStore(context)
    val syncManager =
      SyncManager(
        dao = db.financeDao(),
        transport = fakeTransport,
        clockMillis = { now },
        telemetry = telemetry,
      )

    val first =
      syncManager.pullRemoteChanges(
        isWifiConnected = true,
        forceAttemptWhenNotWifi = true,
        sinceMillisOverride = 0L,
      )
    assertEquals(SyncPhase.SYNCED, first.phase)
    assertEquals(1, getCalls)

    // 2 minutes later -> blocked by 5-minute full-history cooldown
    now += 2L * 60L * 1000L
    val second =
      syncManager.pullRemoteChanges(
        isWifiConnected = true,
        forceAttemptWhenNotWifi = true,
        sinceMillisOverride = 0L,
      )
    assertEquals(SyncPhase.SYNCED, second.phase)
    assertEquals(1, getCalls)
    assertTrue(second.message.contains("Espera"))
  }

  @Test
  fun pushDebounceIsFiveMinutes_andBackgroundSchedulerEnqueuesUniqueWifiWork() {
    assertEquals(300_000L, SyncManager.PUSH_DEBOUNCE_MS)

    if (!androidx.work.WorkManager.isInitialized()) {
      androidx.work.WorkManager.initialize(
        context,
        androidx.work.Configuration.Builder()
          .setMinimumLoggingLevel(android.util.Log.DEBUG)
          .build(),
      )
    }
    val wm = androidx.work.WorkManager.getInstance(context)
    com.example.data.sync.WifiSyncScheduler.cancelAll(context)
    com.example.data.sync.WifiSyncScheduler.scheduleImmediateOnWifi(context)

    val infos = wm.getWorkInfosForUniqueWork(com.example.data.sync.WifiSyncScheduler.UNIQUE_ONETIME_WORK).get()
    assertEquals(1, infos.size)
    val info = infos.first()
    assertTrue(
      info.state == androidx.work.WorkInfo.State.ENQUEUED ||
        info.state == androidx.work.WorkInfo.State.RUNNING ||
        info.state == androidx.work.WorkInfo.State.SUCCEEDED
    )
    com.example.data.sync.WifiSyncScheduler.cancelAll(context)
  }
}
