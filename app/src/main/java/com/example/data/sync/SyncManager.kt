package com.example.data.sync

import com.example.data.local.AccountEntity
import com.example.data.local.ClassificationEntity
import com.example.data.local.DetailItemEntity
import com.example.data.local.DeviceStatus
import com.example.data.local.FinanceDao
import com.example.data.local.FinanceTransactionEntity
import com.example.data.local.MerchantEntity
import com.example.data.local.ScheduledRuleEntity
import com.example.data.local.SyncSettingsEntity
import com.example.data.local.SyncStatus
import com.example.data.local.TransactionTypeEntity
import com.example.data.security.DeviceAuthContext
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

enum class SyncPhase {
  IDLE,
  WAITING_WIFI,
  WAITING_API_CONFIG,
  SYNCING,
  SYNCED,
  REVOKED,
  ERROR,
}

data class SyncRuntimeStatus(
  val phase: SyncPhase = SyncPhase.IDLE,
  val message: String = "Listo para sincronizar",
  val lastSentCount: Int = 0,
  val lastPulledCount: Int = 0,
  val diagnosticReport: String? = null,
  val isRetryableFailure: Boolean = false,
  val isBackoffActive: Boolean = false,
)

class SyncManager(
  private val dao: FinanceDao,
  private val transport: SyncTransport,
  private val clockMillis: () -> Long = { System.currentTimeMillis() },
  private val telemetry: SyncTelemetryRecorder = NoOpSyncTelemetryRecorder,
  private val mutex: Mutex = Mutex(),
) {
  private val _runtimeStatus = MutableStateFlow(SyncRuntimeStatus())
  val runtimeStatus: StateFlow<SyncRuntimeStatus> = _runtimeStatus.asStateFlow()

  suspend fun previewPendingBatchPayload(prettyPrint: Boolean = false): SyncBatchPayload {
    val queueItems = dao.getPendingSyncQueueOnce()
    val unsyncedTxs = dao.getPendingTransactionsOnce()
    val classifications = dao.observeAllClassifications().first().associateBy { it.id }
    val details = dao.observeAllDetails().first().associateBy { it.id }
    val accounts = dao.observeAllAccounts().first().associateBy { it.id }
    val settings = ensureDeviceSettings()

    return ApiJsonBuilder.buildWifiSyncBatchJson(
      deviceLabel = settings.deviceLabel,
      pendingQueueItems = queueItems,
      unsyncedTransactions = unsyncedTxs,
      classificationsById = classifications,
      detailsById = details,
      accountsById = accounts,
      deviceId = settings.deviceId,
      nowMillis = clockMillis(),
      prettyPrint = prettyPrint,
    )
  }

  private suspend fun ensureDeviceSettings(): SyncSettingsEntity {
    val existing = dao.getSyncSettingsOnce()
    if (existing == null) {
      val created = SyncSettingsEntity(deviceId = UUID.randomUUID().toString())
      dao.upsertSyncSettings(created)
      return created
    }
    if (existing.deviceId.isBlank()) {
      val updated = existing.copy(deviceId = UUID.randomUUID().toString())
      dao.upsertSyncSettings(updated)
      return updated
    }
    return existing
  }

  private fun authContextFrom(settings: SyncSettingsEntity): DeviceAuthContext =
    DeviceAuthContext(
      deviceId = settings.deviceId,
      deviceLabel = settings.deviceLabel,
      enrollmentToken = settings.enrollmentToken,
      isEnrolled = settings.isDeviceEnrolled,
    )

  private fun isWithinAutoPullCooldown(settings: SyncSettingsEntity, nowMillis: Long): Boolean {
    return settings.lastPullSuccessMillis > 0L &&
      (nowMillis - settings.lastPullSuccessMillis) in 0L until PULL_COOLDOWN_MS
  }

  private fun isWithinManualPullCooldown(settings: SyncSettingsEntity, nowMillis: Long): Boolean {
    return settings.lastPullSuccessMillis > 0L &&
      (nowMillis - settings.lastPullSuccessMillis) in 0L until MANUAL_PULL_COOLDOWN_MS
  }

  /**
   * Pushes pending offline records to POST /api/v1/sync/batch with ECDSA P-256 signature,
   * handles partial failures & security/quota error codes (401/403/429/5xx), and optionally pulls
   * differential changes from GET /api/v1/sync/changes?since=<millis>.
   */
  suspend fun syncPendingIfReady(
    isWifiConnected: Boolean,
    forceAttemptWhenNotWifi: Boolean = false,
    pullAfterPush: Boolean = false,
    respectBackoff: Boolean = false,
    respectPullCooldown: Boolean = false,
  ): SyncRuntimeStatus =
    mutex.withLock {
      val settings = ensureDeviceSettings()

      if (settings.isDeviceRevoked) {
        return SyncRuntimeStatus(
          phase = SyncPhase.REVOKED,
          message = "Dispositivo revocado por el servidor. Sincronización automática detenida.",
        ).also { _runtimeStatus.value = it }
      }

      val nowCheck = clockMillis()
      if (respectBackoff && nowCheck < settings.nextAllowedAttemptMillis) {
        val waitSec = ((settings.nextAllowedAttemptMillis - nowCheck) / 1000L).coerceAtLeast(1L)
        return SyncRuntimeStatus(
          phase = SyncPhase.ERROR,
          message = "Sincronización en pausa por límite/cuota. Reintento en ${waitSec}s.",
          isRetryableFailure = false,
          isBackoffActive = true,
        ).also { _runtimeStatus.value = it }
      }

      val batch = previewPendingBatchPayload(prettyPrint = false)

      if (batch.totalItems == 0) {
        if (!pullAfterPush) {
          return SyncRuntimeStatus(
            phase = SyncPhase.SYNCED,
            message = "Todos los registros están sincronizados",
            lastSentCount = 0,
          ).also { _runtimeStatus.value = it }
        }
        if (respectPullCooldown && isWithinAutoPullCooldown(settings, nowCheck)) {
          return SyncRuntimeStatus(
            phase = SyncPhase.SYNCED,
            message = "Todos los registros están sincronizados",
            lastSentCount = 0,
          ).also { _runtimeStatus.value = it }
        }
        if (!respectPullCooldown && isWithinManualPullCooldown(settings, nowCheck)) {
          return SyncRuntimeStatus(
            phase = SyncPhase.SYNCED,
            message = "Ya sincronizado hace unos segundos",
            lastSentCount = 0,
          ).also { _runtimeStatus.value = it }
        }
      }

      if (!isWifiConnected && !forceAttemptWhenNotWifi) {
        return SyncRuntimeStatus(
          phase = SyncPhase.WAITING_WIFI,
          message = "${batch.totalItems} registros pendientes • Esperando conexión Wi-Fi",
        ).also { _runtimeStatus.value = it }
      }

      if (settings.apiEndpointUrl.isBlank()) {
        return SyncRuntimeStatus(
          phase = SyncPhase.WAITING_API_CONFIG,
          message =
            "Wi-Fi activo • ${batch.totalItems} pendientes • Configura la URL del API para sincronizar",
        ).also { _runtimeStatus.value = it }
      }

      var sentCount = 0
      var activeSettings = settings

      if (batch.totalItems > 0) {
        _runtimeStatus.value =
          SyncRuntimeStatus(
            phase = SyncPhase.SYNCING,
            message = "Enviando ${batch.totalItems} registros firmados vía Wi-Fi...",
          )

        val batchUrl = SyncUrlHelper.syncBatchUrl(activeSettings.apiEndpointUrl)
        val now = clockMillis()
        telemetry.recordBatchCall()
        var result =
          transport.postJson(
            endpointUrl = batchUrl,
            jsonPayload = batch.jsonString,
            authContext = authContextFrom(activeSettings),
          )

        // Auto-retry once on REPLAY_DETECTED with fresh nonce + timestamp
        if (result is SyncTransportResult.Failure && result.errorCode == "REPLAY_DETECTED") {
          telemetry.recordBatchCall()
          result =
            transport.postJson(
              endpointUrl = batchUrl,
              jsonPayload = batch.jsonString,
              authContext = authContextFrom(activeSettings),
            )
        }

        when (result) {
          is SyncTransportResult.Success -> {
            try {
              val outcome = applyBatchSuccessResponse(batch, result.responseBody, now)
              sentCount = outcome.syncedCount
              val msg =
                if (outcome.failedCount > 0) {
                  "Sincronizados ${outcome.syncedCount} registros (${outcome.failedCount} fallaron)"
                } else {
                  "Sincronizados ${outcome.syncedCount} registros (HTTP ${result.httpCode})"
                }
              val nextServerCursor =
                if (
                  outcome.serverTimestampMillis != null &&
                    outcome.serverTimestampMillis > 0L &&
                    activeSettings.lastSyncServerMillis > 0L
                ) {
                  maxOf(activeSettings.lastSyncServerMillis, outcome.serverTimestampMillis)
                } else {
                  activeSettings.lastSyncServerMillis
                }
              activeSettings =
                activeSettings.copy(
                  isDeviceEnrolled = true,
                  isDeviceRevoked = false,
                  deviceStatus = DeviceStatus.ACTIVE,
                  enrollmentToken = "",
                  apiAuthToken = "",
                  lastSuccessfulSyncMillis = now,
                  lastAttemptMillis = now,
                  lastSyncServerMillis = nextServerCursor,
                  nextAllowedAttemptMillis = 0L,
                  consecutiveFailures = 0,
                  lastSyncMessage = msg,
                )
              dao.upsertSyncSettings(activeSettings)
              if (!pullAfterPush) {
                return SyncRuntimeStatus(
                  phase = if (outcome.failedCount > 0) SyncPhase.ERROR else SyncPhase.SYNCED,
                  message = msg,
                  lastSentCount = sentCount,
                ).also { _runtimeStatus.value = it }
              }
            } catch (e: Exception) {
              val errSummary = "Error al registrar lote sincronizado (${e.javaClass.simpleName}): ${e.message ?: "desconocido"}"
              val diag =
                buildDiagnosticReport(
                  operation = "POST $batchUrl",
                  deviceId = activeSettings.deviceId,
                  httpCode = result.httpCode,
                  errorCode = e.javaClass.simpleName,
                  errorMessage = e.message ?: "Error al actualizar SQLite tras POST",
                  stackTrace = e.stackTraceToString().take(1800),
                  responseSnippet = result.responseBody.take(800),
                )
              dao.upsertSyncSettings(
                activeSettings.copy(
                  lastAttemptMillis = now,
                  lastSyncMessage = "$errSummary\n---\n$diag",
                )
              )
              return SyncRuntimeStatus(
                phase = SyncPhase.ERROR,
                message = errSummary,
                lastSentCount = 0,
                diagnosticReport = diag,
              ).also { _runtimeStatus.value = it }
            }
          }

          is SyncTransportResult.Failure -> {
            return handleSyncFailure(activeSettings, batch, result, now, endpointUrl = batchUrl)
          }
        }
      }

      // Pull differential changes from GET /api/v1/sync/changes?since=<millis>
      if (pullAfterPush) {
        if (respectPullCooldown && isWithinAutoPullCooldown(activeSettings, clockMillis())) {
          return SyncRuntimeStatus(
            phase = SyncPhase.SYNCED,
            message =
              if (sentCount > 0) "Sincronizados $sentCount registros"
              else "Todos los registros están sincronizados",
            lastSentCount = sentCount,
          ).also { _runtimeStatus.value = it }
        }
        return executePullLocked(
          settings = activeSettings,
          lastSentCount = sentCount,
          isAutomatic = respectPullCooldown,
        )
      }

      return SyncRuntimeStatus(
        phase = SyncPhase.SYNCED,
        message = "Todos los registros están sincronizados",
        lastSentCount = sentCount,
      ).also { _runtimeStatus.value = it }
    }

  suspend fun pullRemoteChanges(
    isWifiConnected: Boolean,
    forceAttemptWhenNotWifi: Boolean = false,
    sinceMillisOverride: Long? = null,
    respectBackoff: Boolean = false,
    respectPullCooldown: Boolean = false,
  ): SyncRuntimeStatus =
    mutex.withLock {
      val settings = ensureDeviceSettings()
      if (settings.isDeviceRevoked) {
        return SyncRuntimeStatus(
          phase = SyncPhase.REVOKED,
          message = "Dispositivo revocado por el servidor. Sincronización detenida.",
        ).also { _runtimeStatus.value = it }
      }
      val nowCheck = clockMillis()
      if (respectBackoff && nowCheck < settings.nextAllowedAttemptMillis) {
        val waitSec = ((settings.nextAllowedAttemptMillis - nowCheck) / 1000L).coerceAtLeast(1L)
        return SyncRuntimeStatus(
          phase = SyncPhase.ERROR,
          message = "Sincronización en pausa por límite/cuota. Reintento en ${waitSec}s.",
          isRetryableFailure = false,
          isBackoffActive = true,
        ).also { _runtimeStatus.value = it }
      }
      if (respectPullCooldown && isWithinAutoPullCooldown(settings, nowCheck)) {
        return SyncRuntimeStatus(
          phase = SyncPhase.SYNCED,
          message = "Todos los registros están sincronizados",
        ).also { _runtimeStatus.value = it }
      }
      if (sinceMillisOverride == 0L) {
        val lastFull = telemetry.snapshot().lastFullHistoryPullMillis
        if (lastFull > 0L && (nowCheck - lastFull) in 0L until FULL_HISTORY_COOLDOWN_MS) {
          val waitMin =
            (((FULL_HISTORY_COOLDOWN_MS - (nowCheck - lastFull)) + 59_999L) / 60_000L)
              .coerceAtLeast(1L)
          return SyncRuntimeStatus(
            phase = SyncPhase.SYNCED,
            message = "Histórico descargado recientemente. Espera ${waitMin} min para repetir.",
          ).also { _runtimeStatus.value = it }
        }
      }
      if (!isWifiConnected && !forceAttemptWhenNotWifi) {
        return SyncRuntimeStatus(
          phase = SyncPhase.WAITING_WIFI,
          message = "Esperando conexión Wi-Fi para descargar cambios",
        ).also { _runtimeStatus.value = it }
      }
      if (settings.apiEndpointUrl.isBlank()) {
        return SyncRuntimeStatus(
          phase = SyncPhase.WAITING_API_CONFIG,
          message = "Configura la URL del API para descargar cambios",
        ).also { _runtimeStatus.value = it }
      }
      executePullLocked(
        settings = settings,
        lastSentCount = 0,
        sinceMillisOverride = sinceMillisOverride,
        isAutomatic = respectPullCooldown,
      )
    }

  private suspend fun executePullLocked(
    settings: SyncSettingsEntity,
    lastSentCount: Int,
    sinceMillisOverride: Long? = null,
    isAutomatic: Boolean = false,
  ): SyncRuntimeStatus {
    _runtimeStatus.value =
      SyncRuntimeStatus(
        phase = SyncPhase.SYNCING,
        message =
          if (sinceMillisOverride == 0L) "Descargando histórico completo desde el servidor..."
          else "Descargando cambios desde el servidor...",
        lastSentCount = lastSentCount,
      )

    // Guard against repeatedly sending since=0 automatically if a previous pull already ran
    val effectiveSince =
      when {
        sinceMillisOverride != null -> sinceMillisOverride
        isAutomatic && settings.lastSyncServerMillis == 0L && settings.lastPullSuccessMillis > 0L ->
          settings.lastPullSuccessMillis
        else -> settings.lastSyncServerMillis
      }
    val url = SyncUrlHelper.syncChangesUrl(settings.apiEndpointUrl, effectiveSince)
    val now = clockMillis()
    var result = transport.getJson(endpointUrl = url, authContext = authContextFrom(settings))
    if (result is SyncTransportResult.Failure && result.errorCode == "REPLAY_DETECTED") {
      result = transport.getJson(endpointUrl = url, authContext = authContextFrom(settings))
    }

    return when (result) {
      is SyncTransportResult.Success -> {
        try {
          val pullResult = applyPullChangesResponse(result.responseBody, now)
          telemetry.recordPullCall(
            pulledDocs = pullResult.appliedCount,
            isFullHistory = (sinceMillisOverride == 0L),
            nowMillis = now,
          )
          val msg =
            if (lastSentCount > 0) {
              "Enviados $lastSentCount • Descargados ${pullResult.appliedCount} cambios"
            } else {
              "Descargados ${pullResult.appliedCount} cambios del servidor"
            }
          val nextCursor =
            pullResult.serverTimestampMillis?.takeIf { it > 0L }
              ?: maxOf(settings.lastSyncServerMillis, now)
          dao.upsertSyncSettings(
            settings.copy(
              isDeviceEnrolled = true,
              isDeviceRevoked = false,
              deviceStatus = DeviceStatus.ACTIVE,
              enrollmentToken = "",
              apiAuthToken = "",
              lastSuccessfulSyncMillis = now,
              lastAttemptMillis = now,
              lastSyncServerMillis = nextCursor,
              lastPullSuccessMillis = now,
              nextAllowedAttemptMillis = 0L,
              consecutiveFailures = 0,
              lastSyncMessage = msg,
            )
          )
          SyncRuntimeStatus(
            phase = SyncPhase.SYNCED,
            message = msg,
            lastSentCount = lastSentCount,
            lastPulledCount = pullResult.appliedCount,
            diagnosticReport = null,
          ).also { _runtimeStatus.value = it }
        } catch (e: Exception) {
          val errSummary = "Error al aplicar cambios locales (${e.javaClass.simpleName}): ${e.message ?: "desconocido"}"
          val diag = buildDiagnosticReport(
            operation = "GET $url",
            deviceId = settings.deviceId,
            httpCode = result.httpCode,
            errorCode = e.javaClass.simpleName,
            errorMessage = e.message ?: "Error al guardar en SQLite",
            stackTrace = e.stackTraceToString().take(1800),
            responseSnippet = result.responseBody.take(800),
          )
          dao.upsertSyncSettings(
            settings.copy(
              lastAttemptMillis = now,
              lastSyncMessage = "$errSummary\n---\n$diag",
            )
          )
          SyncRuntimeStatus(
            phase = SyncPhase.ERROR,
            message = errSummary,
            lastSentCount = lastSentCount,
            diagnosticReport = diag,
          ).also { _runtimeStatus.value = it }
        }
      }

      is SyncTransportResult.Failure -> {
        telemetry.recordPullCall(
          pulledDocs = 0,
          isFullHistory = false,
          nowMillis = now,
        )
        handleSyncFailure(settings, batch = null, failure = result, now = now, endpointUrl = url)
      }
    }
  }

  private data class BatchApplyOutcome(
    val syncedCount: Int,
    val failedCount: Int,
    val serverTimestampMillis: Long? = null,
  )

  private suspend fun applyBatchSuccessResponse(
    batch: SyncBatchPayload,
    responseBody: String,
    now: Long,
  ): BatchApplyOutcome {
    val parsedData =
      runCatching { JSONObject(responseBody).optJSONObject("data") }.getOrNull()
    if (parsedData == null) {
      dao.markBatchSyncedAtomic(
        queueIds = batch.includedQueueIds,
        transactionIds = batch.includedTransactionIds,
        syncedAtMillis = now,
        reconciliationIds = batch.includedReconciliationIds,
      )
      return BatchApplyOutcome(syncedCount = batch.totalItems, failedCount = 0)
    }

    val serverTs =
      if (parsedData.has("serverTimestampMillis")) {
        parsedData.optLong("serverTimestampMillis").takeIf { it > 0L }
      } else null

    val failedIds = mutableSetOf<String>()
    val failedArray = parsedData.optJSONArray("failedItems")
    if (failedArray != null) {
      for (i in 0 until failedArray.length()) {
        val obj = failedArray.optJSONObject(i) ?: continue
        val fId = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
        failedIds.add(fId)
      }
    }

    if (failedIds.isEmpty()) {
      dao.markBatchSyncedAtomic(
        queueIds = batch.includedQueueIds,
        transactionIds = batch.includedTransactionIds,
        syncedAtMillis = now,
        reconciliationIds = batch.includedReconciliationIds,
      )
      return BatchApplyOutcome(
        syncedCount = batch.totalItems,
        failedCount = 0,
        serverTimestampMillis = serverTs,
      )
    }

    // Partial failure: mark only non-failed items as SYNCED
    val pendingQueue = dao.getPendingSyncQueueOnce()
    val succeededQueueIds =
      pendingQueue
        .filter { it.id in batch.includedQueueIds && it.entityId !in failedIds }
        .map { it.id }
    val failedQueueIds =
      pendingQueue
        .filter { it.id in batch.includedQueueIds && it.entityId in failedIds }
        .map { it.id }
    val succeededTxIds = batch.includedTransactionIds.filter { it !in failedIds }
    val failedTxIds = batch.includedTransactionIds.filter { it in failedIds }
    val succeededRecIds = batch.includedReconciliationIds.filter { it !in failedIds }
    val failedRecIds = batch.includedReconciliationIds.filter { it in failedIds }

    dao.markBatchSyncedAtomic(
      queueIds = succeededQueueIds,
      transactionIds = succeededTxIds,
      syncedAtMillis = now,
      reconciliationIds = succeededRecIds,
    )
    if (failedQueueIds.isNotEmpty()) {
      failedQueueIds.chunked(500).forEach { chunk ->
        dao.markSyncQueueItemsFailed(chunk, now, "Fallo parcial reportado por el servidor")
      }
    }
    if (failedTxIds.isNotEmpty()) {
      failedTxIds.chunked(500).forEach { chunk -> dao.markTransactionsFailed(chunk) }
    }
    if (failedRecIds.isNotEmpty()) {
      failedRecIds.chunked(500).forEach { chunk -> dao.markReconciliationsFailed(chunk) }
    }
    return BatchApplyOutcome(
      syncedCount = (batch.totalItems - failedIds.size).coerceAtLeast(0),
      failedCount = failedIds.size,
      serverTimestampMillis = serverTs,
    )
  }

  private data class PullApplyOutcome(val appliedCount: Int, val serverTimestampMillis: Long?)

  private suspend fun applyPullChangesResponse(
    responseBody: String,
    now: Long,
  ): PullApplyOutcome {
    val root = runCatching { JSONObject(responseBody) }.getOrNull() ?: return PullApplyOutcome(0, null)
    val data = root.optJSONObject("data") ?: return PullApplyOutcome(0, null)
    val serverTs = if (data.has("serverTimestampMillis")) data.optLong("serverTimestampMillis") else null
    val changes = data.optJSONObject("changes") ?: return PullApplyOutcome(0, serverTs)

    val typesList = mutableListOf<TransactionTypeEntity>()
    changes.optJSONArray("transactionTypes")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        typesList.add(
          TransactionTypeEntity(
            id = o.getString("id"),
            code = o.optString("code", "GASTO"),
            name = o.optString("name", "Gasto"),
            sortOrder = o.optInt("sortOrder", i),
            isDefault = o.optBoolean("default", true),
          )
        )
      }
    }

    val classificationsList = mutableListOf<ClassificationEntity>()
    changes.optJSONArray("classifications")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        classificationsList.add(
          ClassificationEntity(
            id = o.getString("id"),
            typeId = o.getString("typeId"),
            name = o.getString("name"),
            sortOrder = o.optInt("sortOrder", i),
            isActive = o.optBoolean("isActive", true),
            monthlyBudgetCents = if (o.isNull("monthlyBudgetCents")) null else o.optLong("monthlyBudgetCents"),
            isPinned = o.optBoolean("isPinned", false),
            isDefault = o.optBoolean("default", false),
            deletedAtMillis = optDeletedMillis(o),
          )
        )
      }
    }

    val detailsList = mutableListOf<DetailItemEntity>()
    changes.optJSONArray("details")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        detailsList.add(
          DetailItemEntity(
            id = o.getString("id"),
            classificationId = o.getString("classificationId"),
            name = o.getString("name"),
            sortOrder = o.optInt("sortOrder", i),
            isActive = o.optBoolean("isActive", true),
            isPinned = o.optBoolean("isPinned", false),
            isDefault = o.optBoolean("default", false),
            deletedAtMillis = optDeletedMillis(o),
          )
        )
      }
    }

    val accountsList = mutableListOf<AccountEntity>()
    changes.optJSONArray("accounts")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val accountKind = o.optString("accountKind", "DEBIT")
        val isCredit =
          o.optBoolean("isCredit", false) || accountKind.equals("CREDIT", ignoreCase = true)
        accountsList.add(
          AccountEntity(
            id = o.getString("id"),
            name = o.getString("name"),
            shortLabel = o.optString("shortLabel", o.getString("name")),
            balanceCents = o.optLong("balanceCents", 0L),
            currency = o.optString("currency", "MXN"),
            accountKind = accountKind,
            sortOrder = o.optInt("sortOrder", i),
            isActive = o.optBoolean("isActive", true),
            isPinned = o.optBoolean("isPinned", false),
            isDefault = o.optBoolean("default", false),
            deletedAtMillis = optDeletedMillis(o),
            isCredit = isCredit,
            creditSubtype = if (o.isNull("creditSubtype")) null else o.optString("creditSubtype").takeIf { it.isNotBlank() },
            creditLimitCents = if (o.isNull("creditLimitCents")) null else o.optLong("creditLimitCents"),
            cutoffDay = if (o.isNull("cutoffDay")) null else o.optInt("cutoffDay"),
            paymentDueDay = if (o.isNull("paymentDueDay")) null else o.optInt("paymentDueDay"),
          )
        )
      }
    }

    val merchantsList = mutableListOf<MerchantEntity>()
    changes.optJSONArray("merchants")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        merchantsList.add(
          MerchantEntity(
            id = o.getString("id"),
            name = o.getString("name"),
            sortOrder = o.optInt("sortOrder", i),
            isActive = o.optBoolean("isActive", true),
            isPinned = o.optBoolean("isPinned", false),
            isDefault = o.optBoolean("default", false),
            deletedAtMillis = optDeletedMillis(o),
          )
        )
      }
    }

    val rulesList = mutableListOf<ScheduledRuleEntity>()
    changes.optJSONArray("scheduledRules")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        rulesList.add(
          ScheduledRuleEntity(
            id = o.getString("id"),
            title = o.getString("title"),
            typeId = o.getString("typeId"),
            classificationId = o.getString("classificationId"),
            detailId = o.getString("detailId"),
            accountId = o.getString("accountId"),
            merchantName = if (o.isNull("merchantName")) null else o.optString("merchantName"),
            amountCents = o.optLong("amountCents", 0L),
            dayOfMonth = o.optInt("dayOfMonth", 1),
            isEndOfMonth = o.optBoolean("isEndOfMonth", false),
            isActive = o.optBoolean("isActive", true),
            lastConfirmedPeriodKey =
              if (o.isNull("lastConfirmedPeriodKey")) null else o.optString("lastConfirmedPeriodKey"),
            snoozedUntilEpochDay =
              if (o.isNull("snoozedUntilEpochDay")) null else o.optLong("snoozedUntilEpochDay"),
            isDefault = o.optBoolean("default", false),
            deletedAtMillis = optDeletedMillis(o),
            ruleKind = o.optString("ruleKind", "RECURRING").ifBlank { "RECURRING" },
            installmentPlanId = if (o.isNull("installmentPlanId")) null else o.optString("installmentPlanId").takeIf { it.isNotBlank() },
            totalInstallments = if (o.isNull("totalInstallments")) null else o.optInt("totalInstallments"),
            executedInstallments = o.optInt("executedInstallments", 0),
            startFiscalPeriodKey = if (o.isNull("startFiscalPeriodKey")) null else o.optString("startFiscalPeriodKey").takeIf { it.isNotBlank() },
            autoExecute = o.optBoolean("autoExecute", false),
          )
        )
      }
    }

    val transactionsList = mutableListOf<FinanceTransactionEntity>()
    changes.optJSONArray("transactions")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val updated = o.optLong("updatedAtMillis", now)
        val opEpochDay = o.optLong("operationEpochDay")
        val computedPeriod = com.example.domain.FiscalPeriodCalculator.computeFiscalPeriod(opEpochDay)
        val periodKey =
          o.optString("fiscalPeriodKey").trim().ifBlank { computedPeriod.key }
        val periodLabel =
          o.optString("fiscalPeriodLabel").trim().ifBlank {
            com.example.domain.FiscalPeriod.fromKey(periodKey)?.label ?: computedPeriod.label
          }
        transactionsList.add(
          FinanceTransactionEntity(
            id = o.getString("id"),
            createdAtMillis = o.optLong("createdAtMillis", updated),
            operationEpochDay = opEpochDay,
            fiscalPeriodKey = periodKey,
            fiscalPeriodLabel = periodLabel,
            typeId = o.getString("typeId"),
            classificationId = o.getString("classificationId"),
            detailId = o.getString("detailId"),
            accountId = o.getString("accountId"),
            merchantName = if (o.isNull("merchantName")) null else o.optString("merchantName"),
            amountCents = o.optLong("amountCents"),
            note = if (o.isNull("note")) null else o.optString("note"),
            updatedAtMillis = updated,
            syncStatus = SyncStatus.SYNCED,
            syncedAtMillis = now,
            isDefault = o.optBoolean("default", false),
            deletedAtMillis = optDeletedMillis(o),
            transactionKind = o.optString("transactionKind", "STANDARD").ifBlank { "STANDARD" },
            targetAccountId = if (o.isNull("targetAccountId")) null else o.optString("targetAccountId").takeIf { it.isNotBlank() },
            paymentMode = if (o.isNull("paymentMode")) null else o.optString("paymentMode").takeIf { it.isNotBlank() },
            installmentsTotal = if (o.isNull("installmentsTotal")) null else o.optInt("installmentsTotal"),
            gracePeriods = if (o.isNull("gracePeriods")) null else o.optInt("gracePeriods"),
            totalPayableCents = if (o.isNull("totalPayableCents")) null else o.optLong("totalPayableCents"),
            installmentPlanId = if (o.isNull("installmentPlanId")) null else o.optString("installmentPlanId").takeIf { it.isNotBlank() },
            installmentNumber = if (o.isNull("installmentNumber")) null else o.optInt("installmentNumber"),
            isLineReserveOnly = o.optBoolean("isLineReserveOnly", false),
            principalPortionCents = if (o.isNull("principalPortionCents")) null else o.optLong("principalPortionCents"),
            interestPortionCents = if (o.isNull("interestPortionCents")) null else o.optLong("interestPortionCents"),
            reconciliationId = if (o.isNull("reconciliationId")) null else o.optString("reconciliationId").takeIf { it.isNotBlank() },
            reconcilesGapId = if (o.isNull("reconcilesGapId")) null else o.optString("reconcilesGapId").takeIf { it.isNotBlank() },
          )
        )
      }
    }

    val budgetsList = mutableListOf<com.example.data.local.BudgetEntity>()
    changes.optJSONArray("budgets")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val created = o.optLong("createdAtMillis", now)
        val updated = o.optLong("updatedAtMillis", created)
        budgetsList.add(
          com.example.data.local.BudgetEntity(
            id = o.getString("id"),
            fiscalPeriodKey = o.getString("fiscalPeriodKey"),
            expectedIncomeCents =
              if (o.isNull("expectedIncomeCents")) null else o.optLong("expectedIncomeCents"),
            savingsGoalCents =
              if (o.isNull("savingsGoalCents")) null else o.optLong("savingsGoalCents"),
            globalExpenseLimitCents =
              if (o.isNull("globalExpenseLimitCents")) null
              else o.optLong("globalExpenseLimitCents"),
            notes = if (o.isNull("notes")) null else o.optString("notes"),
            isDefault = o.optBoolean("default", false),
            createdAtMillis = created,
            updatedAtMillis = updated,
            deletedAtMillis = optDeletedMillis(o),
          )
        )
      }
    }

    val budgetItemsList = mutableListOf<com.example.data.local.BudgetItemEntity>()
    changes.optJSONArray("budgetItems")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val created = o.optLong("createdAtMillis", now)
        val updated = o.optLong("updatedAtMillis", created)
        budgetItemsList.add(
          com.example.data.local.BudgetItemEntity(
            id = o.getString("id"),
            budgetId = o.getString("budgetId"),
            fiscalPeriodKey = o.getString("fiscalPeriodKey"),
            classificationId = o.getString("classificationId"),
            detailId = if (o.isNull("detailId")) null else o.optString("detailId"),
            amountCents = o.optLong("amountCents", 0L),
            warningThresholdPercent = o.optInt("warningThresholdPercent", 80).coerceIn(1, 99),
            rolloverEnabled = o.optBoolean("rolloverEnabled", false),
            rolloverCapCents =
              if (o.isNull("rolloverCapCents")) null else o.optLong("rolloverCapCents"),
            isDefault = o.optBoolean("default", false),
            createdAtMillis = created,
            updatedAtMillis = updated,
            deletedAtMillis = optDeletedMillis(o),
          )
        )
      }
    }

    val creditPlansList = mutableListOf<com.example.data.local.CreditInstallmentPlanEntity>()
    changes.optJSONArray("creditInstallmentPlans")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val created = o.optLong("createdAtMillis", now)
        val updated = o.optLong("updatedAtMillis", created)
        creditPlansList.add(
          com.example.data.local.CreditInstallmentPlanEntity(
            id = o.getString("id"),
            accountId = o.getString("accountId"),
            originTransactionId = o.getString("originTransactionId"),
            paymentMode = o.optString("paymentMode", "MSI"),
            principalCents = o.optLong("principalCents", 0L),
            totalPayableCents = o.optLong("totalPayableCents", 0L),
            installmentsTotal = o.optInt("installmentsTotal", 2),
            gracePeriods = o.optInt("gracePeriods", 0),
            executedInstallments = o.optInt("executedInstallments", 0),
            nextExecutionPeriodKey =
              if (o.isNull("nextExecutionPeriodKey")) null
              else o.optString("nextExecutionPeriodKey").takeIf { it.isNotBlank() },
            status = o.optString("status", "ACTIVE"),
            createdAtMillis = created,
            updatedAtMillis = updated,
            deletedAtMillis = optDeletedMillis(o),
          )
        )
      }
    }

    val reconciliationsList = mutableListOf<com.example.data.local.AccountReconciliationEntity>()
    changes.optJSONArray("accountReconciliations")?.let { arr ->
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val created = o.optLong("createdAtMillis", now)
        val updated = o.optLong("updatedAtMillis", created)
        val opEpochDay = o.optLong("operationEpochDay")
        val periodKey =
          o.optString("fiscalPeriodKey").trim().ifBlank {
            com.example.domain.FiscalPeriodCalculator.computeFiscalPeriod(opEpochDay).key
          }
        reconciliationsList.add(
          com.example.data.local.AccountReconciliationEntity(
            id = o.getString("id"),
            accountId = o.getString("accountId"),
            reconciliationKind = o.optString("reconciliationKind", "CASH"),
            operationEpochDay = opEpochDay,
            fiscalPeriodKey = periodKey,
            previousBalanceCents = o.optLong("previousBalanceCents", 0L),
            declaredBalanceCents = o.optLong("declaredBalanceCents", 0L),
            discrepancyCents = o.optLong("discrepancyCents", 0L),
            absDiscrepancyCents = o.optLong("absDiscrepancyCents", 0L),
            explainedCents = o.optLong("explainedCents", 0L),
            remainingUnexplainedCents = o.optLong("remainingUnexplainedCents", 0L),
            status = o.optString("status", "UNEXPLAINED"),
            adjustmentTransactionId =
              if (o.isNull("adjustmentTransactionId")) null
              else o.optString("adjustmentTransactionId").takeIf { it.isNotBlank() },
            syncStatus = SyncStatus.SYNCED,
            syncedAtMillis = now,
            createdAtMillis = created,
            updatedAtMillis = updated,
            deletedAtMillis = optDeletedMillis(o),
          )
        )
      }
    }

    dao.applyPullChangesAtomic(
      types = typesList,
      classifications = classificationsList,
      details = detailsList,
      accounts = accountsList,
      merchants = merchantsList,
      scheduledRules = rulesList,
      transactions = transactionsList,
      budgets = budgetsList,
      budgetItems = budgetItemsList,
      creditPlans = creditPlansList,
      reconciliations = reconciliationsList,
    )

    val count =
      typesList.size +
        classificationsList.size +
        detailsList.size +
        accountsList.size +
        merchantsList.size +
        rulesList.size +
        transactionsList.size +
        budgetsList.size +
        budgetItemsList.size +
        creditPlansList.size +
        reconciliationsList.size

    return PullApplyOutcome(appliedCount = count, serverTimestampMillis = serverTs)
  }

  private fun optDeletedMillis(obj: JSONObject): Long? {
    if (!obj.isNull("deletedAtMillis")) return obj.optLong("deletedAtMillis")
    if (!obj.isNull("deletedAt") && obj.optString("deletedAt").isNotBlank()) {
      return System.currentTimeMillis()
    }
    return null
  }

  private fun buildDiagnosticReport(
    operation: String,
    deviceId: String,
    httpCode: Int?,
    errorCode: String?,
    errorMessage: String,
    stackTrace: String? = null,
    responseSnippet: String? = null,
  ): String {
    return buildString {
      appendLine("=== Diagnóstico de Sincronización (Mis Finanzas v1.2) ===")
      appendLine("Timestamp: ${ApiJsonBuilder.formatIsoUtc(System.currentTimeMillis())}")
      appendLine("Operación: $operation")
      appendLine("DeviceId: $deviceId")
      if (httpCode != null) appendLine("HTTP Status: $httpCode")
      if (!errorCode.isNullOrBlank()) appendLine("Error Code: $errorCode")
      appendLine("Mensaje: $errorMessage")
      if (!responseSnippet.isNullOrBlank()) {
        appendLine("Respuesta (fragmento): $responseSnippet")
      }
      if (!stackTrace.isNullOrBlank()) {
        appendLine("Stacktrace:")
        appendLine(stackTrace)
      }
    }
  }

  private suspend fun handleSyncFailure(
    settings: SyncSettingsEntity,
    batch: SyncBatchPayload?,
    failure: SyncTransportResult.Failure,
    now: Long,
    endpointUrl: String = settings.apiEndpointUrl,
  ): SyncRuntimeStatus {
    val isQuotaOrServerBackoff =
      failure.errorCode in setOf("RATE_LIMIT_EXCEEDED", "RESOURCE_EXHAUSTED", "QUOTA_EXCEEDED") ||
        failure.httpCode == 429 ||
        (failure.httpCode != null && failure.httpCode >= 500) ||
        failure.message.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
        failure.message.contains("Quota exceeded", ignoreCase = true)

    val nextFailures =
      if (isQuotaOrServerBackoff) settings.consecutiveFailures + 1 else settings.consecutiveFailures
    val backoffMs =
      if (isQuotaOrServerBackoff) backoffDelayForAttempt(nextFailures) else 0L
    val nextAllowed =
      if (isQuotaOrServerBackoff) now + backoffMs else settings.nextAllowedAttemptMillis

    val userMessage =
      when {
        failure.errorCode == "TIMESTAMP_EXPIRED" ->
          "Desfase de reloj detectado (401). Verifica la fecha/hora automática del teléfono."
        failure.errorCode == "REPLAY_DETECTED" ->
          "Petición rechazada por anti-replay (401). Intenta sincronizar nuevamente."
        failure.errorCode == "INVALID_SIGNATURE" ->
          "Firma criptográfica inválida (401). Verifica la configuración de llave del dispositivo."
        failure.errorCode == "DEVICE_REVOKED" ->
          "Dispositivo revocado (403). Se detuvo la sincronización automática."
        failure.errorCode == "DEVICE_PENDING_APPROVAL" ->
          "Dispositivo pendiente de aprobación (403). Aprueba este Device ID desde el administrador web."
        failure.errorCode == "ENROLLMENT_TOKEN_EXPIRED" ->
          "El código de vinculación expiró (403). Genera un código nuevo en el administrador web."
        failure.errorCode == "INVALID_ENROLLMENT_TOKEN" ->
          "Código de vinculación inválido (403). Ingresa el código de un solo uso generado en el administrador web."
        failure.errorCode == "RATE_LIMIT_EXCEEDED" || failure.httpCode == 429 ->
          "Límite de peticiones excedido (429). Reintento en ${backoffMs / 1000L}s."
        isQuotaOrServerBackoff ->
          "Servidor ocupado o cuota excedida (${failure.httpCode ?: "5xx"}). Reintento en ${backoffMs / 1000L}s."
        else -> failure.message
      }

    val diag =
      buildDiagnosticReport(
        operation = if (batch != null) "POST $endpointUrl" else "GET $endpointUrl",
        deviceId = settings.deviceId,
        httpCode = failure.httpCode,
        errorCode = failure.errorCode,
        errorMessage = userMessage,
      )

    if (batch != null) {
      if (batch.includedQueueIds.isNotEmpty()) {
        batch.includedQueueIds.chunked(500).forEach { chunk ->
          dao.markSyncQueueItemsFailed(chunk, now, userMessage)
        }
      }
      if (batch.includedTransactionIds.isNotEmpty()) {
        batch.includedTransactionIds.chunked(500).forEach { chunk ->
          dao.markTransactionsFailed(chunk)
        }
      }
    }

    val isRevoked = failure.errorCode == "DEVICE_REVOKED"
    val nextDeviceStatus =
      when {
        isRevoked -> DeviceStatus.REVOKED
        failure.errorCode == "DEVICE_PENDING_APPROVAL" -> DeviceStatus.PENDING_APPROVAL
        else -> settings.deviceStatus
      }
    dao.upsertSyncSettings(
      settings.copy(
        isDeviceRevoked = settings.isDeviceRevoked || isRevoked,
        deviceStatus = nextDeviceStatus,
        autoSyncOnWifi = if (isRevoked) false else settings.autoSyncOnWifi,
        lastAttemptMillis = now,
        nextAllowedAttemptMillis = if (isRevoked) 0L else nextAllowed,
        consecutiveFailures = if (isRevoked) 0 else nextFailures,
        lastSyncMessage = "$userMessage\n---\n$diag",
      )
    )

    val isPermanentAuthOrClientError =
      failure.httpCode in setOf(400, 401, 403, 404, 422) ||
        failure.errorCode in
          setOf(
            "DEVICE_REVOKED",
            "DEVICE_PENDING_APPROVAL",
            "ENROLLMENT_TOKEN_EXPIRED",
            "INVALID_ENROLLMENT_TOKEN",
            "INVALID_SIGNATURE",
            "TIMESTAMP_EXPIRED",
          )
    // Only transient network failures (httpCode == null) should trigger WorkManager Result.retry()
    val isRetryable = !isPermanentAuthOrClientError && !isQuotaOrServerBackoff

    val phase = if (isRevoked) SyncPhase.REVOKED else SyncPhase.ERROR
    return SyncRuntimeStatus(
      phase = phase,
      message = userMessage,
      lastSentCount = 0,
      diagnosticReport = diag,
      isRetryableFailure = isRetryable,
      isBackoffActive = isQuotaOrServerBackoff,
    ).also { _runtimeStatus.value = it }
  }

  fun refreshIdleStatus(
    isWifiConnected: Boolean,
    pendingCount: Int,
    apiUrlConfigured: Boolean,
    isDeviceRevoked: Boolean = false,
  ) {
    if (_runtimeStatus.value.phase == SyncPhase.SYNCING) return
    val next =
      when {
        isDeviceRevoked ->
          SyncRuntimeStatus(
            phase = SyncPhase.REVOKED,
            message = "Dispositivo revocado • Sincronización automática detenida",
          )
        pendingCount == 0 ->
          SyncRuntimeStatus(
            phase = SyncPhase.SYNCED,
            message =
              if (isWifiConnected) "Wi-Fi conectado • Sin datos pendientes"
              else "Modo offline • Todo sincronizado",
          )
        !isWifiConnected ->
          SyncRuntimeStatus(
            phase = SyncPhase.WAITING_WIFI,
            message = "$pendingCount pendientes • Se enviarán al conectar Wi-Fi",
          )
        !apiUrlConfigured ->
          SyncRuntimeStatus(
            phase = SyncPhase.WAITING_API_CONFIG,
            message = "Wi-Fi conectado • $pendingCount pendientes • Falta configurar URL del API",
          )
        _runtimeStatus.value.phase == SyncPhase.ERROR -> _runtimeStatus.value
        else ->
          SyncRuntimeStatus(
            phase = SyncPhase.IDLE,
            message = "Wi-Fi conectado • $pendingCount pendientes listos para enviar",
          )
      }
    _runtimeStatus.value = next
  }

  /**
   * Downloads the financial statement PDF for the given fiscal period (YYYY-MM) from
   * GET /api/v1/reports/financial.pdf with DeviceSignatureAuth and single REPLAY_DETECTED retry.
   */
  suspend fun downloadFinancialStatementPdf(
    periodKey: String,
    includeBudgetSuggestions: Boolean = true,
    includeTransactions: Boolean = true,
  ): BinaryDownloadResult {
    val settings = ensureDeviceSettings()
    if (settings.isDeviceRevoked) {
      return BinaryDownloadResult.Failure(
        httpCode = 403,
        errorCode = "DEVICE_REVOKED",
        message = "Dispositivo revocado por el servidor.",
      )
    }
    if (settings.apiEndpointUrl.isBlank()) {
      return BinaryDownloadResult.Failure(
        message = "Configura la URL del API en Administración para descargar el estado de cuenta."
      )
    }
    val url =
      SyncUrlHelper.financialReportPdfUrl(
        rawUrl = settings.apiEndpointUrl,
        periodKey = periodKey,
        includeBudgetSuggestions = includeBudgetSuggestions,
        includeTransactions = includeTransactions,
      )
    val auth = authContextFrom(settings)
    telemetry.recordPdfCall()
    var result =
      transport.getBinary(
        endpointUrl = url,
        acceptMimeType = "application/pdf",
        authContext = auth,
      )
    if (result is BinaryDownloadResult.Failure && result.errorCode == "REPLAY_DETECTED") {
      telemetry.recordPdfCall()
      result =
        transport.getBinary(
          endpointUrl = url,
          acceptMimeType = "application/pdf",
          authContext = auth,
        )
    }
    return result
  }

  /**
   * Lists supported bank PDF parsers from GET /api/v1/bank-statements/parsers.
   */
  suspend fun fetchBankStatementParsers(): Result<List<BankStatementParserInfo>> {
    val settings = ensureDeviceSettings()
    if (settings.isDeviceRevoked) {
      return Result.failure(IllegalStateException("Dispositivo revocado por el servidor."))
    }
    if (settings.apiEndpointUrl.isBlank()) {
      return Result.failure(
        IllegalStateException("Configura la URL del API en Administración para consultar parsers.")
      )
    }
    val url = SyncUrlHelper.bankStatementsParsersUrl(settings.apiEndpointUrl)
    val auth = authContextFrom(settings)
    var result = transport.getJson(url, auth)
    if (result is SyncTransportResult.Failure && result.errorCode == "REPLAY_DETECTED") {
      result = transport.getJson(url, auth)
    }
    return when (result) {
      is SyncTransportResult.Success ->
        Result.success(parseBankStatementParsers(result.responseBody))
      is SyncTransportResult.Failure ->
        Result.failure(IllegalStateException(result.message))
    }
  }

  /**
   * Lists uploaded bank statement control records from GET /api/v1/bank-statements.
   */
  suspend fun fetchBankStatements(
    fiscalPeriodKey: String? = null,
  ): Result<List<BankStatementRecord>> {
    val settings = ensureDeviceSettings()
    if (settings.isDeviceRevoked) {
      return Result.failure(IllegalStateException("Dispositivo revocado por el servidor."))
    }
    if (settings.apiEndpointUrl.isBlank()) {
      return Result.failure(
        IllegalStateException("Configura la URL del API en Administración para consultar cargas.")
      )
    }
    val url = SyncUrlHelper.bankStatementsListUrl(settings.apiEndpointUrl, fiscalPeriodKey)
    val auth = authContextFrom(settings)
    var result = transport.getJson(url, auth)
    if (result is SyncTransportResult.Failure && result.errorCode == "REPLAY_DETECTED") {
      result = transport.getJson(url, auth)
    }
    return when (result) {
      is SyncTransportResult.Success ->
        Result.success(parseBankStatementRecords(result.responseBody))
      is SyncTransportResult.Failure ->
        Result.failure(IllegalStateException(result.message))
    }
  }

  /**
   * Uploads and processes a PDF bank statement in memory via POST /api/v1/bank-statements/upload.
   * Password (if provided) is only sent in memory and never persisted locally.
   */
  suspend fun uploadBankStatementPdf(
    fileName: String,
    fileBytes: ByteArray,
    fiscalPeriodKey: String,
    parserId: String? = null,
    password: String? = null,
    strictReconciliation: Boolean = true,
  ): Result<BankStatementUploadOutcome> {
    val settings = ensureDeviceSettings()
    if (settings.isDeviceRevoked) {
      return Result.failure(IllegalStateException("Dispositivo revocado por el servidor."))
    }
    if (settings.apiEndpointUrl.isBlank()) {
      return Result.failure(
        IllegalStateException("Configura la URL del API en Administración antes de subir un PDF.")
      )
    }
    if (fileBytes.isEmpty()) {
      return Result.failure(IllegalArgumentException("El archivo PDF está vacío."))
    }
    if (fileBytes.size > MAX_BANK_STATEMENT_BYTES) {
      return Result.failure(
        IllegalArgumentException("El archivo PDF supera el límite máximo de 5 MB.")
      )
    }
    val cleanPeriod = fiscalPeriodKey.trim()
    if (cleanPeriod.isEmpty()) {
      return Result.failure(IllegalArgumentException("Indica un periodo fiscal válido (YYYY-MM)."))
    }

    val fields = linkedMapOf<String, String>()
    fields["fiscalPeriodKey"] = cleanPeriod
    fields["strictReconciliation"] = strictReconciliation.toString()
    parserId?.trim()?.takeIf { it.isNotEmpty() }?.let { fields["parserId"] = it }
    password?.takeIf { it.isNotEmpty() }?.let { fields["password"] = it }

    val url = SyncUrlHelper.bankStatementsUploadUrl(settings.apiEndpointUrl)
    val auth = authContextFrom(settings)
    var result =
      transport.postMultipart(
        endpointUrl = url,
        fileFieldName = "file",
        fileName = fileName.ifBlank { "estado_cuenta.pdf" },
        fileMimeType = "application/pdf",
        fileBytes = fileBytes,
        formFields = fields,
        authContext = auth,
      )
    if (result is SyncTransportResult.Failure && result.errorCode == "REPLAY_DETECTED") {
      result =
        transport.postMultipart(
          endpointUrl = url,
          fileFieldName = "file",
          fileName = fileName.ifBlank { "estado_cuenta.pdf" },
          fileMimeType = "application/pdf",
          fileBytes = fileBytes,
          formFields = fields,
          authContext = auth,
        )
    }

    return when (result) {
      is SyncTransportResult.Success ->
        Result.success(parseBankStatementUploadOutcome(result.responseBody, fileName))
      is SyncTransportResult.Failure ->
        Result.failure(IllegalStateException(result.message))
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Explicit device registration / status / recovery (tag `Devices` of backFinanceApp OpenAPI)
  // ---------------------------------------------------------------------------------------------

  /**
   * Registers this device explicitly via POST /api/v1/devices/register and creates the owner's
   * recovery profile. Signed with ECDSA P-256 and TOFU headers (X-Device-Public-Key,
   * X-Enrollment-Token). The returned recoveryCode is never persisted locally.
   */
  suspend fun registerDevice(
    deviceLabel: String,
    recoveryAlias: String,
    enrollmentToken: String = "",
    hardware: DeviceHardwareInfo,
  ): Result<DeviceRegistrationResult> =
    mutex.withLock {
      DeviceRegistrationApi.validateDeviceLabel(deviceLabel)?.let {
        return Result.failure(DeviceApiException(it))
      }
      DeviceRegistrationApi.validateRecoveryAlias(recoveryAlias)?.let {
        return Result.failure(DeviceApiException(it))
      }
      val base = ensureDeviceSettings()
      if (base.apiEndpointUrl.isBlank()) {
        return Result.failure(
          DeviceApiException("La URL del servidor no está configurada en esta compilación.")
        )
      }
      val cleanLabel = deviceLabel.trim()
      val cleanToken = enrollmentToken.trim()
      var settings =
        base.copy(
          deviceLabel = cleanLabel,
          enrollmentToken = cleanToken.ifEmpty { base.enrollmentToken },
        )
      dao.upsertSyncSettings(settings)

      val url = SyncUrlHelper.deviceRegisterUrl(settings.apiEndpointUrl)
      val payload =
        DeviceRegistrationApi.buildRegisterPayload(
          deviceLabel = cleanLabel,
          recoveryAlias = recoveryAlias,
          hardware = hardware,
        )
      // Always send TOFU headers: the server ignores the public key if it already knows the device.
      val auth = authContextFrom(settings).copy(isEnrolled = false)
      var result = transport.postJson(endpointUrl = url, jsonPayload = payload, authContext = auth)
      if (result is SyncTransportResult.Failure && result.errorCode == "REPLAY_DETECTED") {
        result = transport.postJson(endpointUrl = url, jsonPayload = payload, authContext = auth)
      }
      val now = clockMillis()
      when (result) {
        is SyncTransportResult.Success -> {
          val parsed =
            runCatching { DeviceRegistrationApi.parseRegisterResponse(result.responseBody) }
              .getOrElse { e ->
                return Result.failure(
                  DeviceApiException(
                    "Respuesta de registro inválida: ${e.message ?: "formato desconocido"}",
                    httpCode = result.httpCode,
                  )
                )
              }
          val isActive = parsed.status == DeviceStatus.ACTIVE
          val isRevoked = parsed.status == DeviceStatus.REVOKED
          settings =
            settings.copy(
              ownerId = parsed.ownerId ?: settings.ownerId,
              recoveryAlias = recoveryAlias.trim(),
              hasRecoveryConfigured = true,
              deviceStatus = parsed.status,
              enrolledAtMillis = parsed.enrolledAtMillis ?: now,
              lastStatusCheckMillis = now,
              isDeviceEnrolled = isActive,
              isDeviceRevoked = isRevoked,
              enrollmentToken = "",
              apiAuthToken = "",
              lastSyncMessage = "Dispositivo registrado (${parsed.status})",
            )
          dao.upsertSyncSettings(settings)
          if (isActive &&
            (_runtimeStatus.value.phase == SyncPhase.REVOKED ||
              _runtimeStatus.value.phase == SyncPhase.ERROR)
          ) {
            _runtimeStatus.value =
              SyncRuntimeStatus(
                phase = SyncPhase.IDLE,
                message = "Dispositivo registrado • Listo para sincronizar",
              )
          } else if (isRevoked) {
            _runtimeStatus.value =
              SyncRuntimeStatus(
                phase = SyncPhase.REVOKED,
                message = "Dispositivo revocado • Sincronización automática detenida",
              )
          }
          Result.success(parsed)
        }
        is SyncTransportResult.Failure -> {
          val err = deviceFailureToException(result, operation = DeviceOperation.REGISTER)
          persistDeviceFailure(settings, result, err.message.orEmpty(), now, url)
          Result.failure(err)
        }
      }
    }

  /**
   * Queries GET /api/v1/devices/me to refresh registration status and metadata. Always signs with
   * `isEnrolled = true` (no TOFU headers) so checking status never triggers implicit enrollment
   * and can still reconcile state even when local `isDeviceEnrolled` is false.
   */
  suspend fun refreshDeviceStatus(): Result<DeviceProfile> =
    mutex.withLock {
      val settings = ensureDeviceSettings()
      if (settings.apiEndpointUrl.isBlank()) {
        return Result.failure(
          DeviceApiException("La URL del servidor no está configurada en esta compilación.")
        )
      }
      val url = SyncUrlHelper.deviceMeUrl(settings.apiEndpointUrl)
      val auth = authContextFrom(settings).copy(isEnrolled = true)
      var result = transport.getJson(endpointUrl = url, authContext = auth)
      if (result is SyncTransportResult.Failure && result.errorCode == "REPLAY_DETECTED") {
        result = transport.getJson(endpointUrl = url, authContext = auth)
      }
      val now = clockMillis()
      when (result) {
        is SyncTransportResult.Success -> {
          val profile =
            runCatching { DeviceRegistrationApi.parseDeviceMeResponse(result.responseBody) }
              .getOrElse { e ->
                return Result.failure(
                  DeviceApiException(
                    "Respuesta de estado inválida: ${e.message ?: "formato desconocido"}",
                    httpCode = result.httpCode,
                  )
                )
              }
          val isActive = profile.status == DeviceStatus.ACTIVE
          val isRevoked = profile.status == DeviceStatus.REVOKED
          dao.upsertSyncSettings(
            settings.copy(
              ownerId = profile.ownerId ?: settings.ownerId,
              hasRecoveryConfigured = profile.hasRecoveryConfigured,
              deviceStatus = profile.status,
              deviceLabel = profile.deviceLabel ?: settings.deviceLabel,
              enrolledAtMillis = profile.enrolledAtMillis ?: settings.enrolledAtMillis,
              lastStatusCheckMillis = now,
              isDeviceEnrolled = isActive,
              isDeviceRevoked = isRevoked,
              autoSyncOnWifi = if (isRevoked) false else settings.autoSyncOnWifi,
            )
          )
          if (isRevoked) {
            _runtimeStatus.value =
              SyncRuntimeStatus(
                phase = SyncPhase.REVOKED,
                message = "Dispositivo revocado • Sincronización automática detenida",
              )
          } else if (isActive && _runtimeStatus.value.phase == SyncPhase.REVOKED) {
            _runtimeStatus.value =
              SyncRuntimeStatus(
                phase = SyncPhase.IDLE,
                message = "Dispositivo activo • Listo para sincronizar",
              )
          }
          Result.success(profile)
        }
        is SyncTransportResult.Failure -> {
          if (result.httpCode == 404) {
            dao.upsertSyncSettings(
              settings.copy(
                isDeviceEnrolled = false,
                isDeviceRevoked = false,
                deviceStatus = DeviceStatus.UNREGISTERED,
                hasRecoveryConfigured = false,
                lastStatusCheckMillis = now,
              )
            )
            return Result.failure(
              DeviceApiException(
                "El servidor no reconoce este dispositivo. Regístralo o recupera tu cuenta.",
                httpCode = 404,
                errorCode = result.errorCode,
              )
            )
          }
          val err = deviceFailureToException(result, operation = DeviceOperation.STATUS)
          persistDeviceFailure(settings, result, err.message.orEmpty(), now, url)
          Result.failure(err)
        }
      }
    }

  /**
   * Self-service recovery on a new (or reinstalled) phone via POST /api/v1/devices/recover. On
   * success, the backend migrates the owner's data to this deviceId and the app immediately pulls
   * the full history (`since=0`) to restore it locally.
   */
  suspend fun recoverDevice(
    recoveryAlias: String,
    recoveryCode: String,
    deviceLabel: String,
    revokePreviousDevices: Boolean = true,
    hardware: DeviceHardwareInfo,
  ): Result<DeviceRecoveryOutcome> =
    mutex.withLock {
      DeviceRegistrationApi.validateRecoveryAlias(recoveryAlias)?.let {
        return Result.failure(DeviceApiException(it))
      }
      DeviceRegistrationApi.validateRecoveryCode(recoveryCode)?.let {
        return Result.failure(DeviceApiException(it))
      }
      DeviceRegistrationApi.validateDeviceLabel(deviceLabel)?.let {
        return Result.failure(DeviceApiException(it))
      }
      val base = ensureDeviceSettings()
      if (base.apiEndpointUrl.isBlank()) {
        return Result.failure(
          DeviceApiException("La URL del servidor no está configurada en esta compilación.")
        )
      }
      // A revoked deviceId can't be reused: rotate to a fresh identity before recovering.
      var settings =
        if (base.isDeviceRevoked) {
          base.copy(
            deviceId = UUID.randomUUID().toString(),
            isDeviceEnrolled = false,
            isDeviceRevoked = false,
            deviceStatus = DeviceStatus.UNREGISTERED,
            ownerId = null,
            hasRecoveryConfigured = false,
            enrolledAtMillis = null,
          )
        } else {
          base
        }
      settings = settings.copy(deviceLabel = deviceLabel.trim())
      dao.upsertSyncSettings(settings)

      val url = SyncUrlHelper.deviceRecoverUrl(settings.apiEndpointUrl)
      val payload =
        DeviceRegistrationApi.buildRecoverPayload(
          recoveryAlias = recoveryAlias,
          recoveryCode = recoveryCode,
          deviceLabel = deviceLabel,
          hardware = hardware,
          revokePreviousDevices = revokePreviousDevices,
        )
      val auth = authContextFrom(settings).copy(isEnrolled = false)
      var result = transport.postJson(endpointUrl = url, jsonPayload = payload, authContext = auth)
      if (result is SyncTransportResult.Failure && result.errorCode == "REPLAY_DETECTED") {
        result = transport.postJson(endpointUrl = url, jsonPayload = payload, authContext = auth)
      }
      val now = clockMillis()
      when (result) {
        is SyncTransportResult.Success -> {
          val parsed =
            runCatching { DeviceRegistrationApi.parseRecoverResponse(result.responseBody) }
              .getOrElse { e ->
                return Result.failure(
                  DeviceApiException(
                    "Respuesta de recuperación inválida: ${e.message ?: "formato desconocido"}",
                    httpCode = result.httpCode,
                  )
                )
              }
          val isActive = parsed.status == DeviceStatus.ACTIVE
          val isRevoked = parsed.status == DeviceStatus.REVOKED
          settings =
            settings.copy(
              ownerId = parsed.ownerId ?: settings.ownerId,
              recoveryAlias = recoveryAlias.trim(),
              hasRecoveryConfigured = true,
              deviceStatus = parsed.status,
              enrolledAtMillis = parsed.enrolledAtMillis ?: now,
              lastStatusCheckMillis = now,
              isDeviceEnrolled = isActive,
              isDeviceRevoked = isRevoked,
              enrollmentToken = "",
              apiAuthToken = "",
              autoSyncOnWifi = !isRevoked,
              // Force a full-history pull so migrated data is restored into Room.
              lastSyncServerMillis = 0L,
              lastPullSuccessMillis = 0L,
              nextAllowedAttemptMillis = 0L,
              consecutiveFailures = 0,
              lastSyncMessage = "Datos recuperados en este dispositivo",
            )
          dao.upsertSyncSettings(settings)
          val pullStatus =
            if (isActive) {
              executePullLocked(
                settings = settings,
                lastSentCount = 0,
                sinceMillisOverride = 0L,
                isAutomatic = false,
              )
            } else {
              SyncRuntimeStatus(
                phase = if (isRevoked) SyncPhase.REVOKED else SyncPhase.IDLE,
                message = "Dispositivo en estado ${parsed.status}",
              )
            }
          Result.success(DeviceRecoveryOutcome(recovery = parsed, pullStatus = pullStatus))
        }
        is SyncTransportResult.Failure -> {
          val err = deviceFailureToException(result, operation = DeviceOperation.RECOVER)
          persistDeviceFailure(settings, result, err.message.orEmpty(), now, url)
          Result.failure(err)
        }
      }
    }

  private suspend fun persistDeviceFailure(
    settings: SyncSettingsEntity,
    failure: SyncTransportResult.Failure,
    userMessage: String,
    now: Long,
    url: String,
  ) {
    val isRevoked = failure.errorCode == "DEVICE_REVOKED"
    val diag =
      buildDiagnosticReport(
        operation = url,
        deviceId = settings.deviceId,
        httpCode = failure.httpCode,
        errorCode = failure.errorCode,
        errorMessage = userMessage,
      )
    dao.upsertSyncSettings(
      settings.copy(
        isDeviceRevoked = settings.isDeviceRevoked || isRevoked,
        deviceStatus = if (isRevoked) DeviceStatus.REVOKED else settings.deviceStatus,
        autoSyncOnWifi = if (isRevoked) false else settings.autoSyncOnWifi,
        lastAttemptMillis = now,
        lastSyncMessage = "$userMessage\n---\n$diag",
      )
    )
  }

  private fun deviceFailureToException(
    failure: SyncTransportResult.Failure,
    operation: DeviceOperation,
  ): DeviceApiException {
    val message =
      when {
        operation == DeviceOperation.REGISTER && failure.httpCode == 409 ->
          "Ese alias de recuperación ya está registrado. Usa \"Recuperar mis datos\" con tu código de recuperación."
        operation == DeviceOperation.RECOVER && failure.httpCode == 401 &&
          failure.errorCode !in setOf("TIMESTAMP_EXPIRED", "INVALID_SIGNATURE", "REPLAY_DETECTED") ->
          "Alias o código de recuperación inválidos."
        failure.httpCode == 429 || failure.errorCode == "RATE_LIMIT_EXCEEDED" ->
          "Demasiados intentos (429). Espera unos minutos antes de reintentar."
        failure.errorCode == "TIMESTAMP_EXPIRED" ->
          "Desfase de reloj detectado (401). Verifica la fecha/hora automática del teléfono."
        failure.errorCode == "INVALID_SIGNATURE" ->
          "Firma criptográfica inválida (401). Verifica la configuración de llave del dispositivo."
        failure.errorCode == "DEVICE_REVOKED" ->
          "Dispositivo revocado (403). Usa \"Recuperar mis datos\" para vincular este teléfono."
        failure.errorCode == "DEVICE_PENDING_APPROVAL" ->
          "Dispositivo pendiente de aprobación (403). Apruébalo desde el administrador web."
        failure.errorCode == "ENROLLMENT_TOKEN_EXPIRED" ->
          "El código de vinculación expiró (403). Genera un código nuevo en el administrador web."
        failure.errorCode == "INVALID_ENROLLMENT_TOKEN" ->
          "Código de vinculación inválido (403). Ingresa el código de un solo uso generado en el administrador web."
        failure.httpCode != null && failure.httpCode >= 500 ->
          "Servidor no disponible (${failure.httpCode}). Intenta nuevamente en unos minutos."
        else -> failure.message
      }
    return DeviceApiException(message, httpCode = failure.httpCode, errorCode = failure.errorCode)
  }

  private enum class DeviceOperation {
    REGISTER,
    STATUS,
    RECOVER,
  }

  private fun parseBankStatementParsers(body: String): List<BankStatementParserInfo> {
    if (body.isBlank()) return emptyList()
    return runCatching {
        val trimmed = body.trim()
        val array =
          if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
          } else {
            val root = JSONObject(trimmed)
            val dataObj = root.optJSONObject("data")
            root.optJSONArray("data")
              ?: root.optJSONArray("parsers")
              ?: dataObj?.optJSONArray("parsers")
              ?: dataObj?.optJSONArray("items")
              ?: JSONArray()
          }
        buildList {
          for (i in 0 until array.length()) {
            val item = array.opt(i)
            when (item) {
              is JSONObject -> {
                val id = item.optString("id").ifBlank { item.optString("parserId") }
                if (id.isNotBlank()) {
                  val label =
                    item.optString("label")
                      .ifBlank { item.optString("name") }
                      .ifBlank { item.optString("displayName") }
                      .ifBlank { id }
                  val bankName = item.optString("bank").ifBlank { item.optString("bankName") }
                  add(BankStatementParserInfo(id = id, label = label, bankName = bankName))
                }
              }
              is String -> if (item.isNotBlank()) add(BankStatementParserInfo(id = item, label = item))
            }
          }
        }
      }
      .getOrDefault(emptyList())
  }

  private fun parseBankStatementRecords(body: String): List<BankStatementRecord> {
    if (body.isBlank()) return emptyList()
    return runCatching {
        val trimmed = body.trim()
        val array =
          if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
          } else {
            val root = JSONObject(trimmed)
            val dataObj = root.optJSONObject("data")
            root.optJSONArray("data")
              ?: root.optJSONArray("statements")
              ?: root.optJSONArray("items")
              ?: dataObj?.optJSONArray("statements")
              ?: dataObj?.optJSONArray("items")
              ?: JSONArray()
          }
        buildList {
          for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id").ifBlank { "row-$i" }
            val fileName =
              obj.optString("fileName")
                .ifBlank { obj.optString("originalFileName") }
                .ifBlank { obj.optString("filename") }
                .ifBlank { "Estado de cuenta PDF" }
            val period = obj.optString("fiscalPeriodKey").ifBlank { obj.optString("periodKey") }
            val parser = obj.optString("parserId").ifBlank { obj.optString("bank") }
            val status = obj.optString("status").ifBlank { "PROCESSED" }
            val createdAt =
              obj.optString("uploadedAt")
                .ifBlank { obj.optString("createdAt") }
                .take(19)
                .replace("T", " ")
            val txCount =
              obj.optInt("transactionsCount", obj.optInt("parsedCount", obj.optInt("movementCount", -1)))
            val summary =
              buildList {
                  if (period.isNotBlank()) add("Periodo $period")
                  if (parser.isNotBlank()) add(parser)
                  if (txCount >= 0) add("$txCount movs")
                }
                .joinToString(" · ")
            add(
              BankStatementRecord(
                id = id,
                fileName = fileName,
                fiscalPeriodKey = period,
                parserId = parser,
                status = status,
                createdAtLabel = createdAt,
                summary = summary,
              )
            )
          }
        }
      }
      .getOrDefault(emptyList())
  }

  private fun parseBankStatementUploadOutcome(
    body: String,
    fileName: String,
  ): BankStatementUploadOutcome {
    if (body.isBlank()) {
      return BankStatementUploadOutcome(
        message = "PDF procesado correctamente ($fileName)",
        rawSummary = "",
      )
    }
    return runCatching {
        val root = JSONObject(body)
        val data = root.optJSONObject("data") ?: root
        val status = data.optString("status").ifBlank { root.optString("status") }
        val parser = data.optString("parserId").ifBlank { data.optString("bank") }
        val parsedCount =
          data.optInt("parsedCount", data.optInt("transactionsCount", data.optInt("movementCount", -1)))
        val createdCount = data.optInt("createdCount", data.optInt("insertedCount", -1))
        val msg =
          root.optString("message")
            .ifBlank { data.optString("message") }
            .ifBlank { "Estado de cuenta procesado correctamente" }
        val details =
          buildList {
              if (status.isNotBlank()) add("Estado: $status")
              if (parser.isNotBlank()) add("Parser: $parser")
              if (parsedCount >= 0) add("Movimientos detectados: $parsedCount")
              if (createdCount >= 0) add("Registrados: $createdCount")
            }
            .joinToString(" · ")
        BankStatementUploadOutcome(message = msg, rawSummary = details)
      }
      .getOrElse {
        BankStatementUploadOutcome(
          message = "PDF procesado correctamente ($fileName)",
          rawSummary = "",
        )
      }
  }

  companion object {
    const val MAX_BANK_STATEMENT_BYTES = 5 * 1024 * 1024
    const val PUSH_DEBOUNCE_MS = 5L * 60L * 1000L
    const val PULL_COOLDOWN_MS = 60L * 60L * 1000L
    const val MANUAL_PULL_COOLDOWN_MS = 60L * 1000L
    const val FULL_HISTORY_COOLDOWN_MS = 5L * 60L * 1000L

    fun backoffDelayForAttempt(consecutiveFailures: Int): Long =
      when {
        consecutiveFailures <= 1 -> 30_000L
        consecutiveFailures == 2 -> 120_000L
        else -> 600_000L
      }

    private val sharedMutex = Mutex()
    @Volatile private var sharedInstance: SyncManager? = null

    fun shared(context: android.content.Context): SyncManager {
      return sharedInstance
        ?: synchronized(this) {
          sharedInstance
            ?: SyncManager(
              dao = com.example.data.local.AppDatabase.getInstance(context.applicationContext).financeDao(),
              transport = OkHttpSyncTransport(),
              telemetry = SharedPrefsSyncTelemetryStore.getInstance(context.applicationContext),
              mutex = sharedMutex,
            ).also { sharedInstance = it }
        }
    }
  }
}

data class BankStatementParserInfo(
  val id: String,
  val label: String,
  val bankName: String = "",
)

data class BankStatementRecord(
  val id: String,
  val fileName: String,
  val fiscalPeriodKey: String,
  val parserId: String,
  val status: String,
  val createdAtLabel: String,
  val summary: String,
)

data class BankStatementUploadOutcome(
  val message: String,
  val rawSummary: String,
)
